import SwiftUI
import UIKit

/// Settings: Model, Board (with Calibration), Language, Diagnostics, About. Logs and raw metrics live one level down.
struct SettingsView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var settings: Settings
    @ObservedObject var board: BoardLink
    @AppStorage(AskMode.key) private var askMode = AskMode.current
    @AppStorage(AgentLoop.askComposedKey) private var askComposed = false
    @AppStorage(Pointer.gentleHomeKey) private var gentleHome = true
    @AppStorage("blurScreens") private var blurScreens = false
    @AppStorage(RunVoice.key) private var spokenUpdates = false
    var close: (() -> Void)?  // over the tabs (the gear): Done

    var body: some View {
        let captureAvailable = CaptureBackend.onDeviceAvailable
        NavigationStack {
            List {
                HeaderSection {
                    NavigationLink { ModelSettingsView(app: app, settings: settings) } label: {
                        row("Model", "brain", .pink, value: app.modelReady ? modelName : nil)
                    }
                    NavigationLink { BoardSettingsView(app: app, board: board) } label: {
                        row("Board", "cable.connector", .blue,
                            value: board.connected ? "\(board.name) · \(Firmware.version(of: board.status))" : String(localized: "Not connected"))
                    }
                    NavigationLink { HealthCheckView(check: app.healthCheck) } label: {
                        SettingsLabel(title: "Check Up", symbol: "stethoscope", color: .teal)
                    }
                    Button { UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!) } label: {
                        HStack {
                            SettingsLabel(title: "Language", symbol: "globe", color: .indigo)
                            Spacer()
                            Image(systemName: "arrow.up.forward.app").foregroundStyle(.tertiary)
                        }
                    }
                    .tint(.primary)
                    if KeyboardSetupRow.offered { KeyboardSetupRow() }
                } footer: {
                    Text("\(AppName.current) follows your iPhone's language. To change it just for this app, open Settings › \(AppName.current) › Language.")
                }
                if captureAvailable {  // iOS 27+ only (CaptureBackend.Support): before that, AirPlay is the one way
                    HeaderSection {
                        // The title above two segments: as a menu beside the title, "Screen Recording" wrapped on
                        // narrow iPhones
                        VStack(alignment: .leading, spacing: Space.s) {
                            HStack {  // the tag sits over the right segment, Screen Recording
                                SettingsLabel(title: "Screen Source", symbol: "rectangle.inset.filled", color: .blue)
                                Spacer(minLength: Space.s)
                                RecommendedTag()
                            }
                            Picker("Screen Source", selection: Binding(get: { app.captureBackend }, set: { app.setCaptureBackend($0) })) {
                                Text("AirPlay").tag(CaptureBackend.airPlay)
                                Text("Screen Recording").tag(CaptureBackend.onDevice)
                            }
                            .pickerStyle(.segmented)
                            .labelsHidden()
                            .accessibilityIdentifier("capture-backend")
                        }
                        .padding(.vertical, 4)
                        .disabled(app.agent.running || app.startingAgent || app.recorder.busy || app.calibrator.busy)
                    } footer: {
                        Text(app.onDeviceCapture
                             ? "This iPhone records its own screen while a task, a demonstration or a calibration runs: iOS asks each time and shows that it is recording. The board only moves the pointer; no Wi-Fi or Screen Mirroring is needed."
                             : "The board receives the screen through Screen Mirroring over its Wi-Fi.")
                    }
                    if app.onDeviceCapture {
                        HeaderSection {
                            Toggle(isOn: $spokenUpdates) {
                                SettingsLabel(title: "Spoken Updates", symbol: "speaker.wave.2.fill", color: .indigo)
                            }
                        } footer: {
                            Text("While a task works in other apps, the iPhone says aloud when it needs you and how it ended.")
                        }
                    }
                }
                HeaderSection {
                    NavigationLink { NotificationSettingsView(settings: settings) } label: {
                        row("Notifications", "bell.badge.fill", .red, value: settings.runEndNotifications
                            ? (settings.runEndSound ? String(localized: "With Sound") : String(localized: "Silent")) : String(localized: "Off"))
                    }
                    NavigationLink { MemoryView(store: MemoryStore.shared) } label: {
                        row("Memory", "brain.head.profile", .teal, value: "\(MemoryStore.shared.entries.count)")
                    }
                    Button { CallGuide.shared.pending = CallGuide.Pending(task: nil, intent: nil) } label: {
                        HStack {
                            SettingsLabel(title: "Phone Calls", symbol: "phone.fill", color: .green)
                            BetaBadge()
                            Spacer()
                            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                        }
                    }
                    .tint(.primary)
                    // a Picker row wraps its long choice under the label (2026-11-28): the row shows a short one
                    Menu {
                        Picker(selection: $askMode) {
                            ForEach(AskMode.allCases) { Text($0.title).tag($0) }
                        } label: { EmptyView() }
                    } label: {
                        HStack {
                            SettingsLabel(title: "Ask me first", symbol: "checkmark.shield.fill", color: .orange)
                            Spacer()
                            Text(askMode.short).foregroundStyle(.secondary).lineLimit(1)
                            Image(systemName: "chevron.up.chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                        }
                    }
                    .tint(.primary)
                    // off by default (Henry 2026-12-07): a message whose words are not in the task waits for a yes
                    Toggle(isOn: $askComposed) {
                        SettingsLabel(title: "Ask before sending words the agent wrote", symbol: "text.bubble.fill", color: .orange)
                    }
                } header: {
                    Text("Tasks")
                } footer: {
                    Text("Ask me first: the agent always stops and asks you in a notification before a step that can't be undone, such as deleting for good, approving a request, a phone call or accepting terms. It also asks before paying, and with the widest choice before sending a message. Every run keeps a low-frame-rate video of the mirrored screen for the review.")
                }
                HeaderSection {
                    Toggle(isOn: $settings.restoreKeyboardAfterRun) {
                        SettingsLabel(title: "Restore on-screen keyboard after runs", symbol: "keyboard", color: .blue)
                    }
                    Toggle(isOn: $gentleHome) {
                        SettingsLabel(title: "Gentle Home swipe", symbol: "arrow.up.to.line", color: .gray)
                    }
                    Toggle(isOn: $settings.learnFromRuns) {
                        SettingsLabel(title: "Intents learn from runs", symbol: "wand.and.stars", color: .indigo)
                    }
                    Toggle(isOn: $settings.standbyIsland) {
                        SettingsLabel(title: "Standby in Dynamic Island", symbol: "capsule", color: .blue)
                    }
                    .onValueChange(of: settings.standbyIsland) { app.refreshStandby() }
                    Toggle(isOn: $blurScreens) {
                        SettingsLabel(title: "Blur screens in reviews", symbol: "eye.slash", color: .gray)
                    }
                } footer: {
                    Text("The model checks a screenshot when a run ends. If it restores the keyboard, it checks a second screenshot. Gentle Home swipe: the swipe up to the Home Screen at a run's start goes at half the board's top speed. Intents learn from runs: when an intent's saved steps miss and the AI finishes the task, that run's steps replace them; Wrong on the finished run undoes it. Blur screens in reviews: a review's screenshots stay blurred until you tap one, so chats and messages do not show in a screen recording.")
                    + Text(verbatim: " ") + Text("Standby in Dynamic Island: between runs the island shows your three most used intents and New Task; an intent tapped there runs on the app you are in.")
                }
                HeaderSection {
                    Toggle(isOn: $settings.unattendedMode) {
                        SettingsLabel(title: "Unattended", symbol: "moon.zzz.fill", color: .indigo)
                    }
                    Toggle(isOn: $settings.speculativeLook) {
                        SettingsLabel(title: "Look ahead", symbol: "hare", color: .orange)
                    }
                    Button { Task { await app.learnMirrorSpots() } } label: {
                        HStack {
                            SettingsLabel(title: "Learn Screen Mirroring taps", symbol: "rectangle.on.rectangle", color: .blue)
                            Spacer()
                            Text(MirrorSpots.load()?.validNow == true ? "Learned" : "Not learned")
                                .foregroundStyle(.secondary)
                        }
                    }
                    .tint(.primary)
                } header: {
                    Text("Unattended")
                } footer: {
                    Text("Unattended: a run keeps going when you don't answer. Help and confirm prompts wait two minutes, then skip or stop. A risky step is never approved on its own, and a passcode is never typed. A dropped link is recovered for up to two hours instead of ending the run. Shortcuts can turn this on for one run with the Unattended parameter.")
                    + Text(verbatim: " ")
                    + Text("Learn Screen Mirroring taps while mirroring is on and Control Center can be opened. The app remembers the Screen Mirroring button and the board's row for this screen size and iOS version, and uses them only while Unattended is on. It never taps Stop Mirroring while learning.")
                    + Text(verbatim: " ")
                    + Text("Before a long run: plug in the iPhone, turn off Low Power Mode, set Auto-Lock to Never, and turn on a Focus so notifications don't cover the screen. Auto-Lock can't be read by the app. Look ahead starts the next model request once the screen is nearly still. It is on by default; a request is thrown away if the screen then changes, and the gesture is checked against a fresh frame before it is sent.")
                }
                ListenSection(app: app, audio: app.audio)
                Section {
                    NavigationLink { DiagnosticsView(app: app, metrics: app.metrics, board: board, feed: app.feed) } label: {
                        SettingsLabel(title: "Diagnostics", symbol: "waveform.path.ecg", color: .green)
                    }
                    NavigationLink { DeveloperView(app: app, audio: app.audio) } label: {
                        SettingsLabel(title: "Developer", symbol: "hammer.fill", color: .purple)
                    }
                    Button { settings.onboarded = false; app.setupPage = .welcome } label: {
                        SettingsLabel(title: "Run setup again", symbol: "arrow.counterclockwise", color: .gray)
                    }
                    .tint(.primary)
                }
                Section {
                    NavigationLink { PrivacySettingsView(app: app, runs: app.runs) } label: {
                        SettingsLabel(title: "Privacy", symbol: "hand.raised.fill", color: .blue)
                    }
                    NavigationLink { AboutView(app: app) } label: {
                        SettingsLabel(title: "About", symbol: "info", color: .gray)
                    }
                }
            }
            .navigationTitle("Settings")
            .toolbar {
                if let close {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done", action: close).accessibilityIdentifier("settings-done")
                    }
                }
            }
        }
    }

    /// What the user picked, never the free line's internal model id (manina-agent).
    private var modelName: String {
        if MockMode.on { return "Demo" }
        if settings.provider == .handsyTrial {
            return Trial.shared.keyed ? String(localized: "Manina AI Plan") : ModelProvider.handsyTrial.title
        }
        return settings.currentModel ?? String(localized: "Auto")
    }

    private func row(_ title: LocalizedStringKey, _ symbol: String, _ color: Color, value: String?) -> some View {
        HStack {
            SettingsLabel(title: title, symbol: symbol, color: color)
            Spacer()
            Text(verbatim: value ?? String(localized: "Not set up")).foregroundStyle(.secondary).lineLimit(1)
        }
    }
}

