import Foundation

/// The screen feed is gone; acting now would be guessing.
struct BlindError: LocalizedError {
    var reason = "lost the phone screen: reconnect Screen Mirroring"
    /// Which code path ended the run, sent as run_end `error` when the reason alone can't tell (the bare reason above).
    var cause: String?
    var errorDescription: String? { reason }

    /// waitForScreen had to fetch a fresh image but nothing could (no restore handler).
    static let noRestore = "blind_no_restore"
    /// The loop had no screen source at all.
    static let noScreen = "blind_no_screen"
}

/// The board refused a gesture with "err phone usb asleep (unlock the phone)": its USB to the iPhone is suspended
/// (firmware usbReady, after a remote wakeup that did not take). Counted as AI errors, three of them stopped a run
/// with "the AI service didn't give a usable answer". Now the run waits in Recovery as `locked` until a probe the
/// board answers without that refusal, and a run that times out there says so (run_end error `usb_asleep`).
enum UsbAsleep {
    static let cause = "usb_asleep"
    /// Seconds between probes while waiting: each is one board command.
    static let probeEvery = 2.0
    /// A probe that moves nothing: it goes through the same USB check as every gesture (`ping` does not).
    static let probe = "move 0 0"

    static func matches(_ error: Error) -> Bool {
        (error as? DeviceError)?.message.contains("usb asleep") == true
    }

    /// True while the board still refuses the probe for the same reason (no board: can't tell, false).
    @MainActor static func still(_ device: HIDDevice?) async -> Bool {
        guard let device else { return false }
        do { _ = try await device.send(probe); return false } catch { return matches(error) }
    }
}

/// Self-healing after a lost link: which part is missing (board, hotspot, mirroring, fresh image), when to ask the user,
/// and when to give up. Pure: the caller polls it with the link state and the time.
struct Recovery {
    /// What the app sees of the link right now.
    struct Link: Equatable {
        var connected: Bool       // BLE link to the board is up
        var sta: Int?             // phones joined to the board's hotspot, or 1/0 = board on the LAN (nil = unknown)
        var ap: String?           // idle | connected | streaming
        var net: String?          // the board's Wi-Fi mode: ap | sta | none (nil = hotspot, the default)
        var frameAt: Double       // when the newest decoded frame arrived
        var stalled = false       // the board itself gets no frames from AirPlay: ask the user at once
        var needsPointer = false  // The pointer can disconnect while GATT and mirroring stay up.
        var usb: String? = nil    // USB HID boards only (nil on a wireless one): ok | asleep | off; asleep = locked
        var locked = false        // protected data unavailable: a passcode is set and the phone is locked

        /// The board joins the home Wi-Fi instead of opening its hotspot.
        var lan: Bool { net == "sta" || net == "none" }
        /// The board is up but its mouse no longer reaches this iPhone, while mirroring may still stream.
        var inputGone: Bool { needsPointer || usb == "off" }
    }

    /// `cable`: a USB HID board that stays powered (a charger, a battery) but is no longer plugged into this iPhone.
    enum Part: Equatable { case board, locked, cable, pointer, hotspot, mirroring, frames }

    struct Stage: Equatable {
        var part: Part
        var ask: Bool  // waited long enough: the user has to do something
        var lan = false  // the board is in LAN mode: the "hotspot" part means the board left the router
    }

    enum Next: Equatable {
        case wait(Stage)
        case live
        case giveUp(String)
    }

    /// How long each part may come back by itself before the user is asked; then the whole limit.
    static let quiet: [Part: Double] = [.board: 30, .locked: 5, .cable: 10, .pointer: 5, .hotspot: 30, .mirroring: 20, .frames: 20]
    static let limit = 300.0

    let started: Double
    let limit: Double
    private(set) var stage: Stage?
    private var partSince = 0.0

    init(at t: Double, limit: Double = Self.limit) { started = t; self.limit = limit }

    /// Live once the board is back, mirroring streams and a frame newer than the loss has been decoded.
    mutating func next(_ l: Link, at t: Double) -> Next {
        // Locked sits after the board and before Wi-Fi: USB is asleep or protected data is unavailable.
        // Nothing here types a passcode or otherwise tries to unlock.
        let part: Part? = !l.connected ? .board
            : (l.locked || l.usb == "asleep") ? .locked
            : l.usb == "off" ? .cable
            : l.needsPointer ? .pointer
            : l.sta == 0 ? .hotspot
            : l.ap != "streaming" ? .mirroring
            : l.frameAt <= started ? .frames
            : nil
        guard let part else { stage = nil; return .live }
        if part != stage?.part { partSince = t }
        stage = Stage(part: part, ask: t - partSince >= (part == .frames && l.stalled ? 0 : Self.quiet[part]!), lan: l.lan)
        if t - started >= limit { return .giveUp(Self.reason(part, after: limit, lan: l.lan)) }
        return .wait(stage!)
    }

