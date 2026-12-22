import SwiftUI

struct MainTabView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        TabView(selection: $model.tab) {
            TodayView()
                .tabItem { Label("今日", systemImage: "sun.max.fill") }
                .tag(AppTab.today)
            RecordView()
                .tabItem { Label("录音", systemImage: "mic.fill") }
                .tag(AppTab.record)
            NotesView()
                .tabItem { Label("笔记", systemImage: "note.text") }
                .tag(AppTab.notes)
            TodosView()
                .tabItem { Label("待办", systemImage: "checklist") }
                .tag(AppTab.todos)
            ProfileView()
                .tabItem { Label("我的", systemImage: "person.crop.circle") }
                .tag(AppTab.profile)
        }
        .tint(Brand.primary)
        .task { await model.bootstrap() }
    }
}
