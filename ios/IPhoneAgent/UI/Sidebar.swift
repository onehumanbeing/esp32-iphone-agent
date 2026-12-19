import SwiftUI

enum SidebarPart: String { case chats, runs }

/// The left drawer, from the three lines at a page's top: a new chat, past chats and every run's record, and at the
/// bottom the model and Settings.
struct Sidebar: View {
    @ObservedObject var app: AppModel
    @ObservedObject var threads: ThreadStore
    @ObservedObject var runs: RunStore
    @ObservedObject var settings: Settings
    @State private var chats: [ThreadStore.Summary] = []
    @State private var importingRun = false
    @State private var bulkDelete: Bool?
    @State private var renaming: ThreadStore.Summary?
    @State private var name = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: Space.m) {
                PokeableFace(mood: app.mood).frame(width: 34, height: 38).allowsHitTesting(false)
                Text(verbatim: settings.agentName).font(.headline)
                Spacer()
                // the right of the header belongs to the part shown: New chat for Chats, the runs' tools for Runs
                if app.sidebarPart == .runs {
                    RunsMenu(runs: runs, importing: $importingRun, bulkDelete: $bulkDelete)
                } else {
                    Button { newChat() } label: { Image(systemName: "square.and.pencil").font(.system(size: 18, weight: .medium)) }
                        .tint(.primary)
                        .accessibilityLabel(Text("New chat"))
                        .accessibilityIdentifier("sidebar-new-chat")
                }
            }
            .padding(.horizontal, Space.l).padding(.vertical, Space.m)
            Picker("Show", selection: $app.sidebarPart) {
                Text("Chats").tag(SidebarPart.chats)
                Text("Runs").tag(SidebarPart.runs)
            }
            .pickerStyle(.segmented)
            .padding(.horizontal, Space.l).padding(.bottom, Space.s)
            .accessibilityIdentifier("sidebar-part")
            switch app.sidebarPart {
            case .chats: List { chatRows }.listStyle(.plain).scrollContentBackground(.hidden)
            case .runs: RunsView(app: app, runs: runs, agent: app.agent, importing: $importingRun, bulkDelete: $bulkDelete)
            }
            Divider()
            VStack(spacing: 0) {
                bottomRow("Model", "brain", value: modelName, id: "sidebar-model") {
                    app.setupPage = .brain
                }
                bottomRow("Settings", "gearshape", value: nil, id: "sidebar-settings") { app.showSettings = true }
            }
            .padding(.vertical, Space.xs)
        }
        .background(Palette.grouped.ignoresSafeArea())
        .onAppear(perform: reload)
        .alert("Rename", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
            TextField("Name", text: $name)
            Button("Save") {
                if let renaming { threads.rename(renaming.id, to: name) }
                reload()
            }
            Button("Cancel", role: .cancel) {}
        }
        .onValueChange(of: threads.current) { _, _ in reload() }
    }

    // MARK: - chats

    @ViewBuilder private var chatRows: some View {
        if chats.isEmpty {
            Text("What you ask me is kept here, so you can pick it up again.")
                .font(.footnote).foregroundStyle(.secondary).listRowBackground(Color.clear).listRowSeparator(.hidden)
        }
        ForEach(chats) { chat in
            Button { open(chat) } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: chat.title).font(.subheadline).lineLimit(2)
                        .fontWeight(chat.id == threads.current.id ? .semibold : .regular)
                    Text(verbatim: subtitle(chat)).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .listRowBackground(chat.id == threads.current.id ? Palette.surface : Color.clear)
            .listRowSeparator(.hidden)
            // a long press, not a swipe: the drawer itself goes away with a swipe to the left
            .contextMenu {
                Button { name = chat.title; renaming = chat } label: { Label("Rename", systemImage: "pencil") }
                Button(role: .destructive) { threads.delete(chat.id); reload() } label: { Label("Delete", systemImage: "trash") }
            }
        }
    }

    private func subtitle(_ chat: ThreadStore.Summary) -> String {
        let date = chat.date.formatted(.relative(presentation: .named))
        return chat.runs == 0 ? date : String(localized: "\(chat.runs) runs") + " · " + date
    }

    // MARK: - the bottom

    private func bottomRow(_ title: LocalizedStringKey, _ symbol: String, value: String?, id: String, action: @escaping () -> Void) -> some View {
        Button { close(); action() } label: {
            HStack(spacing: Space.m) {
                Image(systemName: symbol).font(.system(size: 17, weight: .medium)).frame(width: 26)
                Text(title).font(.body)
                Spacer(minLength: Space.s)
                if let value { Text(verbatim: value).font(.footnote).foregroundStyle(.secondary).lineLimit(1) }
            }
            .padding(.horizontal, Space.l).frame(minHeight: 46)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(id)
    }

    /// What the user picked, never the free line's internal model id.
    private var modelName: String? {
        if MockMode.on { return "Demo" }
        guard app.modelReady else { return nil }
        if settings.provider == .handsyTrial {
            return Trial.shared.keyed ? String(localized: "Manina AI Plan") : ModelProvider.handsyTrial.title
        }
        return settings.currentModel ?? String(localized: "Auto")
    }

    private func newChat() {
        Haptics.tick()
        app.chat.cancel()
        threads.newChat()
        app.tab = .agent
        close()
    }

    private func open(_ chat: ThreadStore.Summary) {
        Haptics.tick()
        app.chat.cancel()
        guard threads.open(chat.id) else { return reload() }
        app.tab = .agent
        close()
    }

    private func close() { app.showSidebar = false }

    private func reload() {
        runs.reload()
        chats = threads.history()
    }
}

/// Puts the sidebar over a page: it slides in from the left with an ease-out, the page dims, and a tap on the page
/// puts it away. It follows a finger dragging it to the left, on the drawer or on the page; a
/// swipe to the right on the chat brings it out (ChatView).
struct SidebarHost: ViewModifier {
    @ObservedObject var app: AppModel
    @GestureState private var drag: CGFloat = 0

    func body(content: Content) -> some View {
        content.overlay {
            GeometryReader { geo in
                let width = min(330, geo.size.width * 0.84)
                // sideways only: up and down is the lists' own scrolling
                let pull = DragGesture(minimumDistance: 12)
                    .updating($drag) { value, state, _ in
                        if abs(value.translation.width) > abs(value.translation.height) { state = value.translation.width }
                    }
                    .onEnded { value in
                        guard abs(value.translation.width) > abs(value.translation.height) else { return }
                        if value.translation.width < -60 || value.predictedEndTranslation.width < -width / 2 { app.showSidebar = false }
                    }
                ZStack(alignment: .leading) {
                    if app.showSidebar {
                        Color.black.opacity(0.28 * (1 - min(1, max(0, -drag / width)))).ignoresSafeArea()
                            .onTapGesture { app.showSidebar = false }
                            .gesture(pull)
                            .transition(.opacity)
                            .accessibilityIdentifier("sidebar-dim")
                        Sidebar(app: app, threads: app.threads, runs: app.runs, settings: app.settings)
                            .frame(width: width)
                            .offset(x: min(0, drag))
                            .simultaneousGesture(pull)
                            .transition(.move(edge: .leading))
                    }
                }
            }
        }
        .animation(.easeOut(duration: 0.26), value: app.showSidebar)
        .animation(.easeOut(duration: 0.2), value: drag == 0)  // let go before the end: it slides back
    }
}
