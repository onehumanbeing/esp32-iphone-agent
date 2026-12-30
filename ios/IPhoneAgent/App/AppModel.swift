import Combine
import Foundation
import UIKit
import os

/// Wires the board, the screen feed, the pointer, the agent and the metrics together.
@MainActor final class AppModel: ObservableObject {
    /// One per process: the UI, App Intents (also when iOS launches the app in the background) and widgets use it.
    static let shared = AppModel()

    struct LogLine: Identifiable {
        let id = UUID()
        let time = Date()
        let text: String
    }

    let settings = Settings()
    let board = BoardLink(mock: MockMode.on)
    let feed: VideoFeed  // AirPlay, through the board
    /// What the agent, the pointer and the run's recording look at: `feed`, or on iOS 27+ the phone's own capture
    /// (CaptureBackend, ScreenCapture.swift).
    let screen: TaskScreen
    /// Set only through setCaptureBackend, which also switches `screen`.
    @Published var captureBackend: CaptureBackend
    var onDeviceCapture: Bool { !MockMode.on && captureBackend == .onDevice }
    /// The ScreenCaptureFeed on iOS 27+ (`ownCapture`), kept as a ScreenSource: its type does not exist before.
    let ownCaptureSource: ScreenSource?
    var screenCleanup: Task<Void, Never>?  // stopping one capture finishes before the next run starts one
    private var lastVideoToken: String?
    private var lastNetRead = 0.0
    let wifiVideo: WifiVideoLink = VideoTransport.current.init()  // video over the board's Wi-Fi; BLE carries it while this is down
    let voice = BoardVoice()  // a StopWatch's mic (yellow held), transcribed on the phone
    let audio = AudioFeed()  // AirPlay audio over that link, transcribed on the phone (Settings › Listen to phone audio)
    private var hearSent: Bool?  // last `hear on|off` the board got on this link
    let metrics = Metrics()
    let traces = MockMode.on
        ? TraceStore(root: FileManager.default.temporaryDirectory.appendingPathComponent("demo-traces"))
        : TraceStore()
    let intents = IntentStore()
    let planCache = PlanCache(folder: PlanCache.defaultFolder)  // an intent's first plan, reused while it is unchanged
    private(set) lazy var runs = RunStore(traces: traces)
    private(set) lazy var threads: ThreadStore = {
        let store = ThreadStore()
        // names come from the line's model when it is the model in use and sending to it was agreed
        store.namer = { [weak self] text, kind in
            guard let self, !MockMode.on, self.settings.provider == .handsyTrial, !self.settings.pendingConsent.model else { return nil }
            return try? await Trial.shared.title(text, kind: kind)
        }
        return store
    }()
    let pointer: Pointer
    let agent: AgentLoop
    @Published private(set) var log: [LogLine] = []
    @Published var refreshingStatus = false
    @Published var statusRefreshError: String?
    private var lastStatusRefresh = 0.0
    @Published var modelError: String?
    @Published var modelTestStarted: Date?
    @Published var modelTestSeconds: Double?
    @Published var modelFirstTokenSeconds: Double?
    @Published var modelResponseSeconds: Double?
    @Published var modelOK: Bool? {  // last LLM ping result
        didSet { if modelOK == true { FirstRun.reached(.modelReady) } }
    }
    @Published var hotspotSSID: String?
    @Published var otherWiFi: String?  // the phone is on this network, not the board's
    /// The character's mood during and right after a run; nil = resting (idle or sleeping, see `mood`).
    @Published var runMood: Mood?
    // Settings is drawn over the tabs: whatever moves to a tab (a run from Siri or a Shortcut, the Live Activity, a
    // shared intent) puts it away, as switching away from the old Settings tab did
    @Published var tab = AppTab.agent { didSet { showSettings = false; showSidebar = false } }
    @Published var activityPart = ActivityPart.files  // the Activity tab's segment
    @Published var showSidebar = false {  // the left drawer (the three lines at the top left): chats, runs, model, Settings
        didSet { if showSidebar { showSettings = false } }  // a shared run file opens it on Runs: not under Settings
    }
    @Published var sidebarPart = SidebarPart.chats
    @Published var showSettings = false  // Settings, over the tabs (from the sidebar)
    /// Run was tapped and something is asked first: notifications (the first run), or them being off on an iPhone
    /// without a Dynamic Island, where they are all the user sees of a run.
    @Published var launchAsk: LaunchAsk?
    var pendingLaunch: (task: String, intent: SavedTask?, plan: String?, words: String?)?
    var islandless = false  // this run's iPhone shows no Dynamic Island: progress goes out as a notification
    private(set) lazy var chat = IntentChat(app: self)
    @Published var compose: String?  // words handed to the chat's field (an intent's Edit and Run Once)
    /// Setup page to show (onboarding, or a Home status chip deep link); nil = hidden.
    @Published var setupPage: SetupPage?
    /// Store builds: a run was started before the user agreed to the AI service; Agree starts it.
    @Published var aiConsentRun: String?
    /// The review editor on screen (after a run, a recording, or editing an intent).
    @Published var review: ReviewDraft?
    /// The root view's covers and sheets on screen (RootModals.swift), and when the last one came up.
    var modalsOnScreen = Set<RootModal>()
    var modalAppearedAt = Date.distantPast
    /// The review cover is on screen. `review` set while the app was in the background (a run ending in another app)
    /// can stay set with no cover up, and then no run opened (2026-11-20).
    var reviewShown: Bool { modalsOnScreen.contains(.review) }
    /// Paused for the user: why (nil = not paused), and whether they are doing it by hand right now.
    @Published var help: String?
    @Published var recovering: Recovery.Stage?  // the run is paused for a lost link (board, hotspot, mirroring)
    var recoverySince = Date()
    var mirrorHint = MirrorHint()
    var videoHealth = VideoHealth()  // this run's frozen video and mirroring asks, for run_ended
    @Published var mirrorHintShown = false  // Home: restart mirroring after a long Bluetooth-mode session
    @Published var takingOver = false
    @Published var paused = false  // Pause on the Dynamic Island: the run holds before its next look
    @Published var startingAgent = false
    /// A computer CLI holds a session on the board (BoardYield), from its log lines and the status's owner.
    @Published private(set) var cliSession = false
    /// The address the board last said holds its Wi-Fi video (VideoOwner); cleared when the board link drops.
    private(set) var videoOwner: String?
    /// The idle app keeps off the board while the CLI has it: no pointer wiggle, no `stream on`, no pointer look.
    var yieldsToCLI: Bool { BoardYield.shouldYield(cliSession: cliSession, appRunning: agent.running || startingAgent) }
    /// `pace` was not asked at link-up because the CLI had the board: asked when it lets go or a run starts.
    private var paceOwed = false
    @Published var notice: String?  // a one-off message, e.g. how many intents a file added
    @Published var askDiagnostics = false  // "Send diagnostics?" from a trouble notification
    /// A short line over Home when Start can't go ahead (the free line is busy, …); the Start button shakes.
    @Published var toast: Toast?
    /// `fix`: the setup page that fixes it; the toast then says so, stays longer and opens that page on a tap.
    struct Toast: Equatable { let id = UUID(); let text: String; var fix: SetupPage? = nil }
    @Published var departing = false  // the character's take-off before a run
    /// The last openByScheme went through iOS's "Open in …?" prompt (only an app's first scheme open).
    var schemePrompted = false
    @Published var quickAsk = false  // QuickAskSheet: the island's New Task, the Control Center control
    @Published var inputProbe = false  // InputProbeView: Settings › Developer, "app probe", -probe, iphoneagent://probe
    var startupTask: Task<Void, Never>?
    var returningInput = false
    @Published var stopping = false  // Stop was tapped; input is being handed back
    var stopBy: String?  // where this run's stop came from (RunEnd.by), reset at each start
    var handoffStop = AsyncStream<Void>.makeStream()
    var lastPartialReleaseNoticeLink: Int?
    var runModelRevision = 0
    var startupBoardIssue = false
    var startupDeadline = 0.0
    var backgroundEnteredAt = 0.0
    /// Whether the app is in the background (tests stand in for UIKit's application state).
    var isBackground: () -> Bool = { UIApplication.shared.applicationState == .background }
    var linkRecoveryDisplay: Recovery?
    var lastRunDoing: AgentLoop.Doing?
    /// A banner on Home: the app could not leave by itself (swipe up), or the run waits while the app is in front.
    /// Published only when it changes: wait loops set the same line many times a second, also in the background,
    /// and every change notice re-renders the whole app on the main thread.
    var homeHint: String? {
        get { shownHomeHint }
        set {
            probeCounts.hintWrites += 1
            guard newValue != shownHomeHint else { return }
            probeCounts.hintChanges += 1
            shownHomeHint = newValue
        }
    }
    @Published private var shownHomeHint: String?
    /// Counts behind the once-a-minute background summary (BackgroundProbe.swift).
    var probeCounts = BackgroundCounters()
    private var backgroundSummary = MinuteSummary()
    private var noticeSink: AnyCancellable?
    var resumeAsked = 0.0  // when Continue was tapped in the app
    let live = LiveActivityController()
    let notifier = Notifier()
    let speaker = RunVoice()
    private(set) lazy var recorder = DemoRecorder(app: self)
    private(set) lazy var firmware = FirmwareUpdater(app: self)
    var mockJob: Task<Void, Never>?
    @Published var mockMirroring = false
    var moodReset: Task<Void, Never>?
    var helpWait: CheckedContinuation<AgentLoop.HelpChoice, Never>?
    var helpSince: Date?  // when the run began to wait for the user (HelpPanel: the mirroring hint after a minute)
    /// Set by a shortcut's Unattended parameter for the run that is about to start.
    var launchUnattended = false
    /// Set when protected data becomes unavailable. A passcode is never typed; the run waits.
    var phoneLocked = false
    var currentIntent: SavedTask?
    var lastTask = ""
    var runStarted = Date()
    var runUsage = ModelUsage()
    private var settingsSink: AnyCancellable?
    private var geometrySink: AnyCancellable?
    var videoSink: AnyCancellable?
    var videoDir: URL?
    private(set) lazy var calibrator = AutoCalibrator(app: self)
    private(set) lazy var healthCheck = HealthCheck(app: self)  // Check Up
    let probe = TouchProbe()
    private var lastStatus = ""
    private var lastBoardBoot = 0.0
    private var lastTick = now()
    private var lastStreamLog = 0.0
    private var lastBeat = 0.0  // RunBeat, every 10 s while a run goes
    private var timers: [Task<Void, Never>] = []
    var backgroundTask: UIBackgroundTaskIdentifier = .invalid
    /// The idle pre-warm (stream on + one snap for an IDR); a starting run waits for it before its first frame.
    var prewarmJob: Task<Void, Never>?
    static let prewarmKey = "prewarmStream"
    static var prewarmOn: Bool { UserDefaults.standard.object(forKey: prewarmKey) as? Bool ?? true }
    var lastWidgetReload = 0.0

