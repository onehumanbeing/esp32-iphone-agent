import Foundation
import UIKit

/// Check Up (Settings, and after a failed start, calibration or touch check): goes through what a run needs, one
/// item at a time, and ends with one sentence and the fix. Henry 2026-11-29: a user had every chip green and no
/// pointer; finding "USB input on a power bank" took a day of logs. Never part of a run: it only reads, and the
/// pointer look moves the pointer on Home (PointerProof). AssistiveTouch is no item: UIAccessibility says off with
/// it on (iOS 27), so it appears only in advice.
@MainActor final class HealthCheck: ObservableObject {
    enum Item: String, CaseIterable { case board, firmware, input, bluetooth, mirroring, pointer, model }
    enum Level: Equatable { case checking, ok, warn, bad, skip }
    struct Row: Equatable { var item: Item; var level: Level; var detail: String }
    /// What the last line's button does.
    enum Fix: Equatable { case connect, updateFirmware, switchToBluetooth, pairAgain, mirroring, calibrate, model }
    struct Verdict: Equatable { var text: String; var fix: Fix?; var level: Level }

    /// What the check found; nil = not looked at yet (its row shows as checking).
    struct Facts {
        var boardChecked = false        // the board's status was read (until then every row is checking)
        var connected = false
        var status: BoardStatus?
        var screenRecording = false     // frames from the iPhone's own capture: no mirroring to check
        var firmwareBelowMinimum = false
        var firmwareOutdated = false
        var calibrated = false
        var absolute = false            // the absolute mouse: nothing to calibrate, never an item or a fix
        var frames: Bool?               // a fresh mirrored frame arrived
        var pointer: PointerProof.Verdict??  // .some(nil) = looked, can't tell
        var model: Bool?
        /// The pointer can be aimed: calibrated, or the absolute mouse (Henry 2026-11-30: no calibration shown for it).
        var ready: Bool { calibrated || absolute }
    }

    @Published private(set) var rows: [Row] = []
    @Published private(set) var verdict: Verdict?
    @Published private(set) var running = false
    @Published var reportLine: String?
    private unowned let app: AppModel

    init(app: AppModel) { self.app = app }

    /// Goes through the items. `lookAtPointer`: false during a run (the pointer is the run's).
    func run(lookAtPointer: Bool = true) async {
        guard !running else { return }
        running = true
        defer { running = false }
        (verdict, reportLine) = (nil, nil)
        var facts = Facts()
        show(facts)
        if app.board.connected { try? await app.board.refreshStatus() }
        facts.boardChecked = true
        facts.connected = app.board.connected
        facts.status = facts.connected ? app.board.status : nil
        facts.screenRecording = app.onDeviceCapture
        facts.firmwareBelowMinimum = app.firmware.belowMinimum
        facts.firmwareOutdated = app.firmware.outdated
        facts.calibrated = app.calibrator.hasValidCalibration
        facts.absolute = app.pointer.absolute
        show(facts)
        async let model = modelReachable()
        if facts.connected && !facts.screenRecording && facts.status?.ap == "streaming" {
            facts.frames = await app.feed.freshFrame() ?? false
        } else {
            facts.frames = false
        }
        show(facts)
        if app.pointer.absolute && app.calibrator.pointerProven {
            facts.pointer = .some(.seen)  // the user saw it or a run's tap worked: the look can't tell for this mouse
        } else if lookAtPointer && facts.connected && facts.frames == true && facts.ready && !app.agent.running {
            facts.pointer = .some(await app.calibrator.prove())
        } else {
            facts.pointer = .some(nil)
        }
        show(facts)
        facts.model = await model
        show(facts)
        verdict = Self.verdict(facts)
        let line = rows.map { "\($0.item.rawValue) \($0.level)" }.joined(separator: ", ")
        app.say("check up: \(line); verdict: \(verdict?.fix.map { "\($0)" } ?? "none")")
        Analytics.capture("check_up", ["fix": verdict?.fix.map { "\($0)" } ?? "none"])
    }

    /// After a failed start, calibration or touch check: checks in the background and, when something is wrong,
    /// offers the verdict on Home (CheckUpBanner). The pointer is looked at only with this app in front and no run.
    @Published var offered = false
    func afterTrouble(_ why: String) {
        guard !running, !MockMode.on else { return }
        app.say("check up: after \(why)")
        Task {
            await run(lookAtPointer: UIApplication.shared.applicationState == .active && !app.agent.running)
            offered = verdict.map { $0.level != .ok } ?? false
        }
    }

    private func show(_ facts: Facts) { rows = Self.rows(facts) }

    private func modelReachable() async -> Bool {
        guard app.modelReady else { return false }
        await app.pingLLM()
        return app.modelOK != false
    }

    /// The fix's action.
    func apply(_ fix: Fix) {
        switch fix {
        case .connect: app.setupPage = .connect
        case .updateFirmware: app.firmware.presented = true
        case .switchToBluetooth: Task { try? await BluetoothSteps.switchInput(to: "ble", on: app.board); app.setupPage = .act }
        case .pairAgain: app.calibrator.pairAgain()
        case .mirroring: app.setupPage = .see
        case .calibrate: app.calibrator.calibrate(why: String(localized: "Check Up"))
        case .model: app.setupPage = .brain
        }
    }

    func sendReport() async {
        reportLine = String(localized: "Sending…")
        reportLine = await DiagnosticReport.send(app)
    }

    // MARK: - what the facts say (pure, tested)

