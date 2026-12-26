import SwiftUI

/// First-run setup: welcome + four screens (connect, see, act, brain). One thing per screen, the character
/// as the guide, animated demos for system settings, auto-advance when a step is detected, the main button
/// pinned at the bottom and "Later" on every step. Home's status chips open a single page directly.
struct OnboardingView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink
    @ObservedObject var feed: VideoFeed
    @ObservedObject var settings: Settings
    @ObservedObject var calibrator: AutoCalibrator
    @ObservedObject var pointer: Pointer
    let start: SetupPage
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var page = SetupPage.welcome
    @State private var forward = true
    @State private var accepted = false
    @State private var onWiFi = false  // the user says they joined by hand
    @State private var testing = false
    @State private var testedTrialRevision: Int?
    @State private var lanChoice = false  // See page: the board joins the home Wi-Fi instead of opening its hotspot
    @State private var lanSSID = ""
    @State private var lanPass = ""
    @State private var lanRemember = true
    @State private var toBluetooth = false  // Connect page: the board was switched to Bluetooth (BluetoothSteps)
    @State private var askBoard = false  // first launch: "Do you have an ESP32 board?" on the Welcome page
    @State private var boardAnswer: BoardQuestion.Answer?

    init(app: AppModel, board: BoardLink, feed: VideoFeed, settings: Settings, calibrator: AutoCalibrator,
         pointer: Pointer, start: SetupPage) {
        self.app = app; self.board = board; self.feed = feed; self.settings = settings
        self.calibrator = calibrator; self.pointer = pointer; self.start = start
        _page = State(initialValue: start)
        _accepted = State(initialValue: settings.acceptedDisclaimer)
        _onWiFi = State(initialValue: app.hotspotSSID != nil)
        _lanChoice = State(initialValue: app.lanMode || !DeviceCaps.hasCellular)
        _askBoard = State(initialValue: start == .welcome && BoardQuestion.shouldAsk(onboarded: settings.onboarded))
    }

    var body: some View {
        Group {
            if page == .welcome {
                WelcomePage(
                    accepted: accepted,
                    boardQuestion: askBoard ? BoardQuestionPanel(answer: boardAnswer, answered: answerBoard) : nil,
                    primaryTitle: primaryTitle, primaryEnabled: primaryEnabled, primary: primary
                )
            } else {
                setup
            }
        }
        .background(Palette.grouped.ignoresSafeArea())
        .animation(reduceMotion ? nil : .spring(response: 0.45, dampingFraction: 0.9), value: page)
        .onValueChange(of: page, initial: true) { _, now in Analytics.capture("setup_page", ["page": "\(now)"]) }
        .onAppear { FirstRun.reached(.setupOpened) }
        .onValueChange(of: pageDone) { _, done in
            guard done, page != .welcome, page != .brain else { return }
            let from = page
            Task {
                try? await Task.sleep(nanoseconds: 900_000_000)
                // choosing Screen Recording on See completes it too: stay, so its sentence can be read
                if page == from && ((from != .act && from != .connect) || pageDone) && !(from == .see && app.onDeviceCapture) { advance() }
            }
        }
    }

    private var setup: some View {
        VStack(spacing: 0) {
            topBar
            ScrollView {
                pageContent
                    .padding(.horizontal, Space.xl)
                    .padWidth(680)
                    .padding(.bottom, Space.xl)
                    .id(page)
                    .transition(.asymmetric(insertion: .move(edge: forward ? .trailing : .leading).combined(with: .opacity),
                                            removal: .move(edge: forward ? .leading : .trailing).combined(with: .opacity)))
            }
            .scrollDismissesKeyboard(.interactively)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) { bottomBar }  // always pinned, whatever the page's height
    }

    // MARK: - chrome

    private var steps: [SetupPage] {
        SetupPage.allCases.filter { $0 != .welcome }  // See also holds the Screen Recording choice (SeePage)
    }

    private var single: Bool { settings.onboarded }  // opened from a Home chip: just this page

    private var topBar: some View {
        HStack {
            if !single {
                HStack(spacing: 6) {
                    ForEach(steps) { p in
                        Capsule().fill(p.rawValue <= page.rawValue ? Palette.ink : Color(uiColor: .tertiarySystemFill))
                            .frame(width: p == page ? 22 : 8, height: 8)
                    }
                }
                .accessibilityElement()
                .accessibilityLabel(Text("Step \((steps.firstIndex(of: page) ?? 0) + 1) of \(steps.count)"))
            }
            Spacer()
            Button(single ? "Done" : "Later") { later() }.fontWeight(single ? .semibold : .regular)
        }
        .frame(minHeight: 44)
        .padding(.horizontal, Space.xl)
    }

    private var bottomBar: some View {
        BottomBar {
            Button { primary() } label: {
                HStack(spacing: Space.s) {
                    if waiting { ProgressView().tint(primaryEnabled ? Palette.background : .secondary) }
                    Text(primaryTitle)
                }
            }
            .buttonStyle(BigButton(tint: Palette.ink, ink: Palette.background))
            .disabled(!primaryEnabled)
        }
    }

    private func advance() {
        forward = true
        if single || page == .brain { return finish() }
        if let next = steps.first(where: { $0.rawValue > page.rawValue }) {
            // The launch status check may still be pending. Only default a blank setup.
            if next == .brain, !MockMode.on, FirstConsent.freeLineDefault(settings),
               settings.provider == .others, settings.baseURL.isEmpty, settings.currentModel == nil,
               settings.apiKey.isEmpty {
                settings.selectProvider(.handsyTrial)
            }
            page = next
        }
        Haptics.tick()
    }

    private func later() {
        if single || page == .brain { return finish() }
        advance()
    }

    private func finish() {
        Analytics.capture("setup_finished", ["last_page": "\(page)"])
        settings.acceptedDisclaimer = true
        settings.onboarded = true
        if MockMode.on { app.mockReady() }  // demo data: everything ready, even what was skipped
        app.setupPage = nil
    }

    // MARK: - per page state

    /// Yes goes on as before (once the risks were accepted); Not yet opened the where-to-buy page and stays here.
    private func answerBoard(_ answer: BoardQuestion.Answer) {
        BoardQuestion.record(answer)
        boardAnswer = answer
        Haptics.tick()
        if answer == .yes && accepted { advance() }
    }

    private var streaming: Bool { board.connected && board.status?.ap == "streaming" }

    /// The page's goal is reached (drives auto-advance).
    var pageDone: Bool {
        switch page {
        case .welcome: return false
        case .connect:  // a Lightning iPhone stays to read the Bluetooth advice or steps; Continue moves on
            return board.connected && !toBluetooth
                && DeviceCaps.bluetoothAdvice(lightning: DeviceCaps.hasLightning, status: board.status) == .none
        case .see: return streaming || app.onDeviceCapture
        case .act: return calibrator.pointerReady && !calibrator.busy && !board.needsWirelessPointer
        case .brain: return app.modelOK == true
        }
    }

    /// Waiting on something the app detects by itself.
    private var waiting: Bool {
        switch page {
        case .connect: return !board.connected && (board.scanning || board.connecting || board.linking)
        case .see: return !streaming && !app.onDeviceCapture && (onHotspot || app.join.busy || app.lanJoin.busy)
        case .act: return calibrator.busy
        case .brain: return testing
        default: return false
        }
    }

    /// The mouse and mirroring are up: calibration can run.
    private var actReady: Bool { MockMode.on || (calibrator.boardReady && (app.onDeviceCapture || calibrator.mirroring)) }

    /// On the network of the chosen mode (a board still in the other mode switches first).
    private var onHotspot: Bool { lanChoice == app.lanMode && app.onBoardHotspot(manual: onWiFi) }

    // A background availability refresh is not the user's connection test.
    private var needsTrialTest: Bool {
        !single && settings.provider == .handsyTrial && testedTrialRevision != settings.configurationRevision
    }

    private var primaryTitle: LocalizedStringKey {
        switch page {
        case .welcome: return accepted ? "Get Started" : "Accept and Get Started"
        case .connect: return board.connected ? "Continue" : waiting ? "Looking for the board…" : "Scan Again"
        case .see:
            if streaming || app.onDeviceCapture { return "Continue" }
            if onHotspot { return "Waiting for mirroring…" }
            if lanChoice || app.lanJoin.busy { return app.lanJoin.buttonTitle }  // or switching back to the hotspot
            switch app.join {
            case .joining: return "Joining…"
            case .verifying: return "Checking…"
            case .failed: return "Try Again"
            default: return "Join the Board's Wi-Fi"
            }
        case .act:
            if board.needsWirelessPointer {
                return board.connected ? "Pair the Bluetooth pointer" : "Waiting for the mouse…"
            }
            if calibrator.pointerReady { return "Continue" }
            if app.pointer.absolute { return "Do You See the Pointer?" }  // answered on the page: nothing to calibrate
            if calibrator.busy { return "Calibrating…" }
            if actReady { return "Calibrate" }
            return MockMode.on || calibrator.boardReady ? "Waiting for mirroring…" : "Waiting for the mouse…"
        case .brain:
            if !needsTrialTest && app.modelOK == true { return "Start Using \(AppName.current)" }
            return testing ? "Testing…" : "Test Connection"
        }
    }

    var primaryEnabled: Bool {
        switch page {
        case .welcome: return !askBoard || boardAnswer != nil
        case .connect: return board.connected || (board.state == .poweredOn && !waiting)
        case .see: return streaming || app.onDeviceCapture || (!onHotspot && (lanChoice ? !app.lanJoin.busy && !lanSSID.isEmpty : !app.join.busy && !app.lanJoin.busy))
        case .act: return calibrator.pointerReady ? pageDone : !app.pointer.absolute && !calibrator.busy && actReady
        case .brain: return !testing && (app.modelOK == true || app.modelReady)
        }
    }

    private func primary() {
        switch page {
        case .connect where !board.connected:
            board.retryDiscovery()
        case .see where !streaming && !app.onDeviceCapture:
            if lanChoice {
                app.startLanJoin(ssid: lanSSID, pass: lanPass, remember: lanRemember)
            } else if app.lanMode {
                app.switchToHotspot()  // the board is on the home Wi-Fi: open its hotspot again, then join it
            } else {
                app.startJoin()
            }
        case .act where !calibrator.pointerReady && !app.pointer.absolute:
            calibrator.calibrate(why: String(localized: "first setup"))
        case .brain where needsTrialTest || app.modelOK != true:
            let revision = settings.configurationRevision
            testing = true
            Task {
                await app.pingLLM()
                if settings.provider == .handsyTrial { testedTrialRevision = revision }
                testing = false
                if app.modelOK == true { Haptics.success() }
            }
        case .welcome:
            settings.acceptedDisclaimer = true  // the button says Accept when the first-launch sheet was skipped
            advance()
            accepted = true
        default:
            advance()
        }
    }

    // MARK: - pages

    @ViewBuilder private var pageContent: some View {
        switch page {
        case .welcome: EmptyView() // The interactive tour owns its own chrome.
        case .connect: ConnectPage(board: board, toBluetooth: $toBluetooth)
        case .see: SeePage(app: app, board: board, onWiFi: $onWiFi, lanChoice: $lanChoice,
                           lanSSID: $lanSSID, lanPass: $lanPass, lanRemember: $lanRemember)
        case .act: ActPage(app: app, board: board, calibrator: calibrator, pointer: pointer)
        case .brain: BrainPage(app: app, settings: settings, needsTrialTest: needsTrialTest)
        }
    }
}