    /// True for the 5-minute wording and for the same sentence with a longer limit ("in 120 minutes"), in either
    /// network mode.
    /// `lan` picks one network mode's wording (only the hotspot part words them apart).
    static func matches(_ why: String, _ part: Part, lan: Bool? = nil) -> Bool {
        (lan.map { [$0] } ?? [false, true]).contains { lan in
            let full = reason(part, lan: lan)
            if why == full { return true }
            guard let range = why.range(of: #" (in|for) \d+ minutes$"#, options: .regularExpression) else { return false }
            return full.hasPrefix(why[..<range.lowerBound])
        }
    }

    /// Mirroring is up but the board holds no video at all (no bytes buffered, 0 fps) and no frame was ever decoded:
    /// iOS opened the session and sends no picture (2026-11-25: the board on this iPhone's own Personal Hotspot,
    /// startup waited 196 s while audio kept `vage` fresh). It doesn't fix itself, so the start stops after
    /// `noVideoAfter` seconds instead of the 5-minute limit.
    static let noVideoAfter = 30.0
    static func noVideo(ap: String?, gop: Int?, fps: Double?, hasFrame: Bool) -> Bool {
        ap == "streaming" && !hasFrame && gop == 0 && (fps ?? 0) == 0
    }
    static var noVideoReason: String {
        String(localized: "Screen Mirroring is connected, but no picture arrives. Stop Screen Mirroring and start it again. If the board is on this iPhone's Personal Hotspot, put both on another Wi-Fi: mirroring sends no picture there.")
    }

    /// The board's answer to a snap while its buffer is frozen ("err video frozen (restart screen mirroring)").
    static func videoFrozen(_ error: Error) -> Bool { error.localizedDescription.contains("video frozen") }

    /// The board's GOP filled up during a long mirroring session and no keyframe has come since: no picture until
    /// Screen Mirroring restarts.
    static var frozenReason: String {
        String(localized: "The screen picture froze. In Control Center, stop Screen Mirroring and choose \(BoardName.current) again.")
    }

    static func reason(_ part: Part, after seconds: Double = Self.limit, lan: Bool = false) -> String {
        if abs(seconds - Self.limit) < 1 {
            switch part {
            case .board: return String(localized: "the board did not come back in 5 minutes")
            case .locked: return String(localized: "the iPhone stayed locked for 5 minutes")
            case .cable: return String(localized: "the board was not plugged back into the iPhone in 5 minutes")
            case .pointer: return String(localized: "the Bluetooth pointer did not reconnect in 5 minutes")
            case .hotspot: return lan
                ? String(localized: "the board did not rejoin the Wi-Fi in 5 minutes")
                : String(localized: "the iPhone did not rejoin the board's Wi-Fi in 5 minutes")
            case .mirroring: return String(localized: "Screen Mirroring did not come back in 5 minutes")
            case .frames: return String(localized: "no fresh screen image arrived in 5 minutes")
            }
        }
        let minutes = max(1, Int((seconds / 60).rounded()))
        switch part {
        case .board: return String(localized: "the board did not come back in \(minutes) minutes")
        case .locked: return String(localized: "the iPhone stayed locked for \(minutes) minutes")
        case .cable: return String(localized: "the board was not plugged back into the iPhone in \(minutes) minutes")
        case .pointer: return String(localized: "the Bluetooth pointer did not reconnect in \(minutes) minutes")
        case .hotspot: return lan
            ? String(localized: "the board did not rejoin the Wi-Fi in \(minutes) minutes")
            : String(localized: "the iPhone did not rejoin the board's Wi-Fi in \(minutes) minutes")
        case .mirroring: return String(localized: "Screen Mirroring did not come back in \(minutes) minutes")
        case .frames: return String(localized: "no fresh screen image arrived in \(minutes) minutes")
        }
    }
}

extension Recovery.Stage {
    /// For the log: "recover: …".
    var logLine: String {
        switch (part, ask) {
        case (.cable, false): return "board up, its USB is not connected to this iPhone (usb off); waiting for it"
        case (.cable, true): return "board's USB still off this iPhone; asked the user to plug it in"
        case (.pointer, _): return "waiting for the Bluetooth pointer to reconnect to this iPhone"
        case (.board, false): return "BLE link lost; reconnecting"
        case (.board, true): return "board still gone; asked the user to check it"
        case (.locked, false): return "iPhone locked; waiting for it to be unlocked (a passcode is never typed)"
        case (.locked, true): return "iPhone still locked; asked the user to unlock it"
        case (.hotspot, false): return lan ? "board off the Wi-Fi; waiting for it to rejoin" : "board up, iPhone not on its hotspot (sta 0); waiting for iOS to rejoin"
        case (.hotspot, true): return lan ? "board still off the Wi-Fi; asked the user to check the network" : "iPhone still off the hotspot; asked the user to join it"
        case (.mirroring, false): return "board and hotspot up, no mirroring session; waiting for iOS to resume mirroring"
        case (.mirroring, true): return "mirroring still off; asked the user to start it"
        case (.frames, false): return "mirroring session active, no fresh decoded image; waiting for a frame"
        case (.frames, true): return "mirroring session active, still no fresh decoded image; asked the user to reconnect mirroring"
        }
    }