    /// Old traces off the disk, away from the main thread; the run list is read again after.
    private func pruneTraces() {
        guard !MockMode.on, !TraceStore.keepsAll else { return }  // Debug builds keep every trace
        let keep = Set(intents.items.flatMap { [$0.refRun, $0.learnedFrom, $0.runs.last?.run].compactMap { $0 } })
        let root = traces.root
        Task.detached(priority: .utility) { [weak self] in
            let removed = TraceStore.prune(root, keep: keep)
            guard !removed.isEmpty else { return }
            await MainActor.run {
                DebugLog.write("traces: removed \(removed.count) old runs")
                self?.runs.reload()
            }
        }
    }

    init() {
        let feed = VideoFeed()
        self.feed = feed
        let backend = CaptureBackend.current
        captureBackend = backend
        let screen = TaskScreen(source: feed, frames: feed.$frame)
        self.screen = screen
        if #available(iOS 27.0, *) {
            let board = self.board
            let capture = ScreenCaptureFeed(controlLink: { board.connected })
            ownCaptureSource = capture
            if !MockMode.on && backend == .onDevice { screen.select(capture, frames: capture.$frame) }
        } else {
            ownCaptureSource = nil
        }
        DebugLog.write("capture: \(backend.rawValue) (\(CaptureBackend.support))")
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: support, withIntermediateDirectories: true)
        pointer = Pointer(device: board.commands, calibrationFile: support.appendingPathComponent("calibration.json"),
                          screen: screen)
        agent = AgentLoop(phone: pointer, screen: screen, actor: nil, planner: nil, trace: traces)
        PhoneMouse.start()
        MainLag.shared.start()
        OSUpdate.note()
        agent.metrics = metrics
        agent.island = { DeviceScreen.island }
        agent.heard = { [weak self] in self?.audio.heard() ?? "" }
        feed.device = board.commands
        feed.metrics = metrics

        let say: (String) -> Void = { [weak self] in self?.say($0) }
        board.log = say
        board.commands.log = say
        pointer.log = say
        // iPad over Bluetooth: how far home pushes up, as calibration has tuned it for this model and orientation
        pointer.homeUp = { [weak self] in
            guard let self, DeviceKind.isPad, self.board.status?.isWirelessHID == true else { return nil }
            return HomeTuning.value(landscape: DeviceScreen.size.width > DeviceScreen.size.height)
        }
        pointer.screenAspect = { DeviceScreen.aspect }
        pointer.currentGeometry = { [weak self] in self?.feed.geometry }  // nil on iPhone
        if DeviceKind.isPad {  // turned: the orientation's own calibration, if it has one
            geometrySink = feed.$size.removeDuplicates().receive(on: RunLoop.main).sink { [weak self] _ in
                guard let self else { return }
                pointer.adopt(feed.geometry)
            }
        }
        pointer.locate = { [weak self] jpeg in await self?.locatePointer(jpeg) }
        pointer.ownAppInFront = { [weak self] in self.map { !$0.appIsBackgrounded } ?? false }
        pointer.openByScheme = { [weak self] in await self?.openByScheme($0) ?? false }
        // Lines come from any thread (a firmware check, MetricKit's crash report): hop to the main actor when
        // needed instead of asserting, which crashed build 24 and then every launch that got the report.
        DebugLog.relay = { [weak self] line in
            guard !MockMode.on else { return }
            if Thread.isMainThread {
                MainActor.assumeIsolated { self?.board.commands.relayLog(line) }
            } else {
                Task { @MainActor in self?.board.commands.relayLog(line) }
            }
        }
        board.commands.onAppCommand = { [weak self] line in
            #if DEBUG
            self?.handleAppCommand(line)  // the Mac harness (harness/), developer builds only
            #else
            DebugLog.write("app command ignored in this build: \(line.prefix(20))")
            #endif
        }
        let previous = RunMarker.takePrevious().map {
            String(format: "; the previous process ended mid-run (last stage: %@, set %.0f s before this launch)", $0.stage, $0.ago)
        } ?? ""
        DebugLog.write("app launched \(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") ?? "")"
                       + " (\(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") ?? ""))" + previous)
        noticeSink = objectWillChange.sink { [weak self] _ in self?.probeCounts.modelNotices += 1 }
        #if DEBUG
        startHarnessLink()
        #endif
        startRemoteLog()  // off (no network) until an endpoint and token are set: RemoteLog.swift
        settingsSink = settings.$configurationRevision.dropFirst().sink { [weak self] _ in
            self?.modelOK = nil
            self?.modelError = nil
            self?.modelTestSeconds = nil
            self?.modelFirstTokenSeconds = nil
            self?.modelResponseSeconds = nil
        }
        board.onVideo = { [weak self] chunk in  // a StopWatch's voice shares the characteristic, with its own flag
            if VoiceChunk.isVoice(chunk) { self?.voice.receive(chunk) } else { self?.feed.receive(chunk) }
        }
        wifiVideo.onChunk = { [weak self] in self?.feed.receive($0, via: "wifi") }
        wifiVideo.onAudio = { [weak self] in self?.audio.receive($0) }
        wifiVideo.wantsAudio = { ListenSetting.on }
        audio.onFinal = { [weak self] text in self?.shareHeard(text) }
        audio.linked = { [weak self] in self.map { $0.wifiVideo.active && $0.feed.mirroring } ?? false }
        setListening(ListenSetting.on)
        feed.continuous = { [weak self] in self?.wifiVideo.active ?? false }
        wifiVideo.resumeAt = { [weak self] in self?.feed.resumeMs }
        // a board on a home network that has the LAN lock: the token is proven, never sent, and the video encrypted
        // (lanMode: a status not in yet counts as the hotspot; "status.net != ap" read nil as a home network, so the
        // hotspot's first session went encrypted, 2026-11-17)
        wifiVideo.secure = { [weak self] in
            guard let self, LanAuth.supported(board.status) else { return false }
            return lanMode
        }
        feed.onGap = { [weak self] in self?.wifiVideo.resume() }
        wifiVideo.onActive = { [weak self] on in
            self?.feed.resetStream()  // the board resends from the IDR on the new path
            if on { LocalNetworkPermission.granted = true }
        }
        board.onStatus = { [weak self] s in
            self?.statusRefreshError = nil
            self?.noteCLISession(BoardYield.cliSession(owner: s.owner), from: "status owner \(s.owner ?? "-")")
            let started = s.ap == "streaming" && self?.feed.mirroring == false
            self?.feed.mirroring = s.ap == "streaming"
            self?.pointer.absolute = s.absolutePointer
            self?.pointer.swipeHome = s.isWirelessHID
            #if HANDSY_STORE
            if let self { HandsyProRuntime.shared.handleStatus(s, app: self) }
            #endif
            if let pointer = self?.pointer, pointer.boardInput != s.hidTransport {  // once per change: it is @Published
                pointer.linkSwitchable = s.hidm != nil
                pointer.boardInput = s.hidTransport
                DebugLog.write("pointer: input over \(s.hidTransport), calibrated over \(pointer.calibratedOver ?? "an unknown link")"
                               + (pointer.calibrated || pointer.absolute ? "" : ": calibrate again"))
            }
            let frozen = s.fz == 1
            if frozen != self?.feed.frozen {
                if frozen, self?.agent.running == true { self?.videoHealth.frozen += 1 }
                DebugLog.write(frozen ? "video: the board's GOP is full (overflows \(s.ovf ?? 0)); frozen until a keyframe"
                                      : "video: unfrozen (new keyframe)")
            }
            self?.feed.frozen = frozen
            self?.feed.boardStatus(lost: s.lost, up: s.up, overflows: s.ovf, frozen: frozen)
            self?.feed.askResumeIfFrozen { self?.wifiVideo.resume() }
            if s.ap == "streaming" { Analytics.captureOnce("mirroring_started"); FirstRun.reached(.screenShared) }
            if started { DebugLog.write("mirroring started"); self?.prewarmStream() }  // a pre-warm at link-up fails until mirroring runs
            if s.ap == "streaming", self?.networkSwitched == true { self?.networkSwitched = false }
            #if DEBUG
            if started { self?.displayTrialSession() }
            #endif
            if let up = s.up { self?.feed.boardClock(ms: up) }
            self?.metrics.status(s)
            self?.updateMirrorHint(s)
            self?.logStatus(s)
            self?.matchMirrorDisplay(s)
            if s.inputState == nil || s.needsWirelessPointer || s.needsUSBHost { self?.beginLinkRecoveryDisplay() }
            else { self?.refreshLinkRecoveryDisplay() }
        }
        board.onLinkUp = { [weak self] in
            guard let self else { return }
            Analytics.captureOnce("board_connected")
            FirstRun.reached(.boardConnected)
            // a status read while linking (onStatus has not run for it): the CLI may hold the board before onStatus says so
            noteCLISession(BoardYield.cliSession(owner: board.status?.owner), from: "status at link-up")
            mirrorDisplayAsked = false
            feed.resetStream()
            metrics.mtu = board.mtu
            updateWifiVideo()
            if yieldsToCLI { paceOwed = true } else { readBoardPace() }
            #if HANDSY_STORE
            HandsyProRuntime.shared.handleLinkUp(app: self)
            #endif
            if !onDeviceCapture && agent.running && !MockMode.on && FrameMode.current == .stream {  // the board forgot `stream on`: the paused run needs the screen back
                Task { [weak self] in
                    do { try await self?.feed.stream(true); DebugLog.write("recover: BLE back, stream on again") } catch {
                        DebugLog.write("recover: stream on after reconnect failed: \(error.localizedDescription)")
                    }
                }
            }
            prewarmStream()
        }
        board.onLinkDown = { [weak self] in
            self?.pointer.boardPace = nil; self?.pointer.flickInOne = nil; self?.pointer.boardInput = nil; self?.pointer.linkSwitchable = false
            self?.pointer.absolute = false  // the board may come back with other firmware
            self?.pointer.directTouch = false
            self?.pointer.swipeHome = false
            #if HANDSY_STORE
            if let self { HandsyProRuntime.shared.handleLinkDown(app: self) }
            #endif
            self?.wifiVideo.stop()  // the board stops streaming without BLE
            self?.videoOwner = nil
            self?.feed.linkLost()
            self?.startupBoardUnavailable(disconnected: true)
            self?.beginLinkRecoveryDisplay()
        }
        board.commands.onTimeout = { [weak self] command in await self?.commandTimedOut(command) }
        board.commands.onBoardLog = { [weak self] line in
            self?.noteCLISession(BoardYield.cliSession(log: line), from: line)
            if let owner = VideoOwner.owner(log: line) { self?.videoOwner = owner }
        }
        DebugLog.write("frame mode: \(FrameMode.current.rawValue)")
        AppNames.warm()  // the app-name tables, off the main thread before the first run
        board.commands.onTiming = { [weak self] name, ms in self?.metrics.hidMs[name] = ms }
        board.commands.ownScreen = onDeviceCapture
        agent.beforeFinish = { [weak self] in
            guard let self else { return }
            if !self.agent.handedBack { await self.returnInput(checkKeyboard: true) }  // else already given back
            await self.releaseScreen()
        }
        agent.onHandBack = { [weak self] in  // collected: the phone is the user's while the result is written
            guard let self else { return }
            await self.returnInput(checkKeyboard: true)
            await self.releaseScreen()
            Haptics.success()
        }
        agent.onFinish = { [weak self] in self?.agentFinished() }
        agent.onStep = { [weak self] in self?.stepped() }
        agent.onPointerWorks = { [weak self] in self?.calibrator.pointerWorks("a tap changed the screen") }
        agent.onPointerUnproven = { [weak self] in self?.calibrator.pointerNotSeen("a tap changed nothing, pointer not found") }
        agent.onDoing = { [weak self] d in self?.doing(d) }
        agent.onModelCall = { [weak self] call in self?.modelCalled(call) }
        agent.onHelp = { [weak self] reason in await self?.needsHelp(reason) ?? .stop }
        agent.onConfirm = { [weak self] reason in await self?.needsHelp(reason, confirm: true) ?? .stop }
        agent.onHelpTimeout = { [weak self] choice in self?.answerHelp(choice) }
        agent.deviceHealth = { [weak self] in self?.healthSnapshot() ?? .ok }
        // the board's video over BLE: no Wi-Fi session up while the board is there (the phone's own capture needs none)
        agent.videoOverBluetooth = { [weak self] in
            guard let self else { return false }
            return !onDeviceCapture && board.connected && !wifiVideo.active
        }
        agent.videoFrozen = { [weak self] in
            guard let self, !onDeviceCapture else { return false }
            return feed.frozen || feed.chainBroken || feed.undecodable
        }
        // only while this iPhone gets no Wi-Fi video: an active session means the picture is ours
        agent.videoOwnerElsewhere = { [weak self] in
            guard let self, !onDeviceCapture, !wifiVideo.active else { return nil }
            return VideoOwner.elsewhere(videoOwner, mine: Hotspot.interfaces().map(\.ipv4))
        }
        agent.onSlowVideo = { [weak self] in
            DebugLog.write("frame lag: video over Bluetooth; told the user to put the iPhone on the board's Wi-Fi")
            self?.toast = Toast(text: FrameLag.hint)
        }
        agent.userInFront = { [weak self] in self?.appIsBackgrounded == false }
        agent.onNotice = { [weak self] text, kind in
            guard let self else { return }
            self.notifier.post(kind, title: String(localized: "Unattended run"), body: text, run: self.runID)
        }
        agent.gate = { [weak self] in
            try self?.screen.checkAvailability()
            try await self?.holdWhileInFront()
            try await self?.holdWhilePaused()
            try self?.validateRunGeometry()
        }
        agent.memory = MemoryStore.shared
        AgentControl.handle = { [weak self] command in await self?.control(command) }
        live.standbyPicks = { [weak self] in self?.standbyPicks }
        wireStopWatch()
        AgentControl.verdict = { [weak self] run, correct in self?.runVerdict(run, correct: correct) }
        Trial.shared.attach(self)  // free line
        AgentRequests.handle = { [weak self] request in await self?.handle(request) ?? AgentRequests.unavailable }
        notifier.onAction = { [weak self] action, run, kind in self?.notificationAction(action, run: run, kind: kind) }
        wireRecovery()

        timers.append(Task { [weak self] in
            await self?.board.commands.keepAwake {
                guard let self else { return false }
                return self.screen.live && !self.returningInput && !self.yieldsToCLI  // the wiggle moves the CLI's pointer
            } nudgeWhenIdle: {
                guard let self else { return false }
                return self.agent.policy.keepAwake && self.agent.running && self.board.status?.usb != "asleep" && !self.phoneLocked
            }
        })
        timers.append(Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                self?.tick()
            }
        })
        let center = NotificationCenter.default
        center.addObserver(forName: UIApplication.willTerminateNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { if self?.agent.running == true { RunBeat.quitting() } }  // swiped away mid-run
        }
        center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                if self?.agent.running == true { RunBeat.beat(background: true) }
                self?.backgroundEnteredAt = now()
                self?.metrics.enteredBackground()
                DebugLog.write("app: background")
                self?.feed.enteredBackground()
            }
        }
        center.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                let left = Int(os_proc_available_memory() / 1_048_576)
                DebugLog.write("app: memory warning, \(left) MB left\(self?.agent.running == true ? " (a run goes)" : "")")
                if self?.agent.running == true { RunBeat.beat(background: UIApplication.shared.applicationState == .background) }
            }
        }
        center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.metrics.enteredForeground(); DebugLog.write("app: foreground"); self?.wifiVideo.kick(); self?.prewarmStream() }
        }
        center.addObserver(forName: UIApplication.protectedDataWillBecomeUnavailableNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.phoneLocked = true
                DebugLog.write("phone: locked (protected data unavailable)")
            }
        }
        center.addObserver(forName: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.phoneLocked = false; DebugLog.write("phone: unlocked") }
        }
        center.addObserver(forName: .NSProcessInfoPowerStateDidChange, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, self.agent.running, self.agent.policy.unattended, ProcessInfo.processInfo.isLowPowerModeEnabled else { return }
                self.notifier.post(.power, title: String(localized: "Low Power Mode is on"),
                                   body: String(localized: "Auto-Lock becomes 30 seconds while Low Power Mode is on, so the screen may lock."),
                                   run: self.runID)
            }
        }
        if MockMode.on { startMock() }
        runs.reload()
        pruneTraces()
        handleLaunchArguments()
        publishWidget()
    }

    /// A new per-boot video token: the board rebooted, its GOP and timestamps are new, so no resume.
    func updateWifiVideo() {
        guard !onDeviceCapture else { wifiVideo.stop(); return }
        // Read at connect while the board was still joining Wi-Fi after power-on, the address stays empty and the
        // video goes over BLE only (2026-11-06): read it again every 5 s until there is one.
        if [nil, "", "0.0.0.0"].contains(board.net?.ip), now() - lastNetRead > 5 {
            lastNetRead = now()
            Task { _ = try? await board.readNet(fresh: true) }
        }
        let token = board.net?.vtok
        if token != nil && token != lastVideoToken { feed.forgetResume() }
        lastVideoToken = token ?? lastVideoToken
        wifiVideo.update(ip: board.net?.ip, token: token)
    }

    /// Every second: metrics; a suspension note; the stream's numbers every 10 s while a run goes.
    private func tick() {
        refreshLinkRecoveryDisplay()
        summarizeBackground()
        let before = metrics.suspensions, gap = now() - lastTick
        metrics.tick()
        lastTick = now()
        publishWidget()
        #if DEBUG || HARNESS
        readHarnessInbox()
        #endif
        if board.connected && !MockMode.on { updateWifiVideo() }
        shareHearing()
        // Wi-Fi video not up on the idle home screen: maybe the Local Network permission was never given
        if !onDeviceCapture && !MockMode.on && !wifiVideo.active && !agent.running && UIApplication.shared.applicationState == .active {
            LocalNetworkPermission.askIfNeeded()
        }
        if metrics.suspensions > before { DebugLog.write(String(format: "app: resumed after %.0f s suspended", gap)) }
        if let line = feed.diag.tick(at: now(), active: agent.running, hid: board.status?.hidTransport ?? "-",
                                     via: wifiVideo.active ? "wifi" : "ble", frozen: feed.frozen) {
            DebugLog.write(line)
        }
        if agent.running, now() - lastBeat >= RunBeat.every {  // how this process ended, if it ends mid-run (RunBeat)
            lastBeat = now()
            RunBeat.beat(background: UIApplication.shared.applicationState == .background)
            if let beat = RunBeat.last().beat {  // the memory a run leaves, readable from the device's debug log
                DebugLog.write("beat: \(beat.background ? "background" : "front"), \(beat.freeMB) MB left (least \(beat.lowMB ?? beat.freeMB))")
            }
        }
        if agent.running, now() - lastStreamLog >= 10 {
            lastStreamLog = now()
            let s = board.status
            let w = wifiVideo
            DebugLog.write(String(format: "stream: via %@, decoded %.1f fps, video in %.0f kbps (wifi %.0f, board BLE %.0f / UDP %.0f kbps out, AirPlay %.0f kbps %.1f fps), frame age %.1f s, drops %d, wifi nack %d lost %d, board udp drop %d",
                                  w.active ? "wifi" : "BLE", metrics.fps, metrics.bleKbps, w.kbps, s?.ble?.kbps ?? 0,
                                  s?.udp?.kbps ?? 0, s?.kbps ?? 0, s?.fps ?? 0, feed.updated > 0 ? now() - feed.updated : -1,
                                  metrics.drops, w.nacks, w.lost, s?.udp?.drop ?? 0))
        }
    }

    /// Once a minute while a run (or its start) is in the background: what kept the main thread busy.
    private func summarizeBackground() {
        let active = (startingAgent || agent.running) && appIsBackgrounded
        var totals = probeCounts  // two cheap syscalls a second
        totals.videoUnits = feed.unitsReceived
        totals.framesDecoded = feed.framesShown
        totals.faceTicks = FaceTicks.count
        totals.cpu = ProcessCPU.seconds()
        totals.mainCPU = ProcessCPU.mainThreadSeconds()
        guard let line = backgroundSummary.tick(totals, at: now(), active: active) else { return }
        DebugLog.write(line)
        metrics.backgroundSummary = line
    }

    /// A command timed out: video may be starving the board's control traffic. Stop the stream and run
    /// snap-per-step for the rest of this run (the next run streams again).
    private func commandTimedOut(_ command: String) async {
        startupBoardUnavailable(disconnected: !board.connected)
        guard !onDeviceCapture else { return }
        DebugLog.write("cmd timeout on '\(command.prefix(30))': stream off, snap-per-step for this run")
        FrameMode.fallback = .snap
        if feed.streamOn { _ = try? await feed.stream(false) }
    }

    /// Stream while the app is open and idle, and snap once for an IDR, so Start finds the decoder in step.
    /// Starting mid-GOP meant a snap of the whole GOP at Start (up to ~570 KB at ~140 kbps over BLE, 20-60 s
    /// before the first frame; 2026-10-17 runs); now that wait overlaps typing the task. Off in Advanced.
    func prewarmStream() {
        guard !onDeviceCapture, Self.prewarmOn, !MockMode.on, FrameMode.current == .stream, board.connected, !agent.running,
              !yieldsToCLI, prewarmJob == nil, UIApplication.shared.applicationState != .background else { return }
        prewarmJob = Task { [weak self] in
            defer { self?.prewarmJob = nil }
            guard let self else { return }
            do {
                if !feed.streamOn { try await feed.stream(true) }
                let source = try await feed.currentFrame(maxAge: 2, wait: 3)
                DebugLog.write("stream pre-warm: in step (\(source))")
            } catch { DebugLog.write("stream pre-warm failed: \(error.localizedDescription)") }
        }
    }

    func setFrameMode(_ mode: FrameMode) {
        FrameMode.current = mode
        guard !onDeviceCapture else { return }
        say("frame mode: \(mode.rawValue)")
        if mode == .stream && agent.running { Task { try? await feed.stream(true) } }
        if mode == .stream { prewarmStream() }
        if mode == .snap && feed.streamOn { Task { try? await feed.stream(false) } }
    }

    /// How the board paces moves; a calibration made under another pace is redone before the next run.
    private func readBoardPace() {
        guard !MockMode.on else { return }
        Task { [weak self] in await self?.loadBoardPace() }
    }

    func loadBoardPace() async {
        paceOwed = false
        let pace: Int
        do { pace = Int(try await board.commands.send("pace", timeout: 3).trimmingCharacters(in: .whitespaces)) ?? 1 }
        catch is BoardTimeout { return } catch { pace = 1 }  // "err unknown command": firmware before pacing
        pointer.boardPace = pace
        DebugLog.write("pointer: board pace \(pace), calibrated under \(pointer.pace)\(pointer.calibrated ? "" : ": calibrate again")")
    }

    /// A run starting while the CLI had the board: the pace the link-up left unasked, before the calibration check.
    func loadOwedPace() async {
        if paceOwed && !MockMode.on && board.connected { await loadBoardPace() }
    }

    /// 2026-12-09: the idle app interfered with a computer CLI on the same board: the wiggle every ~26 s moved its
    /// pointer, and a BLE reconnect's `stream on`, `release` and `home` made the board drop its session. While the
    /// board says a CLI session is up, the idle app yields (yieldsToCLI); once it is down, the idle work catches up.
    private func noteCLISession(_ up: Bool?, from why: String) {
        guard let up, up != cliSession else { return }
        cliSession = up
        DebugLog.write(up ? "board: a computer CLI holds the board (\(why)); the idle app keeps off it"
                          : "board: the computer CLI let go (\(why)); the app uses the board again")
        // The CLI moves the same pointer: where the app last put it is a guess now. A run started right after a CLI
        // session moved from there, and both AssistiveTouch taps that should have gone Home missed (reproduced on
        // our test iPhone X: "the board took every gesture, the app stayed in front"). The next move homes first.
        pointer.forgetPosition()
        guard !up, board.connected else { return }
        if paceOwed { readBoardPace() }
        prewarmStream()
    }

    /// The run paused for the board (line) or goes on (nil).
    /// Board status changes go to the debug log (not every identical notify).
    private func logStatus(_ s: BoardStatus) {
        let line = "board status: ap \(s.ap ?? "-")\(s.ap == "other" ? " (\(s.src ?? "?"))" : "") input \(s.inputState ?? "-") sta \(s.sta.map(String.init) ?? "-")"
            + " screen \(s.w.map(String.init) ?? "-")x\(s.h.map(String.init) ?? "-") rst \(s.rst ?? "-")"
        guard line != lastStatus else { return }
        let wasOnBoardWiFi = lastStatus.contains(" sta ") && !lastStatus.contains(" sta 0") && !lastStatus.contains(" sta -")
        lastStatus = line
        DebugLog.write(line)
        if let up = s.up, up < 30_000 {  // a link drop that is really the board rebooting (crash, brownout, ...)
            DebugLog.write("board: booted \(up / 1000) s ago (reset: \(s.rst ?? "?"), heap \((s.heap ?? 0) / 1024) KB)")
            reportBoardReboot(s, up: up)
            // On another Wi-Fi with the board (station mode, harness/board.py net sta) there is no hotspot to rejoin.
            // The status says so before `net` is read again (it is nil until then: the board on this iPhone's own
            // hotspot was taken for a hotspot board, and the phone told to join itself, 2026-11-25).
            let onOtherWiFi = board.net?.mode == "sta" || s.net == "sta" || s.net == "none"
            if (wasOnBoardWiFi || hotspotSSID != nil) && !onOtherWiFi { rejoinAfterReboot() }
        }
    }

    /// Every board reboot goes to usage stats, with the
    /// board's crash dump when it has one (`crash`: task, PC, backtrace, and whether the dump is this build's). The
    /// board erases the dump once read at boot, so each one is reported for the boot it belongs to.
    private func reportBoardReboot(_ s: BoardStatus, up: Int) {
        let bootedAt = now() - Double(up) / 1000
        // the same boot, seen again (its estimate moves by a second or so). 60 s took a crash 42 s after a power-on for
        // that boot, and its dump was never read (2026-11-17)
        guard abs(bootedAt - lastBoardBoot) > 10 else { return }
        lastBoardBoot = bootedAt
        Task { [weak self] in
            guard let self else { return }
            let crash = await BoardLogDump.crash(self.board.commands)
            DebugLog.write("board: crash record: \(crash ?? "-")")
            Analytics.capture("board_reboot", ["reset": s.rst ?? "?", "fw": Firmware.version(of: s).plain, "up_s": up / 1000,
                                               "heap_kb": (s.heap ?? 0) / 1024, "dump": crash ?? ""])
        }
    }

    /// The board advertises the AirPlay display for one device (it is stored on the board). iPad: when it reports
    /// another size than the iPad wants, set the iPad's. iPhone: left alone, except a board an iPad set to its
    /// display (not taller than wide, which an iPhone never wants) goes back to the default. iOS reads the
    /// display when Screen Mirroring starts, so a session already running keeps its size until mirroring restarts.
    func matchMirrorDisplay(_ s: BoardStatus) {
        guard !MockMode.on, !mirrorDisplayAsked, let w = s.w, let h = s.h else { return }
        let want = DeviceCaps.mirrorDisplay
        #if DEBUG
        let testing = DeviceCaps.mirrorDisplayOverride != nil
        #else
        let testing = false
        #endif
        guard (w, h) != want, DeviceKind.isPad || testing || DeviceCaps.iPadsDisplay(w: w, h: h) else { return }
        mirrorDisplayAsked = true
        Task {
            do {
                try await board.commands.send("res \(want.w) \(want.h)")
                DebugLog.write("AirPlay display \(w)x\(h) -> \(want.w)x\(want.h) for this device"
                               + (s.ap == "streaming" ? "; applies when Screen Mirroring next starts" : ""))
            } catch {
                DebugLog.write("AirPlay display: res \(want.w) \(want.h) failed: \(error.localizedDescription)")
            }
        }
    }

    /// The character's mood right now.
    var mood: Mood { runMood ?? (board.connected ? .idle : .sleeping) }

    /// The model endpoint is filled in (demo data simulates one).
    var modelReady: Bool {
        MockMode.on || (settings.isConfigured && settings.currentModel != nil
            && (settings.provider == .others || settings.provider == .handsyTrial || !settings.apiKey.isEmpty
                || settings.provider == .chatGPT && ChatGPTAuth.shared.signedIn))
    }

    func say(_ text: String) {
        log = Array((log + [LogLine(text: text)]).suffix(200))
        DebugLog.write(text)
    }

    // MARK: - setup and diagnostics

    /// The one-tap join of the board's Wi-Fi (state machine in HotspotJoin.swift).
    @Published var join = JoinState.idle
    var joinTask: Task<Void, Never>?

    /// Asked the board for this device's AirPlay display on this link already (reset on link-up), so a refused `res`
    /// isn't resent with every status.
    var mirrorDisplayAsked = false
    /// Debug display test (iphoneagent://display): sizes still to advertise, one per mirroring session.
    var displayTrials: [(w: Int, h: Int)] = []

    /// Set when one-tap join failed: the user joins in Settings with the shown password.
    @Published var manualHotspot: NetConfig?

    /// Switching the board between its hotspot and the home Wi-Fi (state machine in LanJoin.swift).
    @Published var lanJoin = LanJoinState.idle
    var lanJoinTask: Task<Void, Never>?
    /// The network the board is configured for in LAN mode (net read returns the station's credentials there).
    @Published var lanSSID: String?
    /// The phone can reach the board over the LAN (same network name, or the video channel is up).
    @Published var phoneOnBoardLAN = false
    /// The board moved to another network (home Wi-Fi <-> its hotspot) and no mirroring session runs on the new one
    /// yet: iOS does not follow it, Screen Mirroring has to be started again (MirroringRestartHint).
    @Published var networkSwitched = false

    func bench(kb: Int = 256) async {
        do {
            let reply = try await board.commands.send("bench \(kb)")
            let ms = Double(reply.split(separator: " ").first ?? "") ?? 0
            metrics.benchKbps = ms > 0 ? Double(kb) * 8 * 1024 / ms : nil
            say(String(format: "BLE bench: %d KB in %.0f ms", kb, ms))
        } catch {
            say("bench: \(error.localizedDescription)")
        }
    }

    func snapTest() async {
        do { say(String(format: "snap -> decoded in %.0f ms", try await feed.snap())) } catch {
            say("snap: \(error.localizedDescription)")
        }
    }

    /// Shared by pull-to-refresh and character interactions; rapid pokes coalesce.
    func refreshHomeStatus() async {
        guard !refreshingStatus, now() - lastStatusRefresh > 2 else { return }
        refreshingStatus = true
        statusRefreshError = nil
        defer { refreshingStatus = false; lastStatusRefresh = now(); publishWidget() }
        do {
            try await board.refreshStatus()
            runs.reload()
            say("Home status refreshed")
        } catch is CancellationError {
            return
        } catch {
            statusRefreshError = error.localizedDescription
            toast = Toast(text: error.localizedDescription)  // said, not swallowed (the old Home showed it under the chips)
            say("Home status refresh: \(error.localizedDescription)")
        }
    }

    func pingLLM() async {
        guard modelTestStarted == nil else { return }
        if settings.provider == .handsyTrial { _ = await Trial.shared.refresh(); return }  // free line: status, never a run
        if MockMode.on {
            try? await Task.sleep(nanoseconds: 900_000_000)
            modelOK = true
            return say("LLM ok (demo data)")
        }
        guard AIConsent.granted(settings.baseURL) else {
            modelOK = false
            modelError = String(localized: "Tap \"Allow sending to \(AIConsent.host(settings.baseURL))…\" above first.")
            return
        }
        let started = now()
        let revision = settings.configurationRevision
        modelError = nil
        modelOK = nil
        modelTestSeconds = nil
        modelFirstTokenSeconds = nil
        modelResponseSeconds = nil
        modelTestStarted = Date()
        defer {
            modelTestStarted = nil
            if revision == settings.configurationRevision { modelTestSeconds = now() - started }
            Analytics.flush()
        }
        do {
            let client = try await settings.client("actor")
            let image = UIGraphicsImageRenderer(size: CGSize(width: 64, height: 64)).image { context in
                UIColor.red.setFill()
                context.fill(CGRect(x: 0, y: 0, width: 64, height: 64))
            }.jpegData(compressionQuality: 0.8)
            let r = try await client.chat(system: "Name the dominant color in the image. Reply with one English word.",
                                          text: "What color is this image?", image: image, maxTokens: 600, temperature: 0)
            guard revision == settings.configurationRevision else { return }
            modelFirstTokenSeconds = r.firstToken
            modelResponseSeconds = r.responseSeconds
            try ModelConnectionCheck.validate(r)
            metrics.llmPingMs = (now() - started) * 1000
            metrics.llm(first: r.firstToken, total: r.total)
            modelOK = true
            Analytics.capture("model_test", settings.analyticsModel(ModelCall(role: "test", model: client.model, reply: r,
                                                                              error: nil, imageKB: 0)))
            say(String(format: "LLM ok in %.0f ms: %@", metrics.llmPingMs ?? 0, String(r.text.prefix(40))))
        } catch {
            guard revision == settings.configurationRevision else { return }
            modelOK = false
            Analytics.capture("model_test", settings.analyticsModel(ModelCall(role: "test", model: settings.currentModel ?? "",
                                                                              reply: nil, error: error, imageKB: 0)))
            modelError = ModelRequestFailure.message(error)
            say("LLM: \(error.localizedDescription)")
        }
    }

    /// Ping the LLM every 2 s for `seconds` (switch to another app meanwhile) and report what survived.
    /// The free line is shared: there it asks the line's status every 10 s instead, never a model call or a lease.
    func backgroundTest(seconds: Double = 600) async {
        let id = UIApplication.shared.beginBackgroundTask(withName: "bgtest")
        defer { UIApplication.shared.endBackgroundTask(id) }
        let freeLine = settings.provider == .handsyTrial
        let client = freeLine ? nil : try? await settings.client("actor")
        guard freeLine || client != nil else { return say("background test: no model") }
        let started = now()
        var ok = 0, failed = 0, decodedBefore = metrics.decodeErrors
        say("background test: \(Int(seconds)) s, switch to another app now")
        try? await feed.stream(true)
        while now() - started < seconds && !Task.isCancelled {
            var reached = false
            if let client {
                reached = (try? await client.chat(system: "Reply with OK.", text: "ping", image: nil, maxTokens: 600, temperature: 0)) != nil
            } else { reached = await Trial.shared.reachable() }
            if reached { ok += 1 } else { failed += 1 }
            try? await Task.sleep(nanoseconds: freeLine ? 10_000_000_000 : 2_000_000_000)
        }
        try? await feed.stream(false)
        decodedBefore = metrics.decodeErrors - decodedBefore
        say("background test: \(freeLine ? "free line status" : "LLM") \(ok) ok / \(failed) failed, decode errors \(decodedBefore), "
            + "suspensions \(metrics.suspensions), background alive \(Int(metrics.backgroundAlive)) s")
    }
}