/// Settings › Developer: demo data, the remote debug log, and checks that need no other app (the phone audio round trip).
struct DeveloperView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var audio: AudioFeed
    @AppStorage(MockMode.key) private var demoData = false
    @AppStorage(FilesLayout.developerKey) private var developerFiles = false
    @AppStorage(Dictation.keepKey) private var keepVoice = false
    @AppStorage(TreeSource.key) private var treeSource = TreeSource.fallback.rawValue
    @State private var language = "ja-JP"
    @State private var testing = false
    @State private var callNumber = ""
    @State private var callLine = "Hello, this is a call test. Can you hear me?"
    @AppStorage("callTestCaptions") private var captionsAt = ""  // Control Center spots, 0-1000; empty = by name
    @AppStorage("callTestSpeech") private var speechAt = ""

    var body: some View {
        List {
            HeaderSection {
                Toggle(isOn: $demoData) { SettingsLabel(title: "Demo data", symbol: "theatermasks", color: .purple) }
            } footer: {
                Text("Demo data fakes a board, a finished run and the whole setup, to try the app without hardware. Takes effect after you quit and reopen the app.")
            }
            HeaderSection {
                Toggle(isOn: $developerFiles) {
                    SettingsLabel(title: "Show developer files", symbol: "hammer", color: .gray)
                }
            } footer: {
                Text("Activity › Files also lists the app's own data (runs, chats, intent screens) and test tools. Deleting those can break runs and intents.")
            }
            HeaderSection {
                Toggle(isOn: $keepVoice) { SettingsLabel(title: "Keep my voice clips", symbol: "waveform", color: .pink) }
            } footer: {
                Text("What you say to me is also saved as a sound file in Activity › Files › voice, for making videos. Nothing is sent anywhere.")
            }
            #if DEBUG
            HeaderSection {
                Picker(selection: $treeSource) {
                    Text(verbatim: "Server (Spark)").tag(TreeSource.server.rawValue)
                    Text(verbatim: "On-device").tag(TreeSource.device.rawValue)
                } label: { Text(verbatim: "Tree source") }
            } footer: {
                Text(verbatim: "Free line: where the screen tree for the actor is built. Takes effect on the next run.")
            }
            HeaderSection {
                TextField(text: $callNumber) { Text(verbatim: "Number to call") }.keyboardType(.phonePad)
                TextField(text: $callLine) { Text(verbatim: "Line to say") }
                TextField(text: $captionsAt) { Text(verbatim: "Live Captions at (x y, empty = by name)") }
                TextField(text: $speechAt) { Text(verbatim: "Live Speech at (x y, empty = by name)") }
                Button {
                    let test = Calls.test(number: callNumber, line: callLine, captions: spot(captionsAt), speech: spot(speechAt))
                    Task { await app.run(test.prompt, intent: test) }
                } label: {
                    Text(verbatim: "Run call test")
                }
                .disabled(callNumber.filter(\.isNumber).count < 3 || callLine.isEmpty)
            } header: {
                Text(verbatim: "Call test")
            } footer: {
                Text(verbatim: "Debug builds only. Before: Live Speech and Live Captions on (Settings › Accessibility), Live Speech in Control Center, Listen to phone audio on. Steps: dial, you answer on the other phone, open Live Speech, say the line, you reply, read the reply, hang up. Each step is in the run's trace.")
            }
            #endif
            HeaderSection {
                Button { Task { await app.run(TypingTest.task.prompt, intent: TypingTest.task) } } label: {
                    Label { Text(verbatim: "Typing test") } icon: { SettingsIcon(symbol: "character.cursor.ibeam", color: .teal) }
                }
                .tint(.primary)
            } footer: {
                Text(verbatim: "Opens Notes, starts a new note, types \(TypingTest.sentence) through the board and checks it on screen.")
            }
            HeaderSection {
                Button { app.inputProbe = true } label: {
                    Label { Text(verbatim: "Input probe") } icon: { SettingsIcon(symbol: "hand.tap", color: .orange) }
                }
                .tint(.primary)
            } footer: {
                Text(verbatim: "What any app can read about a tap (touch type, radius, force, hover) and about the phone (screen capture, AssistiveTouch, mouse). See docs/input-probe.md.")
            }
            RemoteLogSection()
            HeaderSection {
                Picker("Phrase", selection: $language) {
                    ForEach(AudioTest.phrases.keys.sorted(), id: \.self) { Text(verbatim: SpeechLanguages.name($0)).tag($0) }
                }
                if testing, let phrase = AudioTest.phrases[language] { Text(verbatim: phrase).font(.title3) }
                Button(testing ? "Listening…" : "Play and transcribe") {
                    testing = true
                    Task {
                        try? await Task.sleep(nanoseconds: 1_000_000_000)  // the phrase is mirrored
                        await audio.followScreen()
                        try? await Task.sleep(nanoseconds: 2_000_000_000)
                        await AudioTest.run(language)
                        testing = false
                    }
                }
                .disabled(testing)
                ForEach(Array(audio.segments.suffix(3).enumerated()), id: \.offset) { _, s in
                    Text(verbatim: s.text.isEmpty ? "…" : s.text).foregroundStyle(.secondary)
                }
            } header: {
                Text("Audio test")
            } footer: {
                Text("Says the phrase twice through Screen Mirroring; the board sends the sound back and this iPhone transcribes it. Needs Listen to phone audio on.")
            }
        }
        .navigationTitle("Developer")
    }

    /// "809 606" → a 0-1000 spot; anything else → nil (found by name).
    private func spot(_ text: String) -> (x: Int, y: Int)? {
        let n = text.split(whereSeparator: { $0 == " " || $0 == "," }).compactMap { Int($0) }
        return n.count == 2 ? (n[0], n[1]) : nil
    }
}

