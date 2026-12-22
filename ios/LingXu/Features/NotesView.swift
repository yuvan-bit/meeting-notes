import SwiftUI

struct NotesView: View {
    @Environment(AppModel.self) private var model

    @State private var query = ""
    @State private var filter = ""
    @State private var notes: [NoteItem] = []
    @State private var total = 0
    @State private var loading = false
    @State private var loadingMore = false
    @State private var errorMessage: String?

    private let pageSize = 50

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    searchRow
                    filterRow
                    if let errorMessage {
                        ErrorBanner(message: errorMessage)
                    }
                    content
                }
                .padding(16)
            }
            .brandScreenBackground()
            .navigationTitle("笔记")
            .navigationBarTitleDisplayMode(.large)
            .refreshable { await reload() }
            .task { await reload() }
            .onChange(of: filter) { _, _ in
                Task { await reload() }
            }
            .onChange(of: model.uploader.completedCount) { _, _ in
                Task { await reload() }
            }
        }
    }

    // MARK: - Search & filters

    private var searchRow: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass")
                .foregroundStyle(Brand.onSurfaceVariant)
            TextField("搜索主题、摘要或标题", text: $query)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .onSubmit { Task { await reload() } }
            if !query.isEmpty {
                Button {
                    query = ""
                    Task { await reload() }
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(Brand.onSurfaceVariant)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("清空搜索")
            }
        }
        .brandInput()
    }

    private var filterRow: some View {
        HStack(spacing: 8) {
            filterChip("", label: "全部")
            filterChip("meeting", label: "会议")
            filterChip("course", label: "课程")
        }
    }

    private func filterChip(_ value: String, label: String) -> some View {
        let selected = filter == value
        return Button {
            filter = value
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
    }

    // MARK: - List

    @ViewBuilder
    private var content: some View {
        if loading && notes.isEmpty {
            HStack {
                Spacer()
                ProgressView("正在加载笔记…")
                Spacer()
            }
            .padding(.top, 40)
        } else if notes.isEmpty {
            VStack(spacing: 6) {
                Text(query.isEmpty && filter.isEmpty ? "还没有笔记" : "没有符合条件的笔记")
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(Brand.onSurface)
                Text(query.isEmpty && filter.isEmpty ? "完成录音并同步后，笔记会整理在这里" : "换个关键词或筛选条件试试")
                    .font(.footnote)
                    .foregroundStyle(Brand.onSurfaceVariant)
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 40)
        } else {
            Text(summaryLine)
                .font(.footnote)
                .foregroundStyle(Brand.onSurfaceVariant)
            ForEach(notes) { note in
                NavigationLink {
                    NoteDetailView(jobId: note.jobId)
                } label: {
                    noteCard(note)
                }
                .buttonStyle(.plain)
            }
            if notes.count < total {
                Button {
                    Task { await loadMore() }
                } label: {
                    Group {
                        if loadingMore {
                            ProgressView().tint(Brand.primary)
                        } else {
                            Text("加载更多")
                                .font(.subheadline.weight(.medium))
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .tint(Brand.primary)
                .disabled(loadingMore)
            }
        }
    }

    private var summaryLine: String {
        if !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || !filter.isEmpty {
            return "搜索结果 · 共 \(total) 条"
        }
        return "共 \(total) 条笔记"
    }

    private func noteCard(_ note: NoteItem) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack(alignment: .top, spacing: 8) {
                Text(noteTitle(note))
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.onSurface)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                statusBadge(note)
            }
            if let topic = note.topic, !topic.isEmpty {
                Text(topic)
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.primary)
                    .lineLimit(1)
            }
            if let summary = note.summary, !summary.isEmpty {
                Text(summary)
                    .font(.footnote)
                    .foregroundStyle(Brand.onSurfaceVariant)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
            }
            Text(metaLine(note))
                .font(.caption)
                .foregroundStyle(Brand.onSurfaceVariant)
        }
        .brandCard(padding: 14)
    }

    private func noteTitle(_ note: NoteItem) -> String {
        let title = note.title?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return title.isEmpty ? "未命名笔记" : title
    }

    private func metaLine(_ note: NoteItem) -> String {
        var parts: [String] = []
        let date = ISODateText.short(note.createdAt)
        if !date.isEmpty { parts.append(date) }
        if let duration = note.durationS, duration > 0 {
            parts.append(AccountValidation.formatDuration(seconds: duration))
        }
        let type: String
        switch note.contentType ?? "" {
        case "meeting": type = "会议"
        case "course": type = "课程"
        default: type = ""
        }
        if !type.isEmpty { parts.append(type) }
        return parts.joined(separator: " · ")
    }

    @ViewBuilder
    private func statusBadge(_ note: NoteItem) -> some View {
        if let status = note.summaryStatus, status != "ready" {
            StatusPill(text: status == "pending" ? "待整理" : "仅转写", tint: Brand.secondary)
        }
    }

    // MARK: - Data

    @MainActor
    private func reload() async {
        loading = notes.isEmpty
        defer { loading = false }
        do {
            let page = try await model.api.listNotes(query: query, contentType: filter, limit: pageSize, offset: 0)
            notes = page.items
            total = page.total
            errorMessage = nil
        } catch {
            guard !Task.isCancelled else { return }
            errorMessage = notes.isEmpty
                ? error.friendlyMessage
                : "刷新失败，仍显示已有笔记：\(error.friendlyMessage)"
        }
    }

    @MainActor
    private func loadMore() async {
        guard !loadingMore, notes.count < total else { return }
        loadingMore = true
        defer { loadingMore = false }
        do {
            let page = try await model.api.listNotes(
                query: query, contentType: filter, limit: pageSize, offset: notes.count
            )
            let existing = Set(notes.map { $0.jobId })
            notes.append(contentsOf: page.items.filter { !existing.contains($0.jobId) })
            total = page.total
            errorMessage = nil
        } catch {
            errorMessage = error.friendlyMessage
        }
    }
}
