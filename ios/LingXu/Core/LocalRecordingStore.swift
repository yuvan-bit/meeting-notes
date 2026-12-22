import Foundation
import Observation

enum RecordingStatus {
    static let recorded = "recorded"
    static let uploading = "uploading"
    static let uploaded = "uploaded"
    static let failed = "failed"
}

/// One recording kept on the iPhone. The JSON form is persisted to Application Support.
struct LocalRecording: Codable, Identifiable {
    let id: String
    var title: String
    var contentType: String
    var fileName: String
    var durationMs: Int
    var createdAtMs: Int64
    var status: String
    var serverRecordingId: String?
    var jobId: String?
    var error: String?
    var progress: Double = 0
    var uploadedChunks: Int = 0
    var totalChunks: Int = 0
    var titleAuto: Bool = false
}

/// Owns the local recording index and audio files. Audio files never leave the
/// app sandbox; uploads read them from `audioDirectory`.
@MainActor
@Observable
final class LocalRecordingStore {
    private(set) var items: [LocalRecording] = []
    let audioDirectory: URL
    private let indexURL: URL

    init() {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("LingXu", isDirectory: true)
        audioDirectory = base.appendingPathComponent("audio", isDirectory: true)
        indexURL = base.appendingPathComponent("recordings.json")
        try? FileManager.default.createDirectory(at: audioDirectory, withIntermediateDirectories: true)
        load()
    }

    private func load() {
        guard let data = try? Data(contentsOf: indexURL) else { return }
        if let decoded = try? JSONDecoder().decode([LocalRecording].self, from: data) {
            items = decoded
        }
    }

    private func save() {
        guard let data = try? JSONEncoder().encode(items) else { return }
        try? data.write(to: indexURL, options: .atomic)
    }

    func audioURL(for recording: LocalRecording) -> URL {
        audioDirectory.appendingPathComponent(recording.fileName)
    }

    func add(_ recording: LocalRecording) {
        items.removeAll { $0.id == recording.id }
        items.insert(recording, at: 0)
        save()
    }

    func update(_ id: String, _ mutate: (inout LocalRecording) -> Void) {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        mutate(&items[index])
        save()
    }

    func remove(id: String) {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        let recording = items.remove(at: index)
        try? FileManager.default.removeItem(at: audioURL(for: recording))
        save()
    }

    func deleteAudio(named fileName: String) {
        try? FileManager.default.removeItem(at: audioDirectory.appendingPathComponent(fileName))
    }
}
