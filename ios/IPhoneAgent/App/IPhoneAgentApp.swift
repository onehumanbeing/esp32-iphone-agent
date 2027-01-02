import SwiftUI

@main
enum AppEntry {
    /// The unit tests' host process: they build their own objects, so the app itself (Bluetooth, the video
    /// listener, analytics) stays off. UI tests launch the app normally, without this variable.
    static let hostingUnitTests = ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil

    static func main() {
        if hostingUnitTests { TestHostApp.main() } else { IPhoneAgentApp.main() }
    }
}

struct TestHostApp: App {
    var body: some Scene { WindowGroup { Color.clear } }
}

struct IPhoneAgentApp: App {
    @StateObject private var app = AppModel.shared

    init() {
        FilesLayout.migrate()  // before anything opens a log
        CrashTrace.install()
        _ = AppModel.shared  // also on a background launch for an App Intent, which shows no scene
        CrashReports.shared.start()
        FirstRun.begin(onboarded: AppModel.shared.settings.onboarded)
        Analytics.start()
        Pointer.warmUpTypeable()
    }

    var body: some Scene {
        WindowGroup {
            RootView(app: app, settings: app.settings)
        }
    }
}

/// Chat (the agent), Intents, Activity (runs, results, files). Settings opens from the gear on each of them.
enum AppTab: Hashable { case agent, intents, runs }
/// The Activity tab's segments; `runs` is the page of every run's record, opened from Chats.
enum ActivityPart: String, CaseIterable { case files, results }

/// The setup screens; Home's status chips open the one that fixes a problem.
enum SetupPage: Int, CaseIterable, Identifiable {
    case welcome, connect, see, act, brain
    var id: Int { rawValue }
}

