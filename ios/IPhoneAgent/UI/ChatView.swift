import SwiftUI

/// The Chat tab: the character and what is ready at the top, the conversation (words, intent cards, runs) under it,
/// and the field to type or talk at the bottom. Run sends the app to the background, so a run's progress shows in the
/// Dynamic Island (or a notification, without one) and its result lands back here as a card.
struct ChatView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink
    let feed: TaskScreen  // not observed: a new frame re-renders only the run card's thumbnail
    @ObservedObject var agent: AgentLoop
    @ObservedObject var settings: Settings
    @ObservedObject var intents: IntentStore
    @ObservedObject var recorder: DemoRecorder
    @ObservedObject var threads: ThreadStore
    @ObservedObject var chat: IntentChat
    @StateObject private var dictation = Dictation()
    // Kept outside the view, as the old Home's task field: in a run in the background RootView drops the tabs, and an
    // @State draft was gone when the app came back (2026-12-07)
    @SceneStorage("home.task") private var text = ""
    @State private var chipsOpen = false
    /// How many of the chat's latest entries are drawn; "Show Earlier Messages" adds `Self.page` more (2026-12-08:
    /// List measured every row of a long chat to scroll to the end).
    @State private var shown = Self.page
    static let page = 40
    @State private var path = NavigationPath()
    @State private var recordSheet = false
    @State private var renaming = false
    @State private var consentFor: Held?
    @State private var pullingToRefresh = false
    @State private var pullEnded = Date.distantPast
    @State private var said: ChatNote?  // spoken and sent: shown at once, while the line's model writes it down
    @State private var picture: UIImage?  // attached to the next words
    @State private var runNext = false  // "Just run it" was picked: the card that comes back runs at once
    @FocusState private var editing: Bool
    @Environment(\.scenePhase) private var scene

    private var entries: [ChatThread.Entry] { threads.entries }
    private var busyRun: Bool { agent.running || app.startingAgent }
    private var empty: Bool { entries.isEmpty && !busyRun && !chat.busy && said == nil }
    private var calm: Bool { !recorder.busy && !recorder.canRetry }

    var body: some View {
        NavigationStack(path: $path) {
            ScrollViewReader { scroll in
                List {
                    // A chat, top to bottom: the quick intents while
                    // nothing was said yet, then the conversation, then what the agent has to say now (notices,
                    // a question, a dropped connection), newest at the bottom like any message.
                    if calm {
                        if empty {
                            ChatStarters(app: app, intents: intents, agent: agent,
                                         pulled: { IntentsView.pullTapped(pulling: pullingToRefresh, ended: pullEnded) },
                                         fill: { words in
                                             text = words
                                             DispatchQueue.main.async { editing = true }  // after the list's tap, which puts it away
                                         },
                                         open: { path.append($0) })
                        }
                        ChatNotices(app: app, firmware: app.firmware, check: app.healthCheck, busy: busyRun, now: false)
                        conversation
                        ChatNotices(app: app, firmware: app.firmware, check: app.healthCheck, busy: busyRun, now: true)
                    }
                    if recorder.busy || recorder.error != nil { RecordingPanel(recorder: recorder).id("recording") }
                    if app.help != nil { HelpPanel(app: app).id("agent-help") }
                    if let stage = app.recovering { RecoveryPanel(app: app, stage: stage) }
                    Color.clear.frame(height: 1).listRowBackground(Color.clear).id("end")
                }
                .listStyle(.insetGrouped)
                .listSectionSpacingCompact()
                .refreshable {
                    pullingToRefresh = true
                    defer { pullingToRefresh = false; pullEnded = Date() }
                    await app.refreshHomeStatus()
                }
                .scrollDismissesKeyboard(.interactively)
                // a tap anywhere off the field puts the keyboard away; buttons in the list still get their tap
                .simultaneousGesture(TapGesture().onEnded { if editing { editing = false } })
                // a swipe to the right brings the sidebar out (it goes back with a swipe to the left)
                .simultaneousGesture(DragGesture(minimumDistance: 24).onEnded { drag in
                    if path.isEmpty, drag.translation.width > 70, abs(drag.translation.height) < 50 {
                        Keyboard.hide()
                        app.showSidebar = true
                    }
                })
                .onValueChange(of: entries.count) { _, _ in toEnd(scroll) }
                .onValueChange(of: threads.current.id) { _, _ in shown = Self.page }
                .onValueChange(of: scene) { _, now in if now == .active { toEnd(scroll) } }
                .onValueChange(of: chat.busy) { _, _ in toEnd(scroll) }
                .onValueChange(of: said) { _, _ in toEnd(scroll) }
                .onValueChange(of: agent.running) { _, running in
                    // only on screen: a run starts as the app goes to the background, and iOS 16 crashed in scrollTo there
                    if running, UIApplication.shared.applicationState == .active { toEnd(scroll) }
                }
                .onValueChange(of: app.help) { _, help in if help != nil { scroll.scrollTo("agent-help", anchor: .top) } }
                .onValueChange(of: recorder.recording) { _, on in if on { scroll.scrollTo("recording", anchor: .top) } }
                .onAppear { if !entries.isEmpty { scroll.scrollTo("end", anchor: .bottom) } }
            }
            .toolbar(.hidden, for: .navigationBar)
            .safeAreaInset(edge: .top, spacing: 0) {
                AgentHeader(app: app, agent: agent, settings: settings, mood: mood, look: lookAt, status: statusLine,
                            large: empty && calm, rename: { renaming = true }, autoOpen: empty && calm, open: $chipsOpen) {
                    HeaderCapsule {
                        Button { recordSheet = true } label: { Image(systemName: "record.circle") }
                            .disabled(recorder.busy || busyRun)
                            .accessibilityLabel(Text("Record or Use a Run"))
                            .accessibilityIdentifier("new-intent")
                        Button(action: newChat) { Image(systemName: "square.and.pencil") }
                            .accessibilityLabel(Text("New chat"))
                            .accessibilityIdentifier("new-chat")
                    }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if recorder.recording { RecordingControls(recorder: recorder) }
                else if !app.departing && calm {
                    ChatComposer(app: app, agent: agent, dictation: dictation, text: $text, editing: $editing, send: send, picture: $picture,
                                 waiting: { words in said = words.map { ChatNote(role: .user, text: $0) } })
                    // the page's ground behind them down to the screen's bottom (under the tab bar): the chat scrolled
                    // through between the field and the tab bar
                    .background(LinearGradient(stops: [.init(color: Palette.grouped.opacity(0), location: 0),
                                                       .init(color: Palette.grouped, location: 0.3)],
                                               startPoint: .top, endPoint: .bottom).ignoresSafeArea(edges: .bottom))
                }
            }
            .navigationDestination(for: UUID.self) { id in IntentDetailView(app: app, intents: intents, id: id) }
            .modifier(NewIntentSheet(app: app, isPresented: $recordSheet))
            .sheet(isPresented: $renaming) { RenameSheet(settings: settings) }
            .sheet(item: $consentFor) { held in
                SendConsentSheet(settings: settings, model: true, jev: false) { send(held.words) }
            }
            .modifier(FirmwareGate(app: app, updater: app.firmware, board: board, agent: agent, recorder: recorder))
            .modifier(AppUpdateGate())
            .overlay {
                if app.departing {
                    DepartureOverlay(problem: app.homeHint) { Task { await app.stopAgent(by: "departure") } }
                }
            }
            .overlay(alignment: .top) {
                if let hint = app.homeHint, !app.departing {
                    Label { Text(verbatim: hint) } icon: { Image(systemName: "arrow.up.to.line") }
                        .font(.subheadline.weight(.semibold))
                        .padding(.horizontal, Space.l).padding(.vertical, Space.s)
                        .background(.regularMaterial, in: Capsule())
                        .padding(.top, Space.s)
                        .transition(.move(edge: .top).combined(with: .opacity))
                }
            }
            .animation(.easeOut(duration: 0.25), value: app.homeHint)
            .modifier(ToastHost(app: app, above: 72))  // just above the field
            .animation(.spring(response: 0.4, dampingFraction: 0.85), value: agent.running)
            .animation(.spring(response: 0.4, dampingFraction: 0.85), value: empty)
            .onAppear {
                // the line's model writes the clip down when it is the model in use and sending to it was agreed
                dictation.hear = { wav in
                    guard !MockMode.on, app.settings.provider == .handsyTrial, !app.settings.pendingConsent.model else { return nil }
                    return try? await Trial.shared.hear(wav: wav)
                }
            }
            .onValueChange(of: app.compose) { _, words in
                guard let words else { return }
                (text, app.compose, editing) = (words, nil, true)
            }
        }
    }

    private func toEnd(_ scroll: ScrollViewProxy) {
        withAnimation(.easeOut(duration: 0.25)) { scroll.scrollTo("end", anchor: .bottom) }
    }

    // MARK: - top of the list

    // MARK: - the conversation

    @ViewBuilder private var conversation: some View {
        // not drawn while the app is in the background (2026-12-08): a run starts as the app goes there, and laying
        // out the chat then held the main thread 1–2 s while the run waited for its first frame
        if scene != .background { visibleConversation }
    }

    @ViewBuilder private var visibleConversation: some View {
        let last = entries.last?.id
        let runs = Self.cardRuns(entries)
        let inCards = Set(runs.values.map(\.id))
        let hidden: (ChatThread.Entry) -> Bool = { entry in  // the running run shows as the live card below
            if case .run(let turn) = entry { return agent.running && turn.run == app.runID }
            return false
        }
        let all = entries.filter { !inCards.contains($0.id) && !hidden($0) }
        if all.count > shown {
            Button { shown += Self.page } label: {
                Label("Show Earlier Messages", systemImage: "clock.arrow.circlepath").font(.footnote)
            }
            .buttonStyle(.borderless)  // a list row's default button did not take the tap
            .frame(maxWidth: .infinity)
            .chatRow()
        }
        ForEach(all.suffix(shown)) { entry in
            // a view of its own, not its content: List builds every row's closure to count rows and to find "end"
            // when it scrolls. Defer disk reads until the row appears.
            ChatEntryRow(app: app, agent: agent, intents: intents, entry: entry, turn: runs[entry.id],
                         newest: (runs[entry.id]?.id ?? entry.id) == last, chatBusy: chat.busy, pick: pick, runAsIs: runAsIs, delete: deleteRun)
                .chatRow()
        }
        if busyRun, let card = RunCardSnapshot.select(running: true, liveTask: agent.task.isEmpty ? app.lastTask : agent.task,
                                                      liveSteps: agent.steps, liveFrame: feed.frame, storedRun: nil) {
            LiveRunCard(app: app, agent: agent, feed: feed, card: card).chatRow()
        }
        if let said {
            ChatBubble(note: said, live: false, pick: pick, runAsIs: runAsIs).chatRow()
            ThinkingRow(text: "Listening again…").chatRow()
        }
        if chat.busy { ThinkingRow().chatRow() }
    }


    /// The run each intent card shows: the last one started from it (the same words, after the card). Earlier runs
    /// of the same card keep their own cards above.
    static func cardRuns(_ entries: [ChatThread.Entry]) -> [UUID: ChatTurn] {
        var runs: [UUID: ChatTurn] = [:]
        var cards: [(id: UUID, prompt: String)] = []
        for entry in entries {
            switch entry {
            case .note(let note): if note.role == .draft, let d = note.draft { cards.append((note.id, d.prompt)) }
            case .run(let turn): if let card = cards.last(where: { $0.prompt == turn.ask }) { runs[card.id] = turn }
            }
        }
        return runs
    }

    /// An answer tapped under a question.
    private func pick(_ option: String, justRun: Bool) {
        runNext = justRun
        send(option)
    }

    /// The chat's model gave no answer: the words go to the agent as they are, as before the chat.
    private func runAsIs() {
        guard let words = threads.current.notes?.last(where: { $0.role == .user })?.text, app.canRunNow() else { return }
        app.launch(words)
    }

    /// Words that are not sent stay in the field (typed or said), as the old Start button kept the task.
    private func send(_ words: String) {
        let words = words.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !words.isEmpty else { return }
        if agent.running {
            if app.steer(words, from: "home") {
                text = ""
                Haptics.tick()
                app.toast = AppModel.Toast(text: String(localized: "Added. The agent reads it at its next step."))
            } else { text = words }
            return
        }
        guard !app.startingAgent, !chat.busy else { text = words; return }
        // "continue": the stopped run goes on, when it is this chat's last run (another chat's would start "continue")
        if ChatContext.isContinue(words), app.canResume, threads.current.turns.last?.run == app.runID {
            guard app.canRunNow() else { text = words; return }
            text = ""
            return app.launch(words, words: threads.current.said)  // the chat's last task, maybe its model's words
        }
        // Words go to the model's host like a run's screens do: the same yes first, then the same send.
        guard MockMode.on || app.settings.isConfigured else {
            text = words
            app.setupPage = .brain
            return
        }
        if !MockMode.on, app.settings.pendingConsent.model {
            text = words  // kept if the sheet is closed without agreeing
            consentFor = Held(words: words)
            return
        }
        text = ""
        Haptics.tick()
        let image = picture.flatMap(ChatImages.keep)
        picture = nil
        Task {
            let answer = await chat.send(words, image: image)
            let auto = runNext && !answer.saved  // an answer that runs it was tapped; a card alone waits for Run
            runNext = false
            if auto, let draft = answer.card?.draft, app.blocker == nil {
                app.launch(draft.prompt, intent: intents.item(draft.saved), plan: draft.plan, words: threads.current.said)
            }
        }
    }

    /// Words waiting for the AI service consent sheet.
    private struct Held: Identifiable {
        let words: String
        var id: String { words }
    }

    /// A run card's Delete (the old Home's last-run card had it).
    private func deleteRun(_ run: Run) {
        do { try app.deleteRun(run) }
        catch { app.toast = AppModel.Toast(text: String(localized: "Could not delete run") + ": " + error.localizedDescription) }
    }

    private func newChat() {
        Haptics.tick()
        chat.cancel()
        if threads.current.entries.isEmpty { editing = true; return }  // already a new one: straight to the words
        withAnimation(.spring(response: 0.4, dampingFraction: 0.85)) { threads.newChat() }
    }

    // MARK: - the character

    private var mood: Mood {
        if dictation.listening || editing { return .listening }
        if chat.busy { return .thinking }
        return app.mood
    }

    /// Where the eyes look while acting: toward the last tap.
    private var lookAt: CGPoint {
        guard let s = agent.steps.last, let x = s["x"]?.double, let y = s["y"]?.double else { return .zero }
        return CGPoint(x: x / 500 - 1, y: y / 500 - 1)
    }

    private var statusLine: ChatStatus {
        if dictation.listening { return .init(text: "Listening…", tone: .busy) }
        if chat.busy { return .init(text: "Planning…", tone: .busy) }
        return app.statusLine
    }
}

