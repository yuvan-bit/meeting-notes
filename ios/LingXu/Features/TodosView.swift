import SwiftUI

enum TodoPresentation {
    static func dueText(_ item: TodoItem) -> String? {
        if let text = item.dueText?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty {
            return text
        }
        if let date = item.dueDate, !date.isEmpty { return date }
        if let at = item.dueAt, !at.isEmpty {
            let short = ISODateText.short(at)
            return short.isEmpty ? nil : short
        }
        return nil
    }

    static func sourceText(_ item: TodoItem) -> String? {
        if let source = item.sourceTitle?.trimmingCharacters(in: .whitespacesAndNewlines), !source.isEmpty {
            return "来自 \(source)"
        }
        return nil
    }
}

struct TodosView: View {
    @Environment(AppModel.self) private var model

    @State private var todos: [TodoItem] = []
    @State private var loading = false
    @State private var errorMessage: String?
    @State private var showingAdd = false

    private var active: [TodoItem] {
        todos.filter { $0.status != "done" && $0.status != "dismissed" && $0.status != "cancelled" }
    }

    private var done: [TodoItem] {
        todos.filter { $0.status == "done" }
    }

    var body: some View {
        NavigationStack {
            List {
                if let errorMessage {
                    Section {
                        ErrorBanner(message: errorMessage)
                            .listRowBackground(Color.clear)
                            .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                    }
                }
                Section {
                    if active.isEmpty {
                        Text(loading ? "正在加载待办…" : "暂无待办事项，点右上角 + 新建。")
                            .font(.footnote)
                            .foregroundStyle(Brand.onSurfaceVariant)
                            .listRowBackground(Brand.surface)
                    } else {
                        ForEach(active) { item in
                            row(item)
                        }
                    }
                } header: {
                    Text("待办")
                        .foregroundStyle(Brand.onSurfaceVariant)
                }
                if !done.isEmpty {
                    Section {
                        ForEach(done) { item in
                            row(item)
                        }
                    } header: {
                        Text("已完成")
                            .foregroundStyle(Brand.onSurfaceVariant)
                    }
                }
            }
            .listStyle(.insetGrouped)
            .scrollContentBackground(.hidden)
            .background(Brand.background.ignoresSafeArea())
            .navigationTitle("待办")
            .navigationBarTitleDisplayMode(.large)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        showingAdd = true
                    } label: {
                        Image(systemName: "plus")
                    }
                    .accessibilityLabel("新建待办")
                }
            }
            .refreshable { await load() }
            .task { await load() }
            .sheet(isPresented: $showingAdd) {
                AddTodoSheet { title, detail in
                    await addTodo(title: title, detail: detail)
                }
            }
        }
    }

    private func row(_ item: TodoItem) -> some View {
        HStack(alignment: .top, spacing: 10) {
            Button {
                Task { await toggle(item) }
            } label: {
                Image(systemName: item.isDone ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(item.isDone ? Brand.primary : Brand.onSurfaceVariant)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(item.isDone ? "恢复为未完成" : "标记为已完成")

            VStack(alignment: .leading, spacing: 4) {
                Text(item.title)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(item.isDone ? Brand.onSurfaceVariant : Brand.onSurface)
                    .strikethrough(item.isDone)
                if let detail = item.detail, !detail.isEmpty {
                    Text(detail)
                        .font(.caption)
                        .foregroundStyle(Brand.onSurfaceVariant)
                        .lineLimit(2)
                }
                if let due = TodoPresentation.dueText(item) {
                    Text(due)
                        .font(.caption)
                        .foregroundStyle(Brand.secondary)
                }
                if let source = TodoPresentation.sourceText(item) {
                    Text(source)
                        .font(.caption2)
                        .foregroundStyle(Brand.onSurfaceVariant)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .listRowBackground(Brand.surface)
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button(role: .destructive) {
                Task { await remove(item) }
            } label: {
                Label("删除", systemImage: "trash")
            }
        }
    }

    // MARK: - Actions

    @MainActor
    private func load() async {
        loading = todos.isEmpty
        defer { loading = false }
        do {
            let page = try await model.api.listTodos(scope: "all")
            todos = page.items
            errorMessage = nil
        } catch {
            guard !Task.isCancelled else { return }
            errorMessage = error.friendlyMessage
        }
    }

    @MainActor
    private func toggle(_ item: TodoItem) async {
        do {
            let updated = item.isDone
                ? try await model.api.reopenTodo(id: item.id)
                : try await model.api.completeTodo(id: item.id)
            if let index = todos.firstIndex(where: { $0.id == updated.id }) {
                todos[index] = updated
            }
            errorMessage = nil
        } catch {
            errorMessage = error.friendlyMessage
        }
    }

    @MainActor
    private func remove(_ item: TodoItem) async {
        do {
            try await model.api.deleteTodo(id: item.id)
            todos.removeAll { $0.id == item.id }
            errorMessage = nil
        } catch {
            if (error as? APIError)?.statusCode == 404 {
                todos.removeAll { $0.id == item.id }
            } else {
                errorMessage = error.friendlyMessage
            }
        }
    }

    @MainActor
    private func addTodo(title: String, detail: String) async -> String? {
        do {
            let created = try await model.api.createTodo(title: title, detail: detail)
            todos.insert(created, at: 0)
            errorMessage = nil
            return nil
        } catch {
            return error.friendlyMessage
        }
    }
}

private struct AddTodoSheet: View {
    @Environment(\.dismiss) private var dismiss
    let onSave: (String, String) async -> String?

    @State private var title = ""
    @State private var detail = ""
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                Section("标题") {
                    TextField("要完成什么？", text: $title)
                }
                Section("备注（可选）") {
                    TextField("补充说明", text: $detail, axis: .vertical)
                        .lineLimit(3...6)
                }
                if let error {
                    Section {
                        ErrorBanner(message: error)
                            .listRowBackground(Color.clear)
                    }
                }
            }
            .navigationTitle("新建待办")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") { save() }
                        .disabled(saving || title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .interactiveDismissDisabled(saving)
        }
    }

    private func save() {
        let cleanTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanTitle.isEmpty else {
            error = "请填写待办标题"
            return
        }
        saving = true
        error = nil
        let cleanDetail = detail.trimmingCharacters(in: .whitespacesAndNewlines)
        Task { @MainActor in
            let failure = await onSave(cleanTitle, cleanDetail)
            saving = false
            if let failure {
                error = failure
            } else {
                dismiss()
            }
        }
    }
}