extension BoardSettingsView {
    /// A board that carries both inputs (--dual-hid): USB or Bluetooth mouse and keyboard. Switching restarts it.
    @ViewBuilder func inputSection(_ mode: String) -> some View {
        HeaderSection {
            Picker("Input", selection: Binding(get: { inputSwitch ?? mode }, set: { if $0 != mode { inputAsk = $0 } })) {
                Text("USB").tag("usb")
                Text("Bluetooth").tag("ble")
            }
            .disabled(switching || !board.connected || app.firmware.taskRunning)
            if board.status?.pointerPickable == true, let ptr = board.status?.ptr {
                // One setting for both inputs (docs/hid-mode-switch.md)
                Picker("Pointer", selection: Binding(get: { pointerSwitch ?? ptr }, set: { if $0 != ptr { pointerAsk = $0 } })) {
                    Text("Absolute").tag("abs")  // the board's default
                    Text("Relative").tag("rel")
                }
                .disabled(switching || !board.connected || app.firmware.taskRunning || app.calibrator.busy)
            } else if board.status?.pointerSwitchable == true {  // Bluetooth mode: always the relative pointer
                Text("Absolute pointer works over USB only").font(.footnote).foregroundStyle(.secondary)
            }
            if switching {
                HStack { Text("Restarting the board…"); Spacer(); ProgressView() }
            } else if app.firmware.taskRunning {
                // Switching restarts the board: the run would lose its mouse and screen half-way.
                Text("Wait until the task or recording ends.").font(.footnote).foregroundStyle(.secondary)
            }
            if let inputError { Text(inputError).font(.footnote).foregroundStyle(.red) }
        } header: {
            Text("Input")
        } footer: {
            VStack(alignment: .leading, spacing: Space.s) {
                Text(mode == "ble"
                     ? "The board is a Bluetooth mouse and keyboard: pair it once in Settings › Accessibility › Touch › AssistiveTouch › Devices › Bluetooth Devices. Its USB-C port only powers it."
                     : "The board is this \(DeviceKind.name)'s USB mouse and keyboard: plug it into its USB-C port.")
                if board.status?.pointerPickable == true {
                    Text("Absolute: taps land where they are aimed, with no calibration. Relative: the pointer is calibrated and aimed. Both need AssistiveTouch on.")
                }
            }
        }
        .confirmationDialog(inputAsk == "ble" ? "Use Bluetooth for the mouse?" : "Use USB for the mouse?",
                            isPresented: Binding(get: { inputAsk != nil }, set: { if !$0 { inputAsk = nil } }),
                            titleVisibility: .visible) {
            Button("Switch") { if let target = inputAsk { switchInput(to: target) } }
            Button("Cancel", role: .cancel) { inputAsk = nil }
        } message: {
            Text("The board restarts and reconnects in a few seconds. Start Screen Mirroring again afterwards.")
        }
        .confirmationDialog(pointerAsk == "abs" ? "Use the absolute pointer?" : "Use the relative pointer?",
                            isPresented: Binding(get: { pointerAsk != nil }, set: { if !$0 { pointerAsk = nil } }),
                            titleVisibility: .visible) {
            Button("Switch") { if let target = pointerAsk { switchPointer(to: target) } }
            Button("Cancel", role: .cancel) { pointerAsk = nil }
        } message: {
            // Bluetooth: iOS keeps the mouse it read when it paired; the board tells it of the new one, which may
            // not be enough (docs/hid-mode-switch.md)
            Text(mode == "ble"
                 ? "The board restarts and reconnects in a few seconds. Start Screen Mirroring again afterwards. If the pointer does not follow, forget the board in Settings › Bluetooth and pair it again."
                 : "The board restarts and reconnects in a few seconds. Start Screen Mirroring again afterwards.")
        }
        .onValueChange(of: board.status?.hidm) { _, now in
            if let target = inputSwitch, now == target { inputSwitch = nil }
        }
        .onValueChange(of: board.status?.ptr) { _, now in
            if let target = pointerSwitch, now == target { pointerSwitch = nil }
        }
    }