extension View {
    /// A row of the chat: no card behind it, no separator, its own small margins.
    func chatRow() -> some View {
        listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
            .listRowInsets(EdgeInsets(top: Space.xs, leading: 0, bottom: Space.xs, trailing: 0))
    }

    @ViewBuilder func listSectionSpacingCompact() -> some View {
        if #available(iOS 17, *) { listSectionSpacing(.compact) } else { self }
    }
}

/// One entry of the chat as one list row (2026-12-08: a row that was one view or two made List build every entry).
private struct ChatEntryRow: View {
    let app: AppModel, agent: AgentLoop, intents: IntentStore
    let entry: ChatThread.Entry
    /// The run an intent card started, for a card.
    let turn: ChatTurn?
    let newest: Bool, chatBusy: Bool
    let pick: (String, Bool) -> Void, runAsIs: () -> Void, delete: (Run) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 2 * Space.xs) {
            switch entry {
            case .note(let note):
                if note.role == .draft {
                    IntentCard(app: app, agent: agent, intents: intents, note: note, turn: turn, newest: newest && turn != nil,
                               delete: delete)
                    if let turn, !(agent.running && turn.run == app.runID) { reply(turn, retry: false) }
                } else {
                    ChatBubble(note: note, live: newest && !chatBusy, pick: pick, runAsIs: runAsIs)
                }
            case .run(let turn):
                RunTurnCard(app: app, turn: turn, newest: newest, delete: delete,
                            live: .init(app: app, turn: turn, newest: newest)).equatable()
                reply(turn, retry: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func reply(_ turn: ChatTurn, retry: Bool) -> some View {
        RunReply(app: app, turn: turn, retry: retry, resumable: turn.run == app.runID && app.canResume,
                 canStart: !(agent.running || app.startingAgent)).equatable()
    }
}
