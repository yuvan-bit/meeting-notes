import SwiftUI

struct TodayView: View {
    @Environment(AppModel.self) private var model

    @State private var briefing: DailyBriefing?
    @State private var nextTodo: TodoItem?
    @State private var loading = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    header
                    greeting
                    briefingSection
                    todoSection
                    quickActions
                }
                .padding(16)
            }
            .brandScreenBackground()
            .toolbar(.hidden, for: .navigationBar)
            .refreshable { await load() }
            .task { await load() }
        }
    }

    // MARK: - Header

    private var header: some View {
        HStack(alignment: .center) {
            VStack(alignment: .leading, spacing: 2) {
                Text(Self.dateLabel(Date()))
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.onSurfaceVariant)
                Text(Self.weekdayLabel(Date()))
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(Brand.onSurface)
            }
            Spacer()
            Button {
                model.tab = .profile
            } label: {
                AvatarCircle(image: model.avatarImage, initial: model.avatarInitial, size: 46)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("个人主页")
        }
    }

    private var greeting: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("你好，\(model.nickname)")
                .font(.system(size: 28, weight: .bold, design: .serif))
                .foregroundStyle(Brand.onSurface)
                .lineLimit(1)
                .minimumScaleFactor(0.7)
            Text("记录，让日常有序。")
                .font(.subheadline)
                .foregroundStyle(Brand.onSurfaceVariant)
        }
    }

    // MARK: - Briefing

    private var briefingSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("今日简报")
                    .font(.headline)
                    .foregroundStyle(Brand.onSurface)
                Spacer()
                if loading {
                    ProgressView().controlSize(.small)
                }
            }
            if let briefing {
                briefingCard(briefing)
            } else {
                Text(loading ? "正在获取今日简报…" : "今日简报暂未生成，稍后再来看看。")
                    .font(.footnote)
                    .foregroundStyle(Brand.onSurfaceVariant)
                    .brandCard()
            }
        }
    }

    private func briefingCard(_ briefing: DailyBriefing) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            if let date = briefing.date, !date.isEmpty {
                Text(Self.briefingDateLabel(date))
                    .font(.caption)
                    .foregroundStyle(Brand.onSurfaceVariant)
            }
            if let headline = briefing.headline, !headline.isEmpty {
                Text(headline)
                    .font(.title3.weight(.semibold))
                    .foregroundStyle(Brand.onSurface)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let overview = briefing.overview, !overview.isEmpty {
                Text(overview)
                    .font(.subheadline)
                    .foregroundStyle(Brand.onSurfaceVariant)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if let points = briefing.keyPoints, !points.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    ForEach(Array(points.enumerated()), id: \.offset) { _, point in
                        HStack(alignment: .top, spacing: 8) {
                            Text("•")
                                .font(.footnote.weight(.bold))
                                .foregroundStyle(Brand.secondary)
                            Text(point)
                                .font(.footnote)
                                .foregroundStyle(Brand.onSurface)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                }
            }
            if let sections = briefing.sections, !sections.isEmpty {
                Divider().overlay(Brand.outlineVariant)
                ForEach(sections) { section in
                    let items = section.items ?? []
                    if !items.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            if let title = section.title, !title.isEmpty {
                                Text(title)
                                    .font(.subheadline.weight(.semibold))
                                    .foregroundStyle(Brand.primary)
                            }
                            ForEach(items) { item in
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(item.title ?? "")
                                        .font(.footnote.weight(.medium))
                                        .foregroundStyle(Brand.onSurface)
                                        .fixedSize(horizontal: false, vertical: true)
                                    if let summary = item.summary, !summary.isEmpty {
                                        Text(summary)
                                            .font(.caption)
                                            .foregroundStyle(Brand.onSurfaceVariant)
                                            .fixedSize(horizontal: false, vertical: true)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        .brandCard()
    }

    // MARK: - Todo

    private var todoSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("下一步待办")
                    .font(.headline)
                    .foregroundStyle(Brand.onSurface)
                Spacer()
                Button("全部待办") { model.tab = .todos }
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Brand.primary)
            }
            if let nextTodo {
                Button {
                    model.tab = .todos
                } label: {
                    VStack(alignment: .leading, spacing: 5) {
                        Text(nextTodo.title)
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Brand.onSurface)
                            .multilineTextAlignment(.leading)
                        if let detail = nextTodo.detail, !detail.isEmpty {
                            Text(detail)
                                .font(.caption)
                                .foregroundStyle(Brand.onSurfaceVariant)
                                .lineLimit(2)
                        }
                        if let due = TodoPresentation.dueText(nextTodo) {
                            Text(due)
                                .font(.caption)
                                .foregroundStyle(Brand.secondary)
                        }
                    }
                    .brandCard()
                }
                .buttonStyle(.plain)
            } else {
                Text("暂无待办，点击“全部待办”可以新建。")
                    .font(.footnote)
                    .foregroundStyle(Brand.onSurfaceVariant)
                    .brandCard()
            }
        }
    }

    // MARK: - Quick actions

    private var quickActions: some View {
        HStack(spacing: 12) {
            quickButton(title: "开始录音", subtitle: "记录会议与课堂", systemImage: "mic.fill") {
                model.tab = .record
            }
            quickButton(title: "查看笔记", subtitle: "摘要与逐字稿", systemImage: "note.text") {
                model.tab = .notes
            }
        }
    }

    private func quickButton(title: String, subtitle: String, systemImage: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 7) {
                Image(systemName: systemImage)
                    .font(.title3)
                    .foregroundStyle(Brand.primary)
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(Brand.onSurface)
                Text(subtitle)
                    .font(.caption2)
                    .foregroundStyle(Brand.onSurfaceVariant)
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(Brand.surface)
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(Brand.outlineVariant, lineWidth: 1)
            )
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    // MARK: - Data

    @MainActor
    private func load() async {
        loading = true
        defer { loading = false }
        await model.refreshProfile()
        if let fetched = try? await model.api.latestBriefing() {
            briefing = fetched
        }
        if let page = try? await model.api.listTodos(scope: "active") {
            nextTodo = page.items.first
        }
    }

    // MARK: - Formatting

    private static let dayFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.dateFormat = "M月d日"
        return formatter
    }()

    private static let weekdayFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.dateFormat = "EEEE"
        return formatter
    }()

    private static func dateLabel(_ date: Date) -> String {
        dayFormatter.string(from: date)
    }

    private static func weekdayLabel(_ date: Date) -> String {
        weekdayFormatter.string(from: date)
    }

    /// "2026-12-22" -> "12月22日"; unexpected values are shown unchanged.
    private static func briefingDateLabel(_ raw: String) -> String {
        let parts = raw.trimmingCharacters(in: .whitespaces).split(separator: "-")
        guard parts.count == 3,
              let month = Int(parts[1]), let day = Int(parts[2]),
              (1...12).contains(month), (1...31).contains(day)
        else { return raw }
        return "\(month)月\(day)日"
    }
}
