import SwiftUI
import UniformTypeIdentifiers

/// The Intents tab: every saved task. ▶ runs one as it is, the row opens its page, + makes a new one (by describing
/// it in the chat, by showing it once, from a past run, or from a file).
struct IntentsView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink  // the ▶ buttons follow what is ready
    @ObservedObject var agent: AgentLoop
    @ObservedObject var intents: IntentStore
    @ObservedObject var recorder: DemoRecorder
    @State private var query = ""
    @State private var recordSheet = false
    @State private var importing = false
    @State private var exporting = false
    @State private var pullingToRefresh = false
    @State private var pullEnded = Date.distantPast
    @State private var filling: SavedTask?  // a template's blanks for one run (FillBlanksSheet)

    private var shown: [SavedTask] {
        let q = query.trimmingCharacters(in: .whitespaces)
        return q.isEmpty ? intents.items : intents.items.filter {
            $0.name.localizedCaseInsensitiveContains(q) || $0.prompt.localizedCaseInsensitiveContains(q)
        }
    }

    var body: some View {
        NavigationStack {
            List {
                if intents.items.isEmpty {
                    EmptyState(mood: .idle, title: "No intents yet",
                               message: "Describe a task in the chat and bookmark its card, or tap + to record one.")
                        .listRowBackground(Color.clear)
                } else {
                    HeaderSection {
                        ForEach(shown) { item in row(item) }
                            .onMove { if query.isEmpty { intents.move(from: $0, to: $1) } }  // touch and hold a row, then drag
                    } footer: {
                        VStack(alignment: .leading, spacing: Space.s) {
                            Text("Tap ▶ to run, tap the row for details. Touch and hold to drag it into place, swipe left to delete.")
                            FreeLineNote(app: app)
                        }
                    }
                }
            }
            .listStyle(.insetGrouped)
            .searchable(text: $query, prompt: Text("Search"))
            .refreshable {
                pullingToRefresh = true
                defer { pullingToRefresh = false; pullEnded = Date() }
                await app.refreshHomeStatus()
            }
            .navigationTitle("Intents")
            .navigationDestination(for: UUID.self) { id in IntentDetailView(app: app, intents: intents, id: id) }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { SidebarButton(app: app) }
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button { app.tab = .agent; app.compose = "" } label: { Label("Describe in Chat", systemImage: "bubble.left") }
                        Button { recordSheet = true } label: { Label("Record or Use a Run", systemImage: "record.circle") }
                            .disabled(recorder.busy)
                        Divider()
                        Button { importing = true } label: { Label("Import…", systemImage: "square.and.arrow.down") }
                        Button { exporting = true } label: { Label("Export…", systemImage: "square.and.arrow.up") }
                            .disabled(intents.items.isEmpty)
                    } label: { Label("New intent", systemImage: "plus") }
                    .accessibilityIdentifier("intents-add")
                }
            }
            .modifier(NewIntentSheet(app: app, isPresented: $recordSheet))
            .sheet(isPresented: $exporting) { IntentExportSheet(app: app, intents: intents.items) }
            .sheet(item: $filling) { item in FillBlanksSheet(item: item) { app.launch($0, intent: item) } }
            .modifier(ToastHost(app: app, above: Space.l))
            .fileImporter(isPresented: $importing, allowedContentTypes: [.esp32Intent, .json]) { result in
                if case .success(let url) = result { app.importIntents(url) }
            }
            .onValueChange(of: recorder.busy) { _, busy in if busy { app.tab = .agent } }  // the recording shows on Chat
        }
    }

    private func row(_ item: SavedTask) -> some View {
        NavigationLink(value: item.id) {
            HStack(spacing: Space.m) {
                SettingsIcon(symbol: item.symbol, color: IntentTint.color(item.color))
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: item.name).font(.body).foregroundStyle(.primary)
                    subtitle(item).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer()
                Button { run(item) } label: {
                    Image(systemName: "play.circle.fill").font(.title2).foregroundStyle(Color.accentColor)
                        .opacity(app.notNow == nil || item.builtin != nil ? 1 : 0.35)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(Text("Run \(item.name)"))
            }
        }
        .contextMenu {
            Button { app.compose = item.prompt; app.tab = .agent } label: { Label("Edit and Run Once", systemImage: "pencil") }
            Button(role: .destructive) { intents.delete(item.id) } label: { Label("Delete", systemImage: "trash") }
        }
        .swipeActions(edge: .trailing) {
            Button(role: .destructive) { intents.delete(item.id) } label: { Label("Delete", systemImage: "trash") }
        }
    }

    /// How it went: the last run and how many worked. Never run: what it does.
    @ViewBuilder private func subtitle(_ item: SavedTask) -> some View {
        if let last = item.runs.last {
            let ok = item.runs.filter(\.ok).count
            HStack(spacing: 5) {
                Circle().fill(last.ok ? Palette.ok : Palette.warning).frame(width: 7, height: 7)
                Text("\(last.date.formatted(.relative(presentation: .named))) · \(ok) of \(item.runs.count) runs OK")
            }
        } else {
            Text(verbatim: IntentStore.maskingNumbers(item.prompt))
        }
    }

    private func run(_ item: SavedTask) {
        // iOS 27: a pull down to refresh that began on a row's play button ran that intent when the finger lifted
        // (the pull ran an intent and the list jumped to the top)
        guard !Self.pullTapped(pulling: pullingToRefresh, ended: pullEnded) else {
            return DebugLog.write("intents: play tapped during a pull to refresh; not run")
        }
        app.play(item) { filling = $0 }
    }

    /// A play tap that is the end of a pull to refresh: during it, or within `pullGrace` after it.
    nonisolated static let pullGrace = 0.8
    nonisolated static func pullTapped(pulling: Bool, ended: Date, now: Date = Date()) -> Bool {
        pulling || now.timeIntervalSince(ended) < pullGrace
    }
}

/// New Intent (record a demonstration, or make one from a past run), from Chat's record button and Intents' +.
struct NewIntentSheet: ViewModifier {
    @ObservedObject var app: AppModel
    @Binding var isPresented: Bool
    @State private var pendingReview: ReviewDraft?
    @State private var pendingSetup: SetupPage?

    func body(content: Content) -> some View {
        content.sheet(isPresented: $isPresented, onDismiss: finish) {
            RecordSheet(app: app, recorder: app.recorder, board: app.board, agent: app.agent, runs: app.runs, settings: app.settings,
                        selectedRun: { run in
                            // This entry creates a new intent, even if the source run belonged to one.
                            pendingReview = ReviewDraft(run: run)
                            pendingReview?.showSaveOnOpen = true
                        }, selectedSetup: { pendingSetup = $0 })
        }
    }

    private func finish() {
        if let pendingReview { app.review = pendingReview; self.pendingReview = nil }
        if let pendingSetup { app.setupPage = pendingSetup; self.pendingSetup = nil }
    }
}