    /// The input or the pointer is being switched: the board restarts, both pickers wait.
    private var switching: Bool { inputSwitch != nil || pointerSwitch != nil }

    /// `ptrmode abs|rel`: only one of the two mice can be in the board's USB descriptor, so it restarts into it.
    private func switchPointer(to target: String) {
        pointerAsk = nil
        guard !app.firmware.taskRunning else { return }  // started while the dialog was open
        inputError = nil
        pointerSwitch = target
        Task {
            do {
                DebugLog.write("board pointer: switching to \(target)")
                _ = try await board.commands.send("ptrmode \(target)")
                try? await Task.sleep(nanoseconds: 45_000_000_000)  // restarts in ~5 s; give up waiting after 45
                if pointerSwitch == target { pointerSwitch = nil }
            } catch {
                pointerSwitch = nil
                inputError = String(localized: "The board did not switch: \(error.localizedDescription)")
            }
        }
    }

    private func switchInput(to target: String) {
        inputAsk = nil
        guard !app.firmware.taskRunning else { return }  // started while the dialog was open
        inputError = nil
        inputSwitch = target
        bluetoothSteps = target == "ble"
        Task {
            do {
                try await BluetoothSteps.switchInput(to: target, on: board)
                try? await Task.sleep(nanoseconds: 45_000_000_000)  // restarts in ~5 s; give up waiting after 45
                if inputSwitch == target { inputSwitch = nil }
            } catch {
                inputSwitch = nil
                bluetoothSteps = false
                inputError = String(localized: "The board did not switch: \(error.localizedDescription)")
            }
        }
    }
}

