import SwiftUI

enum AudioTimeFormat {
    static func elapsed(_ seconds: TimeInterval) -> String {
        let total = max(0, Int(seconds.rounded()))
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let secs = total % 60
        if hours > 0 { return String(format: "%d:%02d:%02d", hours, minutes, secs) }
        return String(format: "%02d:%02d", minutes, secs)
    }

    static func ms(_ milliseconds: Int) -> String {
        elapsed(Double(milliseconds) / 1000.0)
    }
}

struct RecordView: View {
    @Environment(AppModel.self) private var model
    @State private var recorder = AudioRecorder()
    @State private var title = ""
    @State private var contentType = "auto"
    @State private var current: ActiveRecording?
    @State private var errorMessage: String?

    private struct ActiveRecording {
        let id: String
        let title: String
        let contentType: String
        let fileName: String
        let startedAt: Date
        let titleAuto: Bool
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    editorCard
                    recordingsSection
                }
                .padding(16)
            }
            .brandScreenBackground()
            .navigationTitle("录音")
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
        }
    }

    // MARK: - Recorder card

    private var editorCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(recorder.isRecording ? "正在录制" : "新建录音")
                        .font(.title3.weight(.semibold))
                        .foregroundStyle(Brand.onSurface)
                    Text(recorder.isRecording ? "音频保存在本机，停止后自动上传" : "标题可留空，将按日期和时间自动命名")
                        .font(.footnote)
                        .foregroundStyle(Brand.onSurfaceVariant)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer()
                if recorder.isRecording {
                    Circle()
                        .fill(Brand.error.opacity(recorder.isPaused ? 0.35 : 0.9))
                        .frame(width: 10, height: 10)
                        .padding(.top, 6)
                }
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("本次主题（可留空）")
                    .font(.caption)
                    .foregroundStyle(Brand.onSurfaceVariant)
                TextField("例如：产品评审 / 线性代数第 5 讲", text: $title)
                    .brandInput()
                    .disabled(recorder.isRecording)
                    .onChange(of: title) { _, newValue in
                        if newValue.count > 80 { title = String(newValue.prefix(80)) }
                    }
            }

            HStack(spacing: 8) {
                contentTypeChip("auto", label: "自动识别")
                contentTypeChip("meeting", label: "会议")
                contentTypeChip("course", label: "课程")
            }

            recordControl

            if let message = errorMessage ?? recorder.errorMessage {
                ErrorBanner(message: message)
            }
        }
        .brandCard()
    }

    private func contentTypeChip(_ value: String, label: String) -> some View {
        let selected = contentType == value
        return Button {
            contentType = value
        } label: {
            Text(label)
                .font(.footnote.weight(.medium))
                .foregroundStyle(selected ? Brand.onPrimaryContainer : Brand.onSurfaceVariant)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(selected ? Brand.primaryContainer : Brand.surfaceVariant)
                .clipShape(Capsule())
        }
        .buttonStyle(.plain)
        .disabled(recorder.isRecording)
    }

    private var recordControl: some View {
        VStack(spacing: 12) {
            Text(AudioTimeFormat.elapsed(recorder.elapsed))
                .font(.system(size: 34, weight: .semibold, design: .rounded))
                .monospacedDigit()
                .foregroundStyle(recorder.isRecording ? Brand.primary : Brand.onSurfaceVariant)

            Button {
                onMainButton()
            } label: {
                ZStack {
                    Circle()
                        .fill(recorder.isRecording ? Brand.error : Brand.primary)
                        .frame(width: 104, height: 104)
                        .shadow(color: Brand.primary.opacity(0.22), radius: 12, y: 6)
                    Image(systemName: recorder.isRecording ? "stop.fill" : "mic.fill")
                        .font(.system(size: 36, weight: .semibold))
                        .foregroundStyle(Brand.onPrimary)
                }
            }
            .buttonStyle(.plain)
            .accessibilityLabel(recorder.isRecording ? "停止录音" : "开始录音")

            if recorder.isRecording {
                Text(recorder.isPaused ? "已暂停" : "录音中，切换到后台也会继续")
                    .font(.footnote)
                    .foregroundStyle(Brand.onSurfaceVariant)
                HStack(spacing: 10) {
                    Button {
                        if recorder.isPaused {
                            recorder.resume()
                        } else {
                            recorder.pause()
                        }
                    } label: {
                        Label(recorder.isPaused ? "继续" : "暂停", systemImage: recorder.isPaused ? "play.fill" : "pause.fill")
                            .font(.subheadline.weight(.medium))
                            .frame(maxWidth: .infinity, minHeight: 44)
                    }
                    .buttonStyle(.bordered)
                    .tint(Brand.primary)

                    Button {
                        stopAndSave()
                    } label: {
                        Text("停止并保存")
                            .font(.subheadline.weight(.semibold))
                            .frame(maxWidth: .infinity, minHeight: 44)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(Brand.primary)
                }
            } else {
                Text("点击麦克风开始录音")
                    .font(.footnote)
                    .foregroundStyle(Brand.onSurfaceVariant)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 4)
    }

    // MARK: - Local recordings

    private var recordingsSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("本机录音")
                    .font(.headline)
                    .foregroundStyle(Brand.onSurface)
                Spacer()
                Text("\(model.recordings.items.count) 条")
                    .font(.footnote)
                    .foregroundStyle(Brand.onSurfaceVariant)
            }
            if model.recordings.items.isEmpty {
                Text("还没有录音。点击上方麦克风开始第一段记录。")
                    .font(.footnote)
                    .foregroundStyle(Brand.onSurfaceVariant)
                    .brandCard()
            } else {
                ForEach(model.recordings.items) { item in
                    recordingRow(item)
                }
            }
        }
    }

    private func recordingRow(_ item: LocalRecording) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(item.title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Brand.onSurface)
                        .lineLimit(2)
                    Text("\(Self.dateText(item.createdAtMs)) · \(AudioTimeFormat.ms(item.durationMs))")
                        .font(.caption)
                        .foregroundStyle(Brand.onSurfaceVariant)
                }
                Spacer()
                statusBadge(item)
            }

            if item.status == RecordingStatus.uploading {
                ProgressView(value: min(max(item.progress, 0), 1))
                    .tint(Brand.primary)
                Text(item.totalChunks > 0 ? "正在上传 \(item.uploadedChunks)/\(item.totalChunks) 段" : "正在上传…")
                    .font(.caption2)
                    .foregroundStyle(Brand.onSurfaceVariant)
            }

            if let error = item.error, !error.isEmpty, item.status != RecordingStatus.uploaded {
                Text(error)
                    .font(.caption)
                    .foregroundStyle(Brand.error)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if item.status == RecordingStatus.recorded || item.status == RecordingStatus.failed {
                HStack(spacing: 12) {
                    Button("重新上传") { model.uploader.enqueue(item.id) }
                        .font(.footnote.weight(.medium))
                    Spacer()
                    Button("删除", role: .destructive) { model.recordings.remove(id: item.id) }
                        .font(.footnote)
                }
            } else if item.status == RecordingStatus.uploaded {
                HStack {
                    Spacer()
                    Button("删除本地文件", role: .destructive) { model.recordings.remove(id: item.id) }
                        .font(.footnote)
                }
            }
        }
        .brandCard(padding: 14)
    }

    @ViewBuilder
    private func statusBadge(_ item: LocalRecording) -> some View {
        switch item.status {
        case RecordingStatus.uploaded:
            StatusPill(text: "已上传", tint: Brand.primary)
        case RecordingStatus.uploading:
            StatusPill(text: "上传中", tint: Brand.secondary)
        case RecordingStatus.failed:
            StatusPill(text: "上传失败", tint: Brand.error)
        default:
            StatusPill(text: "待上传", tint: Brand.secondary)
        }
    }

    // MARK: - Actions

    private func onMainButton() {
        if recorder.isRecording {
            stopAndSave()
        } else {
            startRecording()
        }
    }

    private func startRecording() {
        guard !recorder.isRecording else { return }
        errorMessage = nil
        Task { @MainActor in
            let granted = await AudioRecorder.requestPermission()
            guard granted else {
                errorMessage = "请在系统设置中允许“聆序”访问麦克风后再录音"
                return
            }
            let id = UUID().uuidString
            let manualTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
            let titleAuto = manualTitle.isEmpty
            let finalTitle = titleAuto ? RecordingTitle.auto() : String(manualTitle.prefix(80))
            let fileName = "rec_\(Int(Date().timeIntervalSince1970 * 1000))_\(id.prefix(6)).m4a"
            let url = model.recordings.audioDirectory.appendingPathComponent(fileName)
            do {
                try recorder.start(to: url)
                current = ActiveRecording(
                    id: id,
                    title: finalTitle,
                    contentType: contentType,
                    fileName: fileName,
                    startedAt: Date(),
                    titleAuto: titleAuto
                )
            } catch {
                errorMessage = error.friendlyMessage
            }
        }
    }

    private func stopAndSave() {
        guard let active = current else {
            _ = recorder.stop()
            return
        }
        let durationMs = recorder.stop()
        current = nil
        guard durationMs >= 500 else {
            model.recordings.deleteAudio(named: active.fileName)
            errorMessage = "录音时间太短，已丢弃"
            return
        }
        let recording = LocalRecording(
            id: active.id,
            title: active.title,
            contentType: active.contentType,
            fileName: active.fileName,
            durationMs: durationMs,
            createdAtMs: Int64(active.startedAt.timeIntervalSince1970 * 1000),
            status: RecordingStatus.recorded,
            titleAuto: active.titleAuto
        )
        model.recordings.add(recording)
        title = ""
        errorMessage = nil
        model.uploader.enqueue(active.id)
    }

    // MARK: - Formatting

    private static let dateFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.dateFormat = "M月d日 HH:mm"
        return formatter
    }()

    private static func dateText(_ epochMs: Int64) -> String {
        dateFormatter.string(from: Date(timeIntervalSince1970: Double(epochMs) / 1000.0))
    }
}