    static func rows(_ f: Facts) -> [Row] {
        let s = f.status
        func row(_ item: Item, _ level: Level, _ detail: String = "") -> Row { Row(item: item, level: level, detail: detail) }
        guard f.boardChecked else { return Item.allCases.map { row($0, .checking) } }
        guard f.connected, let s else {
            return [row(.board, .bad, String(localized: "Not connected"))]
                + Item.allCases.dropFirst().map { $0 == .model ? modelRow(f) : row($0, .skip) }
        }
        var out = [row(.board, .ok, String(localized: "Connected"))]
        let version = Firmware.version(of: s).description
        out.append(f.firmwareBelowMinimum ? row(.firmware, .bad, String(localized: "\(version), too old for this app"))
                   : f.firmwareOutdated ? row(.firmware, .warn, String(localized: "\(version), an update is available"))
                   : row(.firmware, .ok, version))
        let cause = TouchCheck.cause(assistiveTouch: nil, status: s)
        if cause == .usbNotOnPhone {
            out.append(row(.input, .bad, String(localized: "USB, but not plugged into an iPhone")))
        } else if s.hidTransport == "usb" && s.usb == "asleep" {
            out.append(row(.input, .warn, String(localized: "USB, asleep: unlock this iPhone")))
        } else {
            out.append(row(.input, .ok, s.bleInput ? String(localized: "Bluetooth") : String(localized: "USB")))
        }
        if !s.bleInput {
            out.append(row(.bluetooth, .skip, String(localized: "Not used (USB)")))
        } else {
            out.append(s.hid == "ok" ? row(.bluetooth, .ok, String(localized: "Connected"))
                       : row(.bluetooth, .bad, String(localized: "Not connected in Settings › Bluetooth")))
        }
        if f.screenRecording {
            out.append(row(.mirroring, .skip, String(localized: "Not used (Screen Recording)")))
        } else if s.ap == "other" {
            out.append(row(.mirroring, .bad, String(localized: "Another device is mirroring to the board")))
        } else if s.ap != "streaming" {
            out.append(row(.mirroring, .bad, String(localized: "Off")))
        } else {
            switch f.frames {
            case nil: out.append(row(.mirroring, .checking))
            case true?: out.append(row(.mirroring, .ok, String(localized: "Live")))
            case false?: out.append(row(.mirroring, .bad, String(localized: "On, but the picture is frozen")))
            }
        }
        switch f.pointer {
        case nil: out.append(row(.pointer, .checking))
        case .some(.seen?): out.append(row(.pointer, .ok, String(localized: "Seen on screen")))
        case .some(.unseen?): out.append(row(.pointer, .bad, String(localized: "Not seen on screen")))
        case .some(nil):
            out.append(!f.ready ? row(.pointer, .warn, String(localized: "Not calibrated yet"))
                       // Screen Recording: no screen between runs to look at, as on Home's Pointer chip
                       : f.screenRecording ? row(.pointer, .ok, String(localized: "Calibrated"))
                       : f.frames != true ? row(.pointer, .skip, String(localized: "Needs the mirrored screen"))
                       : row(.pointer, .warn, String(localized: "Couldn't tell")))
        }
        out.append(modelRow(f))
        return out
    }

    private static func modelRow(_ f: Facts) -> Row {
        switch f.model {
        case nil: Row(item: .model, level: .checking, detail: "")
        case true?: Row(item: .model, level: .ok, detail: String(localized: "Reachable"))
        case false?: Row(item: .model, level: .bad, detail: String(localized: "Not reachable"))
        }
    }

    /// One sentence and the fix: the first red item in the order a run needs them, else the first yellow one.
    static func verdict(_ f: Facts) -> Verdict {
        let rows = rows(f)
        guard let first = rows.first(where: { $0.level == .bad }) ?? rows.first(where: { $0.level == .warn }) else {
            return Verdict(text: String(localized: "Everything looks right. If a run still goes wrong, send a report so we can look."),
                           fix: nil, level: .ok)
        }
        let s = f.status
        let (text, fix): (String, Fix?) = switch (first.item, first.level) {
        case (.board, _):
            (String(localized: "The board isn't connected. Keep it powered and near this iPhone."), .connect)
        case (.firmware, .bad):
            (String(localized: "The board's firmware is too old for this app. Update it."), .updateFirmware)
        case (.firmware, _):
            (String(localized: "Everything works. A board update is available."), .updateFirmware)
        case (.input, .bad):
            (TouchCheck.usbNotOnPhone, s?.hidm != nil ? .switchToBluetooth : nil)
        case (.input, _):
            (String(localized: "The board's USB is asleep. Unlock this iPhone, then try again."), nil)
        case (.bluetooth, _):
            (TouchCheck.bluetoothNotPaired, .pairAgain)
        case (.mirroring, _):
            s?.ap == "other"
                ? (String(localized: "Another device is mirroring to the board. Stop it there, then mirror this iPhone."), .mirroring)
                : s?.ap == "streaming"
                    ? (String(localized: "Screen Mirroring is on, but the picture is frozen. Stop mirroring and start it again."), .mirroring)
                    : (String(localized: "Screen Mirroring is off. Turn it on to the board in Control Center."), .mirroring)
        case (.pointer, .bad):
            (TouchCheck.diagnosis(assistiveTouch: nil, status: s),
             TouchCheck.cause(assistiveTouch: nil, status: s).pairs ? .pairAgain : nil)
        case (.pointer, _):
            f.ready
                ? (String(localized: "Everything else looks right, but I couldn't see the pointer this time. Check that AssistiveTouch is on, then check again."), nil)
                : (String(localized: "The pointer isn't calibrated yet."), .calibrate)
        case (.model, _):
            (String(localized: "The AI model isn't reachable. Check the model settings and the network."), .model)
        }
        return Verdict(text: text, fix: fix, level: first.level)
    }
}
