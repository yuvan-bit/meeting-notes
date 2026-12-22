import SwiftUI

@main
@MainActor
struct LingXuApp: App {
    @State private var model = AppModel()

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .tint(Brand.primary)
                .preferredColorScheme(.light)
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Group {
            if model.session.isPaired {
                MainTabView()
            } else {
                LoginView()
            }
        }
        .background(Brand.background.ignoresSafeArea())
    }
}