extension AppModel {
    /// Settings › Listen to phone audio. Asks for speech recognition the first time it is switched on.
    func setListening(_ on: Bool) {
        audio.enabled = on && !MockMode.on
        audio.screenLines = { [weak self] in
            guard let jpeg = self?.screen.frame, let image = Vision.image(jpeg) else { return [] }
            return await UITreeOCR.lines(image, languages: nil).map(\.text)
        }
        if audio.enabled { audio.prepare() }
        shareHearing()
    }

    /// Tells the board whether the app shares what it hears with the CLI (docs/cli-protocol.md, "Phone audio").
    func shareHearing() {
        guard board.connected else { hearSent = nil; return }
        let on = audio.enabled && ListenSetting.share
        guard on != hearSent else { return }
        hearSent = on
        Task { [weak self] in
            if (try? await self?.board.commands.send(on ? "hear on" : "hear off")) == nil { self?.hearSent = nil }
        }
    }

    /// One final transcript for the CLI. Not while the app runs a task: the CLI can't use the board then anyway.
    private func shareHeard(_ text: String) {
        guard hearSent == true, !agent.running, board.connected else { return }
        var line = ""
        for c in text.replacingOccurrences(of: "\n", with: " ") where line.utf8.count + String(c).utf8.count <= 400 { line.append(c) }
        Task { [weak self] in _ = try? await self?.board.commands.send("heard " + line) }
    }
}