    /// Dynamic Island label: compact and full.
    var status: IslandStatus {
        switch (part, ask) {
        case (.cable, _):
            return IslandStatus(short: String(localized: "Plug in board"),
                                full: String(localized: "The board isn't plugged into this iPhone. Plug it in and the run goes on."),
                                look: nil, minimal: String(localized: "USB"))
        case (.pointer, _):
            return IslandStatus(short: String(localized: "Pointer"), full: String(localized: "Waiting for the Bluetooth pointer…"), look: nil)
        case (.board, _):
            return .waitingForBoard
        case (.locked, _):
            return IslandStatus(short: String(localized: "Unlock iPhone"),
                                full: String(localized: "iPhone is locked. Unlock it and the run goes on. A passcode is never typed."),
                                look: nil, minimal: String(localized: "Locked"))
        case (.hotspot, false):
            return IslandStatus(short: lan ? String(localized: "Wi-Fi…") : String(localized: "Joining Wi-Fi…"),
                                full: lan ? String(localized: "Waiting for the board to rejoin the Wi-Fi…")
                                          : String(localized: "Rejoining the board's Wi-Fi…"),
                                look: nil, minimal: String(localized: "Wi-Fi"))
        case (.hotspot, true):
            return IslandStatus(short: lan ? String(localized: "Check Wi-Fi") : String(localized: "Join Wi-Fi"),
                                full: lan ? String(localized: "The board is off the Wi-Fi. Check the network in Settings › Board")
                                          : String(localized: "Join the board's Wi-Fi to continue"),
                                look: nil, minimal: String(localized: "Wi-Fi"))
        case (.mirroring, false):
            return IslandStatus(short: String(localized: "Mirroring…"), full: String(localized: "Waiting for mirroring…"),
                                look: nil, minimal: String(localized: "Mirror"))
        case (.mirroring, true):
            return IslandStatus(short: String(localized: "Start Mirroring"),
                                full: String(localized: "Tap Screen Mirroring → \(BoardName.current) to continue"),
                                look: nil, minimal: String(localized: "Mirror"))
        case (.frames, false):
            return IslandStatus(short: String(localized: "Waiting frame…"),
                                full: String(localized: "Mirroring is connected. Waiting for a fresh screen image…"),
                                look: nil, minimal: String(localized: "Frame"))
        case (.frames, true):
            // What to do, as the line says: the island alone read "Frame", with nothing to act on (2026-11-23)
            return IslandStatus(short: String(localized: "Mirror Again"),
                                full: String(localized: "No new screen image. Stop and restart Screen Mirroring to continue."),
                                look: nil, minimal: String(localized: "Mirror"))
        }
    }

    /// One sentence for the Live Activity line, the in-app banner and the notification body.
    var line: String {
        switch (part, ask) {
        case (.cable, false): return String(localized: "The board's USB left this iPhone. Waiting for it to come back…")
        case (.cable, true): return String(localized: "Plug the board into this iPhone's USB-C port; the run goes on when it is back.")
        case (.pointer, false): return String(localized: "Waiting for the Bluetooth pointer…")
        case (.pointer, true): return String(localized: "Pair the Bluetooth pointer on this iPhone in AssistiveTouch settings.")
        case (.board, _): return IslandStatus.waitingForBoard.full
        case (.locked, _): return String(localized: "The iPhone is locked. Unlock it and the run goes on. A passcode is never typed.")
        case (.hotspot, false): return lan
            ? String(localized: "The board restarted or lost the Wi-Fi. Waiting for it to rejoin…")
            : String(localized: "The board restarted. Waiting for the iPhone to rejoin its Wi-Fi…")
        case (.hotspot, true): return lan
            ? String(localized: "The board is off the Wi-Fi. Check the network in ESP32 Agent › Settings › Board; the run goes on when it is back.")
            : String(localized: "Join the board's Wi-Fi in Settings › Wi-Fi; the run goes on when it is back.")
        case (.mirroring, false): return String(localized: "Board is back. Waiting for Screen Mirroring to resume…")
        case (.mirroring, true): return String(localized: "Open Control Center, tap Screen Mirroring → \(BoardName.current); the run goes on from here.")
        case (.frames, false): return status.full
        case (.frames, true): return String(localized: "Stop and restart Screen Mirroring → \(BoardName.current); I’ll continue when a fresh image arrives.")
        }
    }
}
