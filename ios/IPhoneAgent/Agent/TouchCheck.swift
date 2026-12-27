import Foundation

/// Gestures that reach the board but not the iPhone: the board acknowledges every move and click, yet iOS takes no
/// pointer from it (AssistiveTouch off, the board plugged into or paired with another device). The screen then never
/// changes and the run would spend its steps on taps that cannot work. Early in a run, a few pointer rounds that
/// changed nothing, with the pointer never seen by a landing check, ask for one probe (the pointer wiggled and looked
/// for); a probe that does not find it either stops the run with what to check.
/// Pure: the loop feeds each round's last step and the probe's answer. Armed only until the first sign that the
/// pointer works (a pointer round that changed the screen, or the pointer seen anywhere), so it costs nothing later.
struct TouchCheck {
    /// Pointer rounds that changed nothing before the probe: the first one (Henry 2026-11-29: a run whose pointer was on
    /// a Mac spun 3.5 min on its first tap). The probe looks for the pointer anywhere and stops only when sure
    /// (Pointer.pointerSeen: a fresh frame and no moving dot), so a slow page that changed nothing yet goes on.
    static let rounds = 1
    /// Actions that move the iOS pointer (keys, typing, Home and open go through the keyboard instead).
    static let pointerActions: Set<String> = ["tap", "swipe", "circle", "path", "back"]

    enum Next: Equatable { case wait, probe }

    private(set) var armed = true
    private(set) var unchanged = 0
    /// This run showed the pointer works: a pointer round changed the screen a lot, a landing saw it on the target,
    /// or the probe found it. Evidence for PointerProof where nothing else gives any (the absolute mouse).
    private(set) var works = false
    /// The last pointer round changed the screen a little (not enough to call it proof).
    private var smallChange = false
    /// A probe after such a round found no pointer: one more pointer round decides. A small change can be something
    /// moving by itself (a clock), but it can also be the tap's own effect where the probe can't see the pointer: on the
    /// iPhone X a Calculator key tap changed only the display, and the gray pointer on the dark key was not found.
    private(set) var secondLook = false

    /// After a round: its last step (action, changed, landed) and whether the round changed the screen a lot.
    /// Only a big change or the pointer seen on the target shows it works: a small change may be something moving
    /// by itself, and a far reading may be such a thing taken for the pointer.
    mutating func note(_ step: JObject, big: Bool) -> Next {
        guard armed, let action = step["action"]?.str, Self.pointerActions.contains(action),
              step["changed"]?.bool != nil else { return .wait }
        if big || Self.landedOnTarget(step) { (armed, works) = (false, true); return .wait }  // the pointer works
        smallChange = step["changed"]?.bool == true
        // the second pointer round in a row that changed the screen: taps land, the probe just could not see the pointer
        if secondLook && smallChange { armed = false; return .wait }
        unchanged += 1
        return unchanged >= Self.rounds ? .probe : .wait
    }

    /// Units (0-1000) a landing may miss the target by and still show the pointer (Pointer.maxMiss).
    static let onTarget = 60.0

    /// The landing check saw the pointer within `onTarget` of the tap's target.
    static func landedOnTarget(_ s: JObject) -> Bool {
        guard case .arr(let p)? = s["landed"], p.count == 2, let lx = p[0].double, let ly = p[1].double,
              let x = s["x"]?.double, let y = s["y"]?.double else { return false }
        return max(abs(lx - x), abs(ly - y)) <= onTarget
    }

    /// The probe's answer: true = the pointer is not reaching the iPhone (stop and say so); nil = could not tell.
    /// `changedLate`: the screen changed a lot by the time the probe was done, so the tap did land: a page drawn after
    /// the early look, with iOS hiding the pointer once a text field took focus (2026-12-02, Notes' new note: #1447).
    /// `atTarget`: the screen changed where the tap aimed, so it landed (TouchCheck never fails on that).
    mutating func probed(_ seen: Bool?, changedLate: Bool = false, atTarget: Bool = false) -> Bool {
        if seen == false && !changedLate && !atTarget && smallChange && !secondLook {
            secondLook = true  // still armed: the next pointer round decides
            return false
        }
        armed = false  // one verdict per run (re-armed when the user says to go on)
        if seen == true || changedLate || atTarget { works = true }
        return seen == false && !changedLate && !atTarget
    }

    /// Armed again (a new run). Not after the user's Keep Going: one diagnosis per run.
    mutating func rearm() { self = TouchCheck() }

    /// The step's reason (trace, help panel, free-line run end as `stall`).
    static let reason = "gestures do not reach the iPhone: the pointer was not seen and taps changed nothing"

