import SwiftUI
import UniformTypeIdentifiers

/// The Agent tab: the character, what is ready, the task, saved intents, and Start pinned at the bottom.
struct HomeView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink
    let feed: TaskScreen  // not observed: a new frame re-renders only the run card's thumbnail
    @ObservedObject var agent: AgentLoop
    @ObservedObject var settings: Settings
    @ObservedObject var intents: IntentStore
    @ObservedObject var recorder: DemoRecorder
    // Kept outside the view: in a run in the background RootView drops the tabs (main thread), and an @State draft
    // was gone when the app came back (2026-12-07: typed text, then an intent's ▶, the field was empty on return)
    @SceneStorage("home.task") private var task = ""
    @State private var shakes: CGFloat = 0  // the Start button shakes when a start couldn't go ahead
    @State private var recordSheet = false
    @State private var pendingReview: ReviewDraft?
    @State private var pendingSetup: SetupPage?
    @State private var importingIntents = false
    @State private var exportingIntents = false
    @State private var askNotifications = false
    @State private var pending: (String, SavedTask?)?
    @State private var naming = false
    @State private var intentName = ""
    @FocusState private var editing: Bool
    @State private var pointAtTask = 0  // "Edit and Run Once": scroll to the task field, flash it, then type there
    @State private var taskFlash = false
    @State private var renaming = false
    @State private var pullingToRefresh = false
    @ObservedObject private var phoneLoad = PhoneLoad.shared
    @State private var pullEnded = Date.distantPast
    @State private var showingDeleteError = false
    @State private var deleteError = ""
    @State private var filling: SavedTask?  // a template's blanks for one run (FillBlanksSheet)

    var body: some View {
        NavigationStack {
            ScrollViewReader { scroll in
            List {
                if MockMode.on {
                    Section {
                        Label("Demo data is on: no board, no model, nothing is tapped or sent. Turn it off in Settings.", systemImage: "theatermasks")
                            .font(.footnote)
                    }
                }
                if phoneLoad.slow {
                    Section {
                        Label(phoneLoad.tip, systemImage: "tortoise").font(.footnote)
                    }
                }
                if !recorder.busy && recorder.error == nil {
                    Section { hero.id("agent-top") }  // a row, not the Section: iOS 16 crashed scrolling to a Section id
                        .listRowBackground(Color.clear)
                        .listRowInsets(EdgeInsets())
                }
                if recorder.busy || recorder.error != nil { RecordingPanel(recorder: recorder).id("recording") }
                if app.help != nil { HelpPanel(app: app).id("agent-help") }
                if let stage = app.recovering { RecoveryPanel(app: app, stage: stage) }
                if !recorder.busy && !recorder.canRetry {
                    if agent.running || app.runMood != nil, let card = runCard { liveSection(card) }
                    taskSection
                    intentSection
                }
            }
            .onValueChange(of: agent.running) { _, running in
                // only on screen: a run starts as the app goes to the background, and iOS 16 crashed in scrollTo
                // there (2026-11-23, iPhone X, EXC_BAD_ACCESS in SwiftUI under this closure)
                if running, UIApplication.shared.applicationState == .active { scroll.scrollTo("agent-top", anchor: .top) }
            }
            .onValueChange(of: pointAtTask) { _, _ in
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 350_000_000)  // the menu closes first
                    withAnimation { scroll.scrollTo("task-field", anchor: .center) }
                    for _ in 0..<2 {
                        try? await Task.sleep(nanoseconds: 250_000_000)
                        withAnimation(.easeInOut(duration: 0.2)) { taskFlash = true }
                        try? await Task.sleep(nanoseconds: 250_000_000)
                        withAnimation(.easeInOut(duration: 0.2)) { taskFlash = false }
                    }
                    editing = true
                }
            }
            .onValueChange(of: app.help) { _, help in
                if help != nil { scroll.scrollTo("agent-help", anchor: .top) }
            }
            .onValueChange(of: recorder.recording) { _, recording in
                if recording { scroll.scrollTo("recording", anchor: .top) }
            }
            .listStyle(.insetGrouped)
            .refreshable {
                pullingToRefresh = true
                defer { pullingToRefresh = false; pullEnded = Date() }
                await app.refreshHomeStatus()
            }
            .overlay(alignment: .top) {
                if app.refreshingStatus && !pullingToRefresh {
                    ProgressView()
                        .accessibilityLabel(Text("Refreshing status…"))
                        .padding(.top, Space.s)
                        .allowsHitTesting(false)
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(Text(verbatim: settings.agentName))
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(for: UUID.self) { id in IntentDetailView(app: app, intents: intents, id: id) }
            .toolbar {
                ToolbarItem(placement: .principal) {
                    Button { renaming = true } label: {
                        HStack(spacing: 4) {
                            Text(verbatim: settings.agentName).font(.headline).foregroundStyle(.primary)
                            Image(systemName: "pencil").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                        }
                    }
                    .accessibilityLabel(Text("Rename \(settings.agentName)"))
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { recordSheet = true } label: {
                        // The circle alone was not read as "record" (Henry, 2026-11-15): a caption under it says so.
                        VStack(spacing: 1) {
                            Image(systemName: recorder.recording ? "record.circle.fill" : "record.circle")
                                .pulsing(recorder.recording)
                            Text(recorder.recording ? "Recording" : "Record").font(.caption2.weight(.medium))
                        }
                        .foregroundStyle(recorder.recording ? Color.red : Color.primary)
                    }
                    .accessibilityHint(Text("New intent"))
                    .accessibilityIdentifier("new-intent")  // the UI tests' handle; its label reads "Record"
                    .disabled(recorder.busy)
                }
                .plainBackground()
            }
            .sheet(isPresented: $recordSheet, onDismiss: finishSourceSelection) {
                RecordSheet(app: app, recorder: recorder, board: board, agent: agent, runs: app.runs, settings: settings,
                            selectedRun: { run in
                                // This entry creates a new intent, even if the source run belonged to one.
                                pendingReview = ReviewDraft(run: run)
                                pendingReview?.showSaveOnOpen = true
                            }, selectedSetup: { pendingSetup = $0 })
            }
            .sheet(isPresented: $renaming) { RenameSheet(settings: settings) }
            .sheet(isPresented: $exportingIntents) { IntentExportSheet(app: app, intents: intents.items) }
            .sheet(item: $filling) { item in FillBlanksSheet(item: item) { start($0, intent: item) } }
            .modifier(FirmwareGate(app: app, updater: app.firmware, board: board, agent: agent, recorder: recorder))
            .modifier(AppUpdateGate())
            .fileImporter(isPresented: $importingIntents, allowedContentTypes: [.esp32Intent, .json]) { result in
                if case .success(let url) = result { app.importIntents(url) }
            }
            .alert("Get notified?", isPresented: $askNotifications) {
                Button("Continue") { Task { await app.notifier.requestPermission(); go() } }
                Button("Not Now", role: .cancel) { UserDefaults.standard.set(true, forKey: Notifier.askedKey); go() }
            } message: {
                Text("I'll tell you when a run is done or needs your help, since you won't see this app while I work. Before paying, sending a message or deleting anything I stop and ask you in a notification: press and hold it to answer. While Screen Mirroring is on, iOS hides notifications unless Settings › Notifications › Screen Sharing › Allow Notifications is on.")
            }
            .overlay {
                if app.departing {
                    DepartureOverlay(problem: app.homeHint) {
                        Task { await app.stopAgent(by: "departure") }
                    }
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
            .overlay(alignment: .topTrailing) {  // right under the record button
                if !agent.running && !app.startingAgent && !recorder.busy && !recorder.canRetry {
                    CalibrateButton(calibrator: app.calibrator, board: board, pointer: app.pointer)
                        .padding(.trailing, Space.l).padding(.top, Space.xs)
                }
            }
            .safeAreaInset(edge: .bottom) {
                if recorder.recording { RecordingControls(recorder: recorder) }
                else if !app.departing && !recorder.busy && !recorder.canRetry { bottomBar }
            }
            .overlay(alignment: .bottom) {
                if let toast = app.toast {
                    ToastView(text: toast.text)
                        .padding(.bottom, 96)  // just above the Start button
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                        .task(id: toast.id) {
                            try? await Task.sleep(nanoseconds: 3_500_000_000)
                            if app.toast?.id == toast.id { app.toast = nil }
                        }
                        .onTapGesture { app.toast = nil }
                }
            }
            .animation(.spring(response: 0.35, dampingFraction: 0.8), value: app.toast)
            .onValueChange(of: app.toast) { _, toast in
                if toast != nil { withAnimation(.linear(duration: 0.4)) { shakes += 1 } }
            }
            .alert("Save as intent", isPresented: $naming) {
                TextField("Name", text: $intentName)
                Button("Save") { intents.add(name: intentName, prompt: task); Haptics.success() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Run it again later with one tap.")
            }
            .alert("Could not delete run", isPresented: $showingDeleteError) {} message: {
                Text(verbatim: deleteError)
            }
            .animation(.spring(response: 0.4, dampingFraction: 0.85), value: agent.running)
            }
        }
    }

    private func finishSourceSelection() {
        if let pendingReview { app.review = pendingReview; self.pendingReview = nil }
        if let pendingSetup { app.setupPage = pendingSetup; self.pendingSetup = nil }
    }

    // MARK: - hero

    private var hero: some View {
        VStack(spacing: Space.m) {
            FirmwareBanner(updater: app.firmware)
            AppUpdateBanner(firmware: app.firmware)
            MirrorHintBanner(app: app, busy: agent.running || app.startingAgent)
            PokeableFace(mood: editing ? .listening : app.mood, look: lookAt, busy: app.agent.running,
                         onInteract: { Task { await app.refreshHomeStatus() } })
                .frame(width: 128, height: 143)
                .padding(.top, Space.s)
            Text(greeting)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, Space.xl)
            StatusChips(app: app, board: board, pointer: app.pointer, calibrator: app.calibrator)
            PointerHelp(app: app, calibrator: app.calibrator, board: board, busy: agent.running || app.startingAgent)
            if !agent.running && !app.startingAgent {
                RelativePointerOffer(calibrator: app.calibrator).padding(.horizontal, Space.l)
            }
            CheckUpBanner(check: app.healthCheck)
            if !app.refreshingStatus, let error = app.statusRefreshError {
                Text(verbatim: error).font(.footnote).foregroundStyle(.secondary)
                    .multilineTextAlignment(.center).padding(.horizontal, Space.l)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.bottom, Space.s)
    }

    /// Where the eyes look while acting: toward the last tap.
    private var lookAt: CGPoint {
        guard let s = agent.steps.last, let x = s["x"]?.double, let y = s["y"]?.double else { return .zero }
        return CGPoint(x: x / 500 - 1, y: y / 500 - 1)
    }

    private var greeting: LocalizedStringKey {
        if app.help != nil { return "I need your help with one step." }
        if app.recovering != nil { return "The connection dropped. I'll go on when it's back." }
        if recorder.recording { return "I'm watching. Do the task, then stop the recording." }
        if agent.running { return "Working on it. Watch the Dynamic Island, or stop me anytime." }
        switch app.runMood {
        case .success: return "Done! Open Runs to replay what I did."
        case .failure: return "That did not work out. The replay shows where I got stuck."
        default: break
        }
        if !board.connected { return "Plug me into the USB-C port to wake me up." }
        if blocker != nil { return "Almost there. Tap an orange item to finish setup." }
        return "Hi, I'm \(settings.agentName). Tell me what to do on this iPhone."
    }

    // MARK: - sections

    private var runCard: RunCardSnapshot? {
        RunCardSnapshot.select(running: agent.running, liveTask: agent.task, liveSteps: agent.steps,
                               liveFrame: feed.frame, storedRun: agent.running ? nil : app.runs.run(app.runID))
    }

    private func liveSection(_ card: RunCardSnapshot) -> some View {
        HeaderSection {
            HStack(alignment: .top, spacing: Space.m) {
                RunThumbnail(feed: feed, card: card)
                .frame(width: 64, height: 138)
                .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                VStack(alignment: .leading, spacing: Space.s) {
                    Text(verbatim: card.task).font(.headline).lineLimit(2)
                    if let last = card.lastStep {
                        Label { Text(verbatim: StepText.line(last)).lineLimit(3) } icon: {
                            Image(systemName: StepText.symbol(last["action"]?.str))
                        }
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    }
                    ProgressView(value: Double(min(card.moveCount, agent.stepLimit)), total: Double(agent.stepLimit))
                    Group {
                        if agent.notebook.items.isEmpty { Text("Step \(card.moveCount)") }
                        else { Text("Step \(card.moveCount) · \(agent.notebook.items.count) items listed") }
                    }
                    .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                    if agent.running { SteerField(app: app) }
                    if !agent.running && app.canResume {  // stopped before done: go on from its screen
                        Button { Task { await app.resumeRun() } } label: { Label("Continue", systemImage: "play.fill") }
                            .buttonStyle(.bordered).controlSize(.small)
                    }
                }
            }
            .padding(.vertical, Space.xs)
            .handsyRunAnnotation(liveRunID)  // Siri: "replay this one"
            .swipeActions(edge: .trailing) {  // like the Runs tab; none while a run is going
                if let run = card.storedRun, app.canDeleteRun(run) {
                    Button("Delete", systemImage: "trash", role: .destructive) { delete(run) }
                }
            }
        } header: {
            HStack {
                Text(agent.running ? "Now" : "Last run")
                Spacer()
                if let run = card.storedRun, app.canDeleteRun(run) {
                    Menu("Last run options", systemImage: "ellipsis") {
                        Button("Delete run", systemImage: "trash", role: .destructive) { delete(run) }
                    }
                    .labelStyle(.iconOnly)
                    .foregroundStyle(.secondary)
                    .textCase(nil)
                }
            }
        }
    }

    private func delete(_ run: Run) {
        do { try app.deleteRun(run) }
        catch { deleteError = error.localizedDescription; showingDeleteError = true }
    }

    /// The run this card is about: the one in progress, else the newest recorded one.
    private var liveRunID: String {
        if agent.running, !app.runID.isEmpty { return app.runID }
        return app.runs.runs.first { !$0.id.hasPrefix("rec-") }?.id ?? ""
    }

    private var taskSection: some View {
        HeaderSection {
            TextField(app.threads.current.turns.isEmpty ? "What should I do on this iPhone?" : "Reply, or give a new task",
                      text: $task, axis: .vertical)
                .lineLimit(3...6)
                .focused($editing)
                .submitLabel(.done)
                .id("task-field")
                .listRowBackground(taskFlash ? Color.accentColor.opacity(0.22) : Color(.secondarySystemGroupedBackground))
            if !task.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Button { intentName = ""; naming = true } label: {
                    Label("Save as intent", systemImage: "bookmark")
                }
            }
        } header: {
            HStack {
                Text("Task")
                Spacer()
                Menu {
                    ForEach(IntentStore.examples) { e in
                        Button(e.name) { task = e.prompt; Haptics.tick() }
                    }
                } label: {
                    Label("Examples", systemImage: "sparkles").font(.footnote.weight(.semibold)).textCase(nil)
                }
            }
        }
    }

    private var intentSection: some View {
        HeaderSection {
            ForEach(intents.items) { item in
                NavigationLink(value: item.id) {
                    HStack(spacing: Space.m) {
                        SettingsIcon(symbol: item.symbol, color: IntentTint.color(item.color))
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: item.name).font(.body).foregroundStyle(.primary)
                            Text(verbatim: IntentStore.maskingNumbers(item.prompt)).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer()
                        Button { run(item) } label: {
                            Image(systemName: "play.circle.fill").font(.title2).foregroundStyle(Color.accentColor)
                                .opacity(blocker == nil && !agent.running ? 1 : 0.35)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(Text("Run \(item.name)"))
                    }
                }
                .contextMenu {
                    Button { task = item.prompt; pointAtTask += 1 } label: { Label("Edit and Run Once", systemImage: "pencil") }
                    Button(role: .destructive) { intents.delete(item.id) } label: { Label("Delete", systemImage: "trash") }
                }
                .swipeActions(edge: .trailing) {
                    Button(role: .destructive) { intents.delete(item.id) } label: { Label("Delete", systemImage: "trash") }
                }
            }
            .onMove { intents.move(from: $0, to: $1) }  // touch and hold a row, then drag (iOS 16: no Edit mode needed)
            if intents.items.isEmpty {
                Label("Use New Intent to record a demonstration or save a run.", systemImage: "record.circle")
                    .foregroundStyle(.secondary)
            }
        } header: {
            HStack {
                Text("My intents")
                Spacer()
                Menu {
                    Button { importingIntents = true } label: { Label("Import…", systemImage: "square.and.arrow.down") }
                    Button { exportingIntents = true } label: { Label("Export All…", systemImage: "square.and.arrow.up") }
                        .disabled(intents.items.isEmpty)
                } label: {
                    Image(systemName: "ellipsis.circle").font(.body)
                }
                .accessibilityLabel(Text("Import or export intents"))
            }
        } footer: {
            Text("Tap ▶ to run, tap the row for details. Touch and hold to drag it into place, swipe left to delete.")
        }
    }

    // MARK: - bottom

    private var bottomBar: some View {
        BottomBar {
            if app.stopping {  // Stop was tapped: wait for input to be handed back
                Button {} label: { Label("Stopping…", systemImage: "stop.fill") }
                    .buttonStyle(BigButton(tint: Palette.stop))
                    .disabled(true)
            } else if app.startingAgent {
                Button { Task { await app.stopAgent() } } label: { Label("Cancel", systemImage: "xmark") }
                    .buttonStyle(BigButton(tint: Palette.stop))
            } else if agent.running {
                Button {
                    Haptics.stop()
                    Task { await app.stopAgent() }
                } label: { Label("Stop", systemImage: "stop.fill") }
                .buttonStyle(BigButton(tint: Palette.stop))
            } else {
                Button { let text = task; task = ""; start(text) } label: { Label("Start", systemImage: "play.fill") }
                    .buttonStyle(BigButton())
                    .modifier(Shake(shakes: shakes))
                    .disabled(task.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || blocker != nil
                              || app.departing || app.startingAgent || recorder.busy)
                if let blocker {
                    Button { app.setupPage = blocker.page } label: {
                        Label(blocker.text, systemImage: "exclamationmark.circle").font(.footnote)
                    }
                    .tint(Palette.warning)
                } else if app.settings.provider == .handsyTrial && !Trial.shared.keyed {
                    // Henry 2026-11-30 (#1395): a run waiting on a confirm met the free line's end and the user never knew
                    Label("Free line: each task runs up to 60 minutes.", systemImage: "clock")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
    }

    private func run(_ item: SavedTask) {
        // iOS 27: a pull down to refresh that began on a row's play button ran that intent when the finger lifted
        // (2026-11-25, Henry's video: the pull ran "测1 汽水音乐" and the list jumped to the top)
        guard !Self.pullTapped(pulling: pullingToRefresh, ended: pullEnded) else {
            DebugLog.write("home: play tapped during a pull to refresh; not run")
            return
        }
        if item.builtin != nil { return start(item.prompt, intent: item) }  // runs in the app, needs no setup
        // Neither the task field (what was typed there stays) nor a silent no-op: a ▶ that cannot run says why
        // (2026-12-07: it dimmed and did nothing, and put the intent's text over what was typed).
        if let why = notNow {
            Haptics.failure()
            app.toast = AppModel.Toast(text: why)
            return
        }
        if item.unfilled { filling = item; return }  // a template: its blanks for this run only
        start(item.prompt, intent: item)
    }

    /// A play tap that is the end of a pull to refresh: during it, or within `pullGrace` after it.
    nonisolated static let pullGrace = 0.8
    nonisolated static func pullTapped(pulling: Bool, ended: Date, now: Date = Date()) -> Bool {
        pulling || now.timeIntervalSince(ended) < pullGrace
    }

    /// The first Start asks for notifications (one line why), then the character takes off.
    private func start(_ text: String, intent: SavedTask? = nil) {
        Haptics.start()
        editing = false
        pending = (text, intent)
        if Notifier.asked { go() } else { askNotifications = true }
    }

    private func go() {
        guard let (text, intent) = pending else { return }
        pending = nil
        Task { await app.run(text, intent: intent) }
    }

    /// The first thing missing before a run, and the setup page that fixes it.
    /// Why an intent's ▶ cannot run now, for its toast; nil when it can.
    private var notNow: String? {
        if agent.running || app.startingAgent { return String(localized: "A task is running. Stop it first.") }
        if recorder.busy { return String(localized: "A recording is going. Finish it first.") }
        guard let blocker else { return nil }
        switch blocker.page {
        case .connect: return String(localized: "Connect the board")
        case .see: return String(localized: "Start Screen Mirroring")
        case .brain: return String(localized: "Set up the model")
        default:
            if board.status?.needsWirelessPointer == true { return String(localized: "Pair the Bluetooth pointer") }
            if !app.calibrator.hasValidCalibration { return String(localized: "Calibrate the pointer") }
            return String(localized: "Waiting for the mouse…")
        }
    }

    private var blocker: (text: LocalizedStringKey, page: SetupPage)? {
        if !board.connected { return ("Connect the board", .connect) }
        if board.status?.needsWirelessPointer == true { return ("Pair the Bluetooth pointer", .act) }
        if let status = board.status, status.board != nil, status.inputState == nil { return ("Waiting for the mouse…", .act) }
        if !app.onDeviceCapture && board.status?.ap != "streaming" { return ("Start Screen Mirroring", .see) }
        if !app.calibrator.hasValidCalibration { return ("Calibrate the pointer", .act) }
        if !app.modelReady { return ("Set up the model", .brain) }
        return nil
    }
}

/// Rename the agent (title, greeting, Live Activity).
struct RenameSheet: View {
    @ObservedObject var settings: Settings
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""

    var body: some View {
        NavigationStack {
            Form {
                HeaderSection {
                    TextField("Name", text: $name).submitLabel(.done).onSubmit(save)
                } footer: {
                    Text("Shown on the Agent tab, in greetings and in the Live Activity.")
                }
            }
            .navigationTitle("Rename Agent")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save) }
            }
            .onAppear { name = settings.agentName }
        }
        .presentationDetents([.height(240)])
    }

    private func save() {
        settings.agentName = name
        dismiss()
    }
}

/// The run card's screen: the live frame while a run goes, else the run's cover. Its own view, so each new frame
/// re-renders only this thumbnail, and decodes nothing while the app is in the background.
private struct RunThumbnail: View {
    @ObservedObject var feed: TaskScreen
    let card: RunCardSnapshot
    @Environment(\.scenePhase) private var phase

    var body: some View {
        if let img = image {
            Image(uiImage: img).resizable().scaledToFit()
        } else {
            Color(uiColor: .tertiarySystemFill)
        }
    }

    private var image: UIImage? {
        guard card.storedRun == nil else { return card.cover.flatMap { UIImage(contentsOfFile: $0.path) } }
        guard phase != .background else { return nil }
        return (feed.frame ?? card.frame).flatMap { UIImage(data: $0) }
    }
}
