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

    /// After a round: its last step (action, changed, landed) and whether the round changed the screen a lot.
    /// Only a big change or the pointer seen on the target shows it works: a small change may be something moving
    /// by itself, and a far reading may be such a thing taken for the pointer.
    mutating func note(_ step: JObject, big: Bool) -> Next {
        guard armed, let action = step["action"]?.str, Self.pointerActions.contains(action),
              step["changed"]?.bool != nil else { return .wait }
        if big || Self.landedOnTarget(step) { armed = false; return .wait }  // the pointer works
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
    mutating func probed(_ seen: Bool?) -> Bool {
        armed = false  // one verdict per run (re-armed when the user says to go on)
        return seen == false
    }

    /// Armed again (a new run). Not after the user's Keep Going: one diagnosis per run.
    mutating func rearm() { self = TouchCheck() }

    /// The step's reason (trace, help panel, free-line run end as `stall`).
    static let reason = "gestures do not reach the iPhone: the pointer was not seen and taps changed nothing"

    /// Bluetooth: the board says a mouse host is connected, but its pointer never shows on this iPhone. That host is
    /// most likely another device the board was paired with (a Mac, an iPad: issue #199), so AssistiveTouch advice
    /// missed it (2026-11-29, a user on X: Mouse ready, no pointer, calibration and runs failing).
    static var otherHostAdvice: String {
        String(localized: "The board's Bluetooth mouse may be connected to another device, such as a Mac or iPad. Turn Bluetooth off there, or forget \(BoardName.current) there. Then on this iPhone, forget \(BoardName.current) in Settings › Bluetooth and pair it again.")
    }

    /// iOS draws no pointer at all while AssistiveTouch is off.
    static var assistiveTouchOff: String {
        String(localized: "AssistiveTouch is off, so iOS shows no pointer. Turn it on: Settings › Accessibility › Touch › AssistiveTouch.")
    }

    /// What to check when the pointer is not seen. `assistiveTouch`: UIAccessibility's answer, nil when it can't be
    /// trusted (the app in the background); off says so, on over Bluetooth points at another paired device.
    static func diagnosis(assistiveTouch: Bool?, wireless: Bool) -> String {
        if assistiveTouch == false { return assistiveTouchOff }
        return wireless ? otherHostAdvice : advice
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
