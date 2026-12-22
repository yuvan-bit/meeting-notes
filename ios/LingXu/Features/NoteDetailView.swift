import SwiftUI

struct NoteDetailView: View {
    let jobId: String

    @Environment(AppModel.self) private var model
    @State private var detail: NoteDetail?
    @State private var loading = false
    @State private var errorMessage: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let detail {
                    detailContent(detail)
                } else if loading {
                    HStack {
                        Spacer()
                        ProgressView("正在加载笔记…")
                        Spacer()
                    }
                    .padding(.top, 40)
                }
                if let errorMessage {
                    ErrorBanner(message: errorMessage)
                }
                if detail == nil && !loading && errorMessage == nil {
                    Text("暂无内容，下拉可刷新。")
                        .font(.footnote)
                        .foregroundStyle(Brand.onSurfaceVariant)
                }
            }
            .padding(16)
        }
        .brandScreenBackground()
        .navigationTitle("笔记")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .task { await load() }
    }

    @ViewBuilder
    private func detailContent(_ detail: NoteDetail) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(titleOf(detail))
                .font(.system(size: 24, weight: .bold, design: .serif))
                .foregroundStyle(Brand.onSurface)
                .fixedSize(horizontal: false, vertical: true)
            Text(metaLine(detail))
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)
        }

        if let topic = detail.topic, !topic.isEmpty {
            Text(topic)
                .font(.subheadline.weight(.medium))
                .foregroundStyle(Brand.primary)
        }

        if let summary = detail.summary, !summary.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text("摘要")
                    .font(.headline)
                    .foregroundStyle(Brand.onSurface)
                Text(summary)
                    .font(.subheadline)
                    .foregroundStyle(Brand.onSurface)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .brandCard()
        }

        if let minutes = detail.minutesMarkdown, !minutes.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("整理稿")
                    .font(.headline)
                    .foregroundStyle(Brand.onSurface)
                MarkdownLiteView(markdown: minutes)
            }
            .brandCard()
        }

        if (detail.summary ?? "").isEmpty,
           (detail.minutesMarkdown ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            Text(detail.summaryStatus == "pending"
                 ? "这段录音还在整理中，稍后下拉刷新。"
                 : "还没有整理内容，稍后下拉刷新。")
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)
                .brandCard()
        }
    }

    private func titleOf(_ detail: NoteDetail) -> String {
        let title = detail.title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return title.isEmpty ? "未命名笔记" : title
    }

    private func metaLine(_ detail: NoteDetail) -> String {
        var parts: [String] = []
        let date = ISODateText.short(detail.createdAt)
        if !date.isEmpty { parts.append(date) }
        if let duration = detail.durationS, duration > 0 {
            parts.append(AccountValidation.formatDuration(seconds: duration))
        }
        switch detail.contentType ?? "" {
        case "meeting": parts.append("会议")
        case "course": parts.append("课程")
        default: break
        }
        return parts.joined(separator: " · ")
    }

    @MainActor
    private func load() async {
        loading = detail == nil
        defer { loading = false }
        do {
            detail = try await model.api.noteDetail(jobId: jobId)
            errorMessage = nil
        } catch {
            guard !Task.isCancelled else { return }
            errorMessage = error.friendlyMessage
        }
    }
}