struct RootView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var settings: Settings
    @Environment(\.scenePhase) private var scene
    @AppStorage(RunShare.askedKey) private var privacyAsked = false
    @State private var consent = false
    @ObservedObject private var callGuide = CallGuide.shared

    var body: some View {
        // In the background nothing is on screen, yet every AppModel change (1.5/s in a run) re-ran every tab's
        // body, the Files tab's with file system reads, and the face's animation ticked: all on the main thread,
        // which also carries the board's replies. 2026-11-19 (Gaode): the main thread was busy 44% of a run.
        Group {
            if scene == .background && app.agent.running { Color.clear } else { tabs }  // a run only: edits keep their views
        }
        .alert(Text(verbatim: app.notice ?? ""), isPresented: Binding(get: { app.notice != nil }, set: { if !$0 { app.notice = nil } })) {
            Button("OK") {}
        }
        .confirmationDialog("Send diagnostics?", isPresented: $app.askDiagnostics, titleVisibility: .visible) {
            Button("Send") { Task { app.tell(await DiagnosticReport.send(app)) } }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(verbatim: DiagnosticReport.contents.map { "• " + $0 }.joined(separator: "\n"))
        }
        .fullScreenCover(item: $app.review) { draft in
            Group {
                if draft.showSaveOnOpen {
                    SaveIntentSheet(draft: draft, intents: app.intents) { app.review = nil }
                } else {
                    ReviewView(draft: draft, app: app)
                }
            }
            .onAppear { app.modal(.review, onScreen: true) }
            .onDisappear { app.modal(.review, onScreen: false) }
        }
        .background {
            Color.clear.fullScreenCover(item: $app.setupPage) { page in
            OnboardingView(app: app, board: app.board, feed: app.feed, settings: settings, calibrator: app.calibrator,
                               pointer: app.pointer, start: page)
                .id(page)  // a fresh setup (its own page state) for every start page, e.g. "Run setup again"
                .onAppear { app.modal(.setup, onScreen: true) }
                .onDisappear { app.modal(.setup, onScreen: false) }
            }
        }
        .background { Color.clear.sheet(isPresented: $consent, onDismiss: setUp) { ConsentSheet(settings: settings) } }
        .sheet(item: Binding(get: { app.aiConsentRun.map(PendingRun.init) }, set: { app.aiConsentRun = $0?.task })) { pending in
            SendConsentSheet(settings: settings, model: settings.pendingConsent.model, jev: settings.pendingConsent.jev) {
                Task { await app.startAgent(pending.task) }
            }
            .onAppear { app.modal(.aiConsent, onScreen: true) }
            .onDisappear { app.modal(.aiConsent, onScreen: false) }
        }
        .sheet(isPresented: $app.quickAsk) {
            QuickAskSheet(app: app, intents: app.intents)
                .onAppear { app.modal(.quickAsk, onScreen: true) }
                .onDisappear { app.modal(.quickAsk, onScreen: false) }
        }
        .fullScreenCover(isPresented: $app.inputProbe) {
            InputProbeView()
                .onAppear { app.modal(.inputProbe, onScreen: true) }
                .onDisappear { app.modal(.inputProbe, onScreen: false) }
        }
        .sheet(item: Binding(get: { callGuide.shown }, set: { if $0 == nil { callGuide.closed() } })) { pending in
            CallSetupSheet(pending: pending) {
                if let task = pending.task { Task { await app.run(task, intent: pending.intent) } }
            }
            .onAppear { app.modal(.callGuide, onScreen: true) }
            .onDisappear { app.modal(.callGuide, onScreen: false) }
        }
        .onValueChange(of: callGuide.pending?.id) { _, id in if id != nil { showCallGuide() } }
        .onValueChange(of: scene) { old, new in
            DebugLog.write("scene: \(Self.name(old)) -> \(Self.name(new))")
            DeviceScreen.sceneActive = new == .active
            if new == .active, callGuide.pending != nil { showCallGuide() }  // a call asked for while the app was away
            if new == .active || new == .inactive { app.refreshStandby() }  // starts only from the foreground
            if new == .active { KeyboardBridge.takeEvents().forEach { DebugLog.write("keyboard: \($0)") } }  // the Manina keyboard's lines
            // back after hours with nothing going: a new chat, as at launch (ThreadStore.freshAfter)
            if new == .active, !app.agent.running, !app.startingAgent, app.help == nil, !app.chat.busy { app.threads.freshIfIdle() }
            #if DEBUG
            if new == .active { DevInbox.run() }
            #endif
        }
        .onAppear {
            #if DEBUG
            DevInbox.run()
            #endif
            if privacyAsked { setUp() } else { consent = true }  // what is sent and kept, before setup
            app.probe.install(CalibrationOverlay(calibrator: app.calibrator, probe: app.probe, pointer: app.pointer))
            #if HANDSY_STORE
            HandsyStoreLaunch.start()  // App Store transactions from launch (renewals, approvals); store build only
            #endif
        }
        .modifier(HandsyKeyOffer())
        .onOpenURL { url in
            if url.isFileURL && IntentArchive.isIntentFile(url.lastPathComponent) {  // shared intents
                app.importIntents(url)
                return
            }
            if url.isFileURL && url.pathExtension.lowercased() == "zip" {  // a shared run archive
                do { try app.importRuns(url) } catch { app.say("import: \(error.localizedDescription)") }
                return
            }
            if !url.isFileURL { DebugLog.write("open url: \(url.scheme ?? "?")://\(url.host ?? "")") }
            if HandsyKeyOffer.handle(url) { return }  // iphoneagent://key?k=… from manina.ai
            if url.scheme == "iphoneagent", url.host == "quick" { app.quickAsk = true; return }  // the island's New Task
            if app.handleDebug(url) { return }  // iphoneagent://run?task=…, calibrate, stop, bench, snap
            // iphoneagent://run/<id> from the Live Activity
            guard url.scheme == "iphoneagent", url.host == "run" else { return }
            let id = url.lastPathComponent
            if id.hasPrefix("rec-") { return }  // a recording: its draft opens by itself
            if app.agent.running {
                app.live.opened()  // stale ("Paused by iOS — tap to continue"): the run sends the app away again
                app.tab = .agent
            } else {
                // a finished run: the chat has its card and the answer; the replay opens from the card
                app.review = nil
                app.tab = .agent
            }
        }
    }

    private var tabs: some View {
        TabView(selection: $app.tab) {
            ChatView(app: app, board: app.board, feed: app.screen, agent: app.agent, settings: settings,
                     intents: app.intents, recorder: app.recorder, threads: app.threads, chat: app.chat)
                .modifier(TabEntrance(tab: .agent, selected: app.tab))
                .tabItem { Label("Chat", image: "AgentGlyph") }  // the character, not an SF smiley
                .tag(AppTab.agent)
            IntentsView(app: app, board: app.board, agent: app.agent, intents: app.intents, recorder: app.recorder)
                .modifier(TabEntrance(tab: .intents, selected: app.tab))
                .tabItem { Label("Intents", systemImage: "bookmark.fill") }  // the card's bookmark keeps an intent here
                .tag(AppTab.intents)
            ActivityView(app: app)
                .modifier(TabEntrance(tab: .runs, selected: app.tab))
                .tabItem { Label("Activity", systemImage: "clock") }
                .tag(AppTab.runs)
        }
        .modifier(SidebarHost(app: app))
        .ignoringForeignKeyboard()  // iPad: Spotlight's keyboard from a run left Start in the middle of the screen
        // Settings slides up over the tabs. Not a sheet: its pages open the setup screens, the review and the input
        // probe, which are presented from this root view and could not come up over a sheet.
        .overlay {
            if app.showSettings {
                SettingsView(app: app, settings: settings, board: app.board, close: { app.showSettings = false })
                    .background(Palette.grouped.ignoresSafeArea())
                    .transition(.move(edge: .bottom))
                    .zIndex(1)
            }
        }
        .animation(.spring(response: 0.4, dampingFraction: 0.9), value: app.showSettings)
        .alert("Get notified?", isPresented: asking(.first)) {
            Button("Continue") { Task { await app.notifier.requestPermission(); app.go() } }
            Button("Not Now", role: .cancel) { UserDefaults.standard.set(true, forKey: Notifier.askedKey); app.go() }
        } message: {
            Text("I'll tell you when a run is done or needs your help, since you won't see this app while I work. Before paying, sending a message or deleting anything I stop and ask you in a notification: press and hold it to answer. While Screen Mirroring is on, iOS hides notifications unless Settings › Notifications › Screen Sharing › Allow Notifications is on.")
        }
        .alert("Notifications are off", isPresented: asking(.off)) {
            Button("Open Settings") {
                app.pendingLaunch = nil
                UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!)
            }
            Button("Run Anyway") { app.go() }
            Button("Cancel", role: .cancel) { app.pendingLaunch = nil }
        } message: {
            Text("This iPhone has no Dynamic Island, so while I work in another app a notification is the only place you see my progress, my questions and Stop. Turn on notifications for this app first.")
        }
    }

    private func asking(_ ask: LaunchAsk) -> Binding<Bool> {
        Binding(get: { app.launchAsk == ask }, set: { if !$0, app.launchAsk == ask { app.launchAsk = nil } })
    }

    private func setUp() {
        privacyAsked = true
        BoardQuestion.skipIfOnboarded(settings.onboarded)  // set up before the board question: never asked
        if !settings.onboarded && app.setupPage == nil { app.setupPage = .welcome }
    }
}