/// What to do after the board switches to Bluetooth, shown once right after the switch (Settings or setup). Each
/// step ticks itself from the status: the board back with `hidm` ble, mirroring on, and `hid` ok once iOS pairs the
/// Bluetooth mouse (the app's own connection stays paired through the restart).
struct BluetoothSteps: View {
    @ObservedObject var board: BoardLink

    static func switchInput(to target: String, on board: BoardLink) async throws {
        DebugLog.write("board input: switching to \(target)")
        _ = try await board.commands.send("hidmode \(target)")
    }

    var body: some View {
        let s = board.connected ? board.status : nil
        let back = s?.hidm == "ble"
        let mirroring = back && s?.ap == "streaming"  // after the restart, not the old session
        let mouse = back && s?.hid == "ok"
        let name = board.name.isEmpty ? BoardName.current : board.name
        VStack(alignment: .leading, spacing: 0) {
            CheckRow(title: "The board restarts as a Bluetooth mouse", done: back, active: !back, waiting: !back,
                     detail: "Power it from any USB charger: it no longer needs this \(DeviceKind.name)'s port.")
            Divider().padding(.vertical, Space.s)
            CheckRow(title: "Start Screen Mirroring again", done: mirroring, active: back && !mirroring,
                     detail: mirroring ? nil : "Swipe down from the top-right corner and tap Screen Mirroring › \(BoardName.current).")
            Divider().padding(.vertical, Space.s)
            CheckRow(title: "Pair the Bluetooth mouse", done: mouse, active: back && !mouse, waiting: back && !mouse,
                     detail: mouse ? nil : "In Settings › Accessibility › Touch, turn on AssistiveTouch, then under Devices › Bluetooth Devices tap \(name). Once per \(DeviceKind.name); the app itself stays paired.")
        }
    }
}

