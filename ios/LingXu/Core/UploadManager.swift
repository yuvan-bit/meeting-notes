import CryptoKit
import Foundation
import Observation

/// Uploads local recordings in chunks with resume support, mirroring the Android
/// pipeline: create (idempotent by client_upload_id) -> query uploaded chunks ->
/// PUT missing chunks with X-Chunk-SHA256 -> complete.
@MainActor
@Observable
final class UploadManager {
    private let api: APIClient
    private let store: LocalRecordingStore
    private var running: Set<String> = []
    private var retryTasks: [String: Task<Void, Never>] = [:]

    /// Incremented whenever a recording finishes uploading so Notes/Today can refresh.
    private(set) var completedCount = 0

    init(api: APIClient, store: LocalRecordingStore) {
        self.api = api
        self.store = store
    }

    func resumePending() {
        for item in store.items where item.status != RecordingStatus.uploaded {
            enqueue(item.id)
        }
    }

    func enqueue(_ id: String) {
        guard !running.contains(id) else { return }
        guard let item = store.items.first(where: { $0.id == id }), item.status != RecordingStatus.uploaded else { return }
        running.insert(id)
        retryTasks[id]?.cancel()
        retryTasks[id] = nil
        store.update(id) {
            $0.status = RecordingStatus.uploading
            $0.error = nil
        }
        Task { [weak self] in
            guard let self else { return }
            await self.run(id)
            self.running.remove(id)
        }
    }

    private func run(_ id: String) async {
        guard let item = store.items.first(where: { $0.id == id }) else { return }
        let fileURL = store.audioURL(for: item)
        do {
            let fileSize = try await Task.detached(priority: .utility) {
                try Self.fileSize(of: fileURL)
            }.value
            guard fileSize > 0 else { throw APIError.message("录音文件为空，无法上传", status: 0) }
            let wholeSha = try await Task.detached(priority: .utility) {
                try Self.sha256Hex(of: fileURL)
            }.value

            let created = try await api.createRecording(RecordingCreateRequest(
                title: item.title,
                contentType: item.contentType,
                filename: item.fileName,
                sizeBytes: fileSize,
                sha256: wholeSha,
                durationS: Double(item.durationMs) / 1000.0,
                clientUploadId: item.id
            ))
            store.update(id) {
                $0.serverRecordingId = created.recordingId
                $0.totalChunks = created.totalChunks
            }

            if created.status != "uploading" {
                let complete = try await api.completeRecording(recordingId: created.recordingId)
                finish(id, complete: complete)
                return
            }

            let chunkSize = max(created.chunkSize, 1)
            let total = created.totalChunks
            let status = try await api.recordingChunks(recordingId: created.recordingId)
            var uploaded = Set(status.uploaded ?? [])
            store.update(id) {
                $0.uploadedChunks = uploaded.count
                $0.totalChunks = total
                $0.progress = total > 0 ? Double(uploaded.count) / Double(total) : 0
            }

            for index in 0..<total where !uploaded.contains(index) {
                try Task.checkCancellation()
                let offset = Int64(index) * Int64(chunkSize)
                let length = Int(min(Int64(chunkSize), fileSize - offset))
                guard length > 0 else { break }
                let pair = try await Task.detached(priority: .utility) { () -> (Data, String) in
                    let data = try Self.readData(url: fileURL, offset: offset, length: length)
                    return (data, Self.sha256Hex(data: data))
                }.value
                try await uploadChunkWithRetry(recordingId: created.recordingId, index: index, data: pair.0, sha256: pair.1)
                uploaded.insert(index)
                store.update(id) {
                    $0.uploadedChunks = uploaded.count
                    $0.progress = total > 0 ? Double(uploaded.count) / Double(total) : 0
                }
            }

            let complete = try await api.completeRecording(recordingId: created.recordingId)
            finish(id, complete: complete)
        } catch is CancellationError {
            store.update(id) {
                if $0.status != RecordingStatus.uploaded { $0.status = RecordingStatus.recorded }
            }
        } catch {
            handleFailure(id, error: error)
        }
    }

    private func uploadChunkWithRetry(recordingId: String, index: Int, data: Data, sha256: String) async throws {
        var attempt = 0
        while true {
            do {
                try await api.uploadChunk(recordingId: recordingId, index: index, data: data, sha256: sha256)
                return
            } catch {
                attempt += 1
                if attempt >= 4 || !Self.isRetryable(error) { throw error }
                let delay = UInt64(attempt) * 1_500_000_000
                try await Task.sleep(nanoseconds: delay)
            }
        }
    }

    private func finish(_ id: String, complete: CompleteResponse) {
        store.update(id) {
            $0.status = RecordingStatus.uploaded
            $0.serverRecordingId = complete.recordingId
            $0.jobId = complete.jobId
            $0.error = nil
            $0.progress = 1
        }
        completedCount += 1
    }

    private func handleFailure(_ id: String, error: Error) {
        let retryable = Self.isRetryable(error)
        let message = error.friendlyMessage
        store.update(id) {
            guard $0.status != RecordingStatus.uploaded else { return }
            $0.status = retryable ? RecordingStatus.recorded : RecordingStatus.failed
            $0.error = retryable ? "网络异常，稍后自动重试：\(message)" : message
        }
        guard retryable else { return }
        retryTasks[id]?.cancel()
        retryTasks[id] = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 10_000_000_000)
            guard !Task.isCancelled else { return }
            self?.enqueue(id)
        }
    }

    private nonisolated static func isRetryable(_ error: Error) -> Bool {
        if error is CancellationError { return false }
        guard let apiError = error as? APIError else { return true }
        let status = apiError.statusCode
        return status == 0 || status == 408 || status == 429 || status >= 500
    }

    private nonisolated static func fileSize(of url: URL) throws -> Int64 {
        let values = try url.resourceValues(forKeys: [.fileSizeKey])
        return Int64(values.fileSize ?? 0)
    }

    private nonisolated static func readData(url: URL, offset: Int64, length: Int) throws -> Data {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        try handle.seek(toOffset: UInt64(offset))
        let data = try handle.read(upToCount: length) ?? Data()
        guard data.count == length else {
            throw APIError.message("读取录音文件失败，请重试", status: 0)
        }
        return data
    }

    private nonisolated static func sha256Hex(of url: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var hasher = SHA256()
        while true {
            let block = try handle.read(upToCount: 1024 * 1024) ?? Data()
            if block.isEmpty { break }
            hasher.update(data: block)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }

    private nonisolated static func sha256Hex(data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }
}