private struct PendingRun: Identifiable {
    let task: String
    var id: String { task }
}

extension RootView {
    /// The call guide goes up once the app is in front and no other root modal is moving (CallGuide.shown).
    func showCallGuide() {
        app.presentWhenClear("call guide") { [callGuide] in
            let active = UIApplication.shared.applicationState == .active
            if !active { DebugLog.write("call guide: waits for the app to be in front") }
            callGuide.show(active: active)
        }
    }

    static func name(_ phase: ScenePhase) -> String {
        switch phase {
        case .active: return "active"
        case .inactive: return "inactive"
        case .background: return "background"
        @unknown default: return "unknown"
        }
    }
}

/// A tab's page slides in a little from the side it lies on and fades up: a TabView swaps its pages with no
/// transition of its own, which read as a jump when a link on one tab opens another ("All intents").
struct TabEntrance: ViewModifier {
    let tab: AppTab
    let selected: AppTab
    @State private var shift: CGFloat = 0
    @State private var shown = true
    @Environment(\.accessibilityReduceMotion) private var still

    private static let order: [AppTab] = [.agent, .intents, .runs]

    func body(content: Content) -> some View {
        content
            .offset(x: shift)
            .opacity(shown ? 1 : 0)
            .onValueChange(of: selected) { old, new in
                guard new == tab, old != new, !still else { return }
                let from = Self.order.firstIndex(of: old) ?? 0, to = Self.order.firstIndex(of: new) ?? 0
                (shift, shown) = (to > from ? 28 : -28, false)
                withAnimation(.spring(response: 0.32, dampingFraction: 0.9)) { (shift, shown) = (0, true) }
            }
    }
}