/// Settings › Model: base URL and key (placeholders only), Test Connection, and an Advanced disclosure with
/// the model override (empty = first model from GET {base}/models), per-role models and request tweaks.
struct BoardSettingsView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink
    @State private var lanSheet = false
    @State private var inputAsk: String?       // usb | ble, waiting for the confirmation
    @State private var inputSwitch: String?    // usb | ble, sent; the board restarts into it
    @State private var inputError: String?
    @State private var pointerAsk: String?     // rel | abs, waiting for the confirmation
    @State private var pointerSwitch: String?  // rel | abs, sent; the board restarts into it
    @State private var bluetoothSteps = false  // switched to Bluetooth here: the steps after it, ticked as they happen
    @State private var stuck = false  // not connected for a while: BoardRepairHint

    var body: some View {
        List {
            Section {
                HStack(spacing: Space.l) {
                    AgentFace(mood: board.connected ? .idle : .sleeping).frame(width: 52, height: 58)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: board.name.isEmpty ? BoardName.current : board.name).font(.headline)
                        Text(board.connected ? "Connected" : board.pairedID != nil ? "Connecting…" : "Not paired")
                            .font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                .padding(.vertical, Space.xs)
                if board.connected, let s = board.status {
                    ValueRow(title: "Mouse", value: s.inputState ?? "–")
                    ValueRow(title: "Mirroring", value: s.ap ?? "–")
                }
            }
            if board.connected {
                HeaderSection {
                    CalibrationRow(calibrator: app.calibrator, board: board, pointer: app.pointer)  // relative mouse only
                    NavigationLink { PointerSeeCheckPage(app: app, board: board) } label: {
                        Label("Can You See the Pointer?", systemImage: "cursorarrow.motionlines")
                    }
                } footer: {
                    Text("The board circles its pointer so you can check that it reaches this iPhone.")
                }
            }
            if let mode = board.status?.hidm, board.connected || inputSwitch != nil { inputSection(mode) }
            if bluetoothSteps { Section { BluetoothSteps(board: board) } }
            if board.pairedID == nil || !board.connected {
                HeaderSection {
                    ForEach(BoardPick.ordered(board.found.filter { $0.id != board.pairedID })) { f in
                        Button { Haptics.tick(); board.pair(f.id) } label: {
                            Labeled { Text(verbatim: "\(f.rssi) dBm") } label: { Text(verbatim: f.name) }
                        }
                        .tint(.primary)
                    }
                    Button { board.scan() } label: {
                        HStack {
                            Text(board.scanning ? "Scanning…" : "Scan for Boards")
                            if board.scanning { Spacer(); ProgressView() }
                        }
                    }
                    .disabled(board.scanning)
                    BoardRepairHint(board: board, stuck: stuck)
                } header: {
                    Text("Nearby")
                }
            }
            HeaderSection {
                if app.networkSwitched && board.status?.ap != "streaming" { MirroringRestartHint(app: app) }
                if app.lanMode {
                    ValueRow(title: "Mode", value: String(localized: "Home Wi-Fi (LAN)"))
                    if let ssid = app.lanSSID ?? board.net?.ssid { ValueRow(title: "Network", value: ssid) }
                    Button { lanSheet = true } label: { Text("Change Wi-Fi Network…") }
                        .disabled(!board.connected || app.lanJoin.busy)
                    Button { app.switchToHotspot() } label: {
                        HStack {
                            Text("Switch Back to the Board's Hotspot")
                            Spacer()
                            if app.lanJoin.busy { ProgressView() }
                        }
                    }
                    .disabled(!board.connected || app.lanJoin.busy)
                } else {
                    Button { app.startJoin() } label: {
                        HStack {
                            Text("Join the Board's Wi-Fi")
                            Spacer()
                            if app.join.busy { ProgressView() }
                        }
                    }
                    .disabled(app.join.busy)
                    if let ssid = app.hotspotSSID { ValueRow(title: "Network", value: ssid) }
                    if let net = app.manualHotspot, let pass = net.pass {
                        if let ssid = net.ssid { ValueRow(title: "Network", value: ssid) }
                        ValueRow(title: "Password", value: pass)
                        Button { UIPasteboard.general.string = pass; Haptics.success() } label: { Text("Copy Wi-Fi Password") }
                        Button { UIPasteboard.general.string = pass; Hotspot.openWiFiSettings() } label: { Text("Open Settings") }
                    }
                    Button { lanSheet = true } label: { Text("Use a Home Wi-Fi Network Instead…") }
                        .disabled(!board.connected || app.lanJoin.busy)
                }
            } header: {
                Text("Wi-Fi")
            } footer: {
                if app.lanMode {
                    Text("The board and this device share your Wi-Fi network. If the board stops showing up in Screen Mirroring, the router may isolate devices from each other or block mDNS — switch back to the board's hotspot.")
                } else {
                    Text("Turn off Personal Hotspot before joining. While joined, the internet goes over cellular data. Switch back in Settings › Wi-Fi when you are done.")
                }
            }
            .sheet(isPresented: $lanSheet) { LanSheet(app: app) }
            FirmwareSection(app: app, updater: app.firmware, board: board)
            if board.pairedID != nil {
                HeaderSection {
                    Button("Unpair Board", role: .destructive) { Task { await board.unpair() } }
                    Button("Forget in This App", role: .destructive) { board.forget() }
                } footer: {
                    Text("Unpair erases the bonds on the board. iOS keeps its own: also tap (i) next to \"\(BoardName.current)\" in Settings › Bluetooth and choose Forget This Device.")
                }
            }
        }
        .navigationTitle("Board")
        .navigationBarTitleDisplayMode(.inline)
        .task { await app.refreshHotspot() }
        .task(id: board.connected) { stuck = false; stuck = await BoardRepairHint.wait(connected: board.connected) }
    }
}