/// Title block shared by the pages: the character, a large title and one sentence.
struct PageHeader: View {
    let mood: Mood
    var look: CGPoint = .zero
    let title: LocalizedStringKey
    let message: LocalizedStringKey

    var body: some View {
        VStack(spacing: Space.m) {
            PokeableFace(mood: mood, look: look).frame(width: 96, height: 108)
            Text(title).font(.title.bold()).multilineTextAlignment(.center)
            Text(message).font(.body).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, Space.l)
    }
}

/// A grouped, rounded container like an inset list section.
struct Panel<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 0) { content }
            .padding(Space.l)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Palette.surface))
    }
}

/// A row in a checklist: done, in progress (a spinner while the app waits for it) or to do, with an
/// optional line below.
struct CheckRow: View {
    let title: LocalizedStringKey
    let done: Bool
    var active = false
    var waiting = false
    var detail: LocalizedStringKey?

    var body: some View {
        HStack(alignment: .top, spacing: Space.m) {
            ZStack {  // every state in the same box, as tall as the title's line, so it centres on the title
                if waiting && !done {
                    ProgressView().controlSize(.regular)
                } else {
                    Image(systemName: done ? "checkmark.circle.fill" : active ? "circle.dotted" : "circle")
                        .font(.title3)
                        .foregroundStyle(done ? Palette.ok : active ? Color.accentColor : Color(uiColor: .tertiaryLabel))
                        .pulsing(active && !done)
                }
            }
            .frame(width: 24, height: 22)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.body.weight(active || waiting ? .semibold : .regular))
                if let detail { Text(detail).font(.footnote).foregroundStyle(.secondary) }
            }
            Spacer()
        }
        .padding(.vertical, Space.xs)
        .animation(.spring(response: 0.4, dampingFraction: 0.8), value: done)
        .animation(.spring(response: 0.4, dampingFraction: 0.8), value: waiting)
    }
}