    /// Why the pointer is not on this iPhone: first what the board itself reports (sure), then AssistiveTouch, then
    /// the guesses. 2026-11-29: the user's board was paired only with his iPhone, so "another device" alone missed
    /// a board set to USB input but powered from a power bank, and a Bluetooth mouse iOS never connected.
    enum Cause: Equatable {
        case usbNotOnPhone       // input is USB, the board's USB sees no host: a charger or power bank only powers it
        case bluetoothNotPaired  // input is Bluetooth, iOS has not connected the board's mouse (status hid not ok)
        case assistiveTouchOff   // iOS draws no pointer at all
        case otherHost           // Bluetooth looks fine: another paired device (a Mac, an iPad: issue #199) or a stale pairing
        case usb                 // USB looks fine: AssistiveTouch, the cable

        /// Pairing the board again is the fix.
        var pairs: Bool { self == .bluetoothNotPaired || self == .otherHost }
        /// Nothing the board or iOS reports explains it: ask the user if they see the pointer (PointerQuestion).
        var guess: Bool { self == .otherHost || self == .usb }
    }

    /// `assistiveTouch`: UIAccessibility's answer, nil when it can't be trusted (the app in the background).
    static func cause(assistiveTouch: Bool?, status: BoardStatus?) -> Cause {
        if let s = status {
            if s.hidTransport == "usb" && s.usb == "off" { return .usbNotOnPhone }
            if s.bleInput && s.hid != "ok" { return .bluetoothNotPaired }
        }
        // not `assistiveTouch == false`: UIAccessibility says false with AssistiveTouch on (13 Pro, iOS 27, 2026-11-29);
        // the advice for the other causes says to check AssistiveTouch
        return status?.bleInput == true ? .otherHost : .usb
    }

    /// What to check when the pointer is not seen, for people.
    static func diagnosis(assistiveTouch: Bool?, status: BoardStatus?) -> String {
        switch cause(assistiveTouch: assistiveTouch, status: status) {
        case .usbNotOnPhone: usbNotOnPhone
        case .bluetoothNotPaired: bluetoothNotPaired
        case .assistiveTouchOff: assistiveTouchOff
        case .otherHost: otherHostAdvice
        case .usb: advice
        }
    }

    static var usbNotOnPhone: String {
        String(localized: "The board's mouse is set to USB, but its USB port isn't connected to an iPhone: a power bank or charger only powers it. Plug the board into this iPhone, or switch the board to Bluetooth.")
    }

    static var bluetoothNotPaired: String {
        String(localized: "The app reaches the board, but iOS hasn't connected its Bluetooth mouse: in Settings › Bluetooth, \(BoardName.current) isn't Connected. Pair it again.")
    }

    static var otherHostAdvice: String {
        String(localized: "The board's Bluetooth mouse may be connected to another device, such as a Mac or iPad. Turn Bluetooth off there, or forget \(BoardName.current) there. Then on this iPhone, forget \(BoardName.current) in Settings › Bluetooth and pair it again.")
    }

    /// iOS draws no pointer at all while AssistiveTouch is off.
    static var assistiveTouchOff: String {
        String(localized: "AssistiveTouch is off, so iOS shows no pointer. Turn it on: Settings › Accessibility › Touch › AssistiveTouch.")
    }

    /// What to check, for people (USB).
    static var advice: String {
        String(localized: "The board is connected, but the iPhone isn't taking its pointer. Check that AssistiveTouch is on (Settings › Accessibility › Touch › AssistiveTouch), that the board is plugged into this iPhone, then unplug and replug it.")
    }
}

/// Evidence that the board's pointer shows on this iPhone, kept per board link (BoardCommands.links). The board's own
/// "mouse ok" only says some host has its mouse (a Mac it was paired with, issue #199), so the Pointer chip turns
/// green only on evidence: a calibration that worked, or the pointer found moving on the mirrored screen after a nudge.
/// Red only when sure (a fresh frame after the nudge, no moving dot anywhere); no frame, a stale one, mirroring off or
/// an absolute pointer is "can't tell" and never holds a run back (Henry 2026-11-29: never block the normal flow).
struct PointerProof: Equatable {
    enum Verdict: String, Equatable { case seen, unseen }

    private(set) var verdict: Verdict?
    private(set) var link = -1

    /// One look's answer: nil when it can't tell.
    static func judge(found: Bool, freshFrames: Bool, mirroring: Bool, absolute: Bool) -> Verdict? {
        if found { return .seen }
        guard mirroring, !absolute, freshFrames else { return nil }
        return .unseen
    }

    /// The verdict on this link; a new link (the board reconnected or re-paired) knows nothing yet.
    func verdict(on link: Int) -> Verdict? { link == self.link ? verdict : nil }

    /// A look that could not tell keeps what was known.
    mutating func record(_ verdict: Verdict?, link: Int) {
        guard let verdict else { return }
        self.verdict = verdict
        self.link = link
    }

    /// Only a sure "not seen" on this link holds a run back.
    func blocks(on link: Int) -> Bool { verdict(on: link) == .unseen }
}
