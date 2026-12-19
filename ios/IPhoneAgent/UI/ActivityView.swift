import SwiftUI

/// The Activity tab: the files and what runs brought back, each listed straight under the same header as Chat.
/// Past chats and every run's record are in the sidebar.
struct ActivityView: View {
    @ObservedObject var app: AppModel

    var body: some View {
        NavigationStack { LocalFilesView(app: app, activity: true) }.modifier(ToastHost(app: app, above: Space.l))
    }
}

/// Activity's top: the character and its status, as on Chat, the page's menu at the right, and Files | Results.
struct ActivityTop<Menu: View>: View {
    @ObservedObject var app: AppModel
    @ViewBuilder var menu: Menu
    @State private var chipsOpen = false

    var body: some View {
        VStack(spacing: Space.s) {
            AgentHeader(app: app, agent: app.agent, settings: app.settings, mood: app.mood, status: app.statusLine,
                        ground: Palette.background, autoOpen: false, open: $chipsOpen) { menu.labelStyle(.iconOnly).glassCircle() }
                .zIndex(1)  // its chips float over the capsule
            SegmentCapsule(selection: $app.activityPart,
                           items: [(.files, "Files", "folder", "activity-files"), (.results, "Results", "tray.full", "activity-results")])
                .padding(.horizontal, Space.l).padding(.bottom, Space.s)
        }
        .background(Palette.background)
    }
}
