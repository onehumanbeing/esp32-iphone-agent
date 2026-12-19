import CoreGraphics
import Foundation

/// The same gesture leaving the screen unchanged time after time: a run tapped, opened or went Home again and again
/// while nothing changed, until it was stopped or its time ran out. The guards before let it through: RepeatGuard looks only at the step right before (a `wait` or a note
/// between two taps hid the repeat), holds no Home and, held twice, sends the same answer anyway; ThirdTapGuard and
/// NoProgress count whole rounds, start over on any other round in between (a wait, a held answer) and NoProgress
/// waits five of them; the stall count needs twelve.
///
/// Only a confirmed "no change" counts here (`still` on the step, AgentLoop.confirmStill): a frame captured after the
/// action arrived, the round's settle was done, the screen was not moving by itself (StepWaits.moving) and a tap's
/// target was not a part that moves by itself. With no frame the result is unknown, never "unchanged" (2026-11-23,
/// iPhone X: a tap had worked but no frame had come, and the press again sent a message's leftover text).
/// Twice: one line in the next actor request (the same call, no extra one). Three times: one more settle and look,
/// since a slow phone or link may be the cause, and only if the screen is still the same the user is asked.
/// Pure: the loop feeds the steps.
enum StillRepeat {
    static let hintAt = 2, askAt = 3
    /// Rows after which the screen may be new or the user stepped in: the count starts over.
    static let breaks: Set<String> = ["resumed", "takeover", "reconnected", "help", "skipped", "restarted", "fail", "stale_look"]

    /// Confirmed no-changes of the same gesture (NoProgress.same: kind, target within a few units, text, key, app) in a
    /// row at the end of `steps`. Rows that sent nothing in between (a hold, a note, a wait that changed nothing) don't
    /// break it; a change, an unknown result or another gesture does. `say` speaks into a call: the screen needn't move.
    static func count(_ steps: [JObject]) -> Int {
        var n = 0
        var first: JObject?
        for s in steps.reversed() {
            let name = s["action"]?.str ?? ""
            if s["changed"] == .bool(true) || breaks.contains(name) { break }
            guard s["plan"] == nil, Actions.gestures.contains(name) else { continue }
            guard name != "say", s["still"] == .bool(true), first.map({ NoProgress.same([s], [$0]) }) ?? true else { break }
            first = first ?? s
            n += 1
        }
        return n
    }

    /// The line for the actor's prompt (empty below `hintAt`): next to the reply, where the model reads it.
    static func hint(_ steps: [JObject]) -> String {
        let n = count(steps)
        guard n >= hintAt, let last = steps.last(where: { Actions.gestures.contains($0["action"]?.str ?? "") }) else { return "" }
        return "\n\nDid nothing \(n) times: \(command(last)) was done \(n) times in a row and the screen stayed the same "
            + "each time (a new screen image came after each). Do not do it again: try a different way (another "
            + "element, a scroll, back, or another route to the goal)."
    }

    /// The gesture as the model writes it, e.g. `tap 500 812`, `open Settings`.
    static func command(_ s: JObject) -> String {
        let name = s["action"]?.str ?? ""
        func n(_ k: String) -> String { s[k]?.double.map { String(Int($0.rounded())) } ?? "?" }
        switch name {
        case "tap", "circle": return "`\(name) \(n("x")) \(n("y"))`"
        case "swipe": return "`swipe \(n("x1")) \(n("y1")) \(n("x2")) \(n("y2"))`"
        case "open": return "`open \(s["app"]?.str ?? "")`"
        case "key": return "`key \(s["combo"]?.str ?? "")`"
        case "type": return "`type \"\((s["text"]?.str ?? "").prefix(40))\"`"
        default: return "`\(name)`"
        }
    }

    /// The fail step's reason: a stall by its prefix (the free line's reason, the help panel's Keep Going).
    static let reason = "the screen did not change after the same action \(askAt) times, nor on a second look"

    /// What the user reads (Live Activity, notification).
    static var message: String {
        String(localized: "The same step changed nothing three times, even after a longer wait.")
    }
}

/// The run's stall count (AgentLoop.maxStalls rounds that changed nothing: the user is asked). Before 2026-11-27 any
/// round that was not a "no change" started it over: a `wait` (whatever it showed), a `read`, a held answer, so
/// tap, wait, tap, wait on a dead screen never got there and the line paid a look for each. Now only a round that
/// touched the screen (a gesture; `say` speaks into a call and needn't move it) with a verdict counts: changed starts
/// it over, unchanged adds one, anything else leaves it as is. Unlike StillRepeat, an unchanged result with no frame
/// after it (`noframe`) still adds one: this count is the backstop when frames stop coming (ReviewTests).
enum StallCount {
    static func next(_ n: Int, after steps: [JObject]) -> Int {
        guard let last = steps.last, let changed = last["changed"]?.bool else { return n }
        let start = steps.lastIndex { $0["thought"] != nil } ?? steps.count - 1  // the round: from its reply's first act
        let touched = steps[start...].contains { s in
            let name = s["action"]?.str ?? ""
            return s["plan"] == nil && Actions.gestures.contains(name) && name != "say"
        }
        guard touched else { return n }
        return changed ? 0 : n + 1
    }
}

/// Steps in a row whose action got no frame after it (`noframe`; iPad: `stale`), the model reading "no new screen
/// image yet" each time. 2026-12-09: video that lags (often when it goes over Bluetooth instead of Wi-Fi) let it act on
/// old pictures for step after step; LinkCheck passes as soon as any frame arrives. From `after` on, the next look
/// first waits for a frame captured after the last action (AgentLoop.frameLag); when none comes within `wait`, the
/// user is asked. Frames that arrive cost no wait. Pure: the loop feeds the steps.
enum FrameLag {
    nonisolated(unsafe) static var after = 2  // tests of other guards that fake "no frame ever" turn it off
    /// Generous: a long BLE catch-up takes seconds, not this long; past it the video is not coming by itself.
    nonisolated(unsafe) static var wait = 30.0  // tests shorten it

    /// Gesture steps with a verdict at the end of `steps` that got no frame after them. Steps without a verdict (the
    /// earlier gestures of a round) are skipped; a frame after one (changed, or a confirmed still) or a row after which
    /// the screen may be new (StillRepeat.breaks) ends the count.
    static func streak(_ steps: [JObject]) -> Int {
        var n = 0
        for s in steps.reversed() {
            let name = s["action"]?.str ?? ""
            if StillRepeat.breaks.contains(name) { break }
            guard s["plan"] == nil, Actions.gestures.contains(name) else { continue }
            let unseen = s["noframe"] == .bool(true) || s["stale"] == .bool(true)
            if !unseen && s["changed"] == nil { continue }
            guard unseen else { break }
            n += 1
        }
        return n
    }

    static func due(_ steps: [JObject]) -> Bool { streak(steps) >= after }

    /// Seconds into the wait before one snap is asked of the board (it sends its buffered video again from the last
    /// keyframe): a stream that went quiet often has the newer picture waiting there.
    nonisolated(unsafe) static var snapAfter = 5.0  // tests shorten it

    /// The fail step's reason (the run's end when the user stops).
    static let reasonStart = "no new screen image arrived for"
    static var reason: String { "\(reasonStart) \(Int(wait)) s after the last action" }

    /// The video can't show anything newer until the next keyframe (the decoder's reference chain broke, or the board's
    /// buffer froze): waiting doesn't help, restarting Screen Mirroring sends a keyframe at once. run_end error `frozen`.
    static let frozenReason = "the screen picture froze after the last action"
    static let frozenCause = "frozen"
    /// Another device on the network holds the board's video link (the board serves one at a time), so this iPhone
    /// gets no picture over Wi-Fi. run_end error `video_elsewhere`.
    static let elsewhereReason = "another device holds the board's video link"
    static let elsewhereCause = "video_elsewhere"

    /// Which ask fits: a frozen picture first (restart mirroring fixes it), then a device holding the video link.
    static func ask(frozen: Bool, owner: String?, bluetooth: Bool) -> (reason: String, message: String) {
        if frozen { return (frozenReason, Recovery.frozenReason) }
        if let owner { return (elsewhereReason, elsewhere(owner)) }
        return (reason, message(bluetooth: bluetooth))
    }

    static func elsewhere(_ owner: String) -> String {
        String(localized: "Another device on this Wi-Fi (\(owner)) holds the board's screen video, so no new picture reaches this iPhone. Close Manina AI or the CLI on that device, then tap Continue.")
    }

    /// What the user reads: with video over Bluetooth, the way to a faster screen.
    static func message(bluetooth: Bool) -> String {
        bluetooth ? hint : String(localized: "The board answered, but no new screen image arrived. Keep Screen Mirroring connected and try again.")
    }

    static var hint: String {
        String(localized: "The screen video comes over Bluetooth and lags. Put the iPhone on the board's Wi-Fi (or the network the board joined) for a faster screen.")
    }
}

/// The screen came back all black and stayed so: the app in front hides that screen from Screen Mirroring (a
/// protected view, a DRM video), which iOS mirrors as pure black, so the agent can't see it. Before, the model got
/// those black frames with the "no new screen image, prefer wait" note, so it waited and tried again until it gave
/// up as if the video had stalled. Now, after a short wait for a picture, the user is asked with what it really is;
/// Continue lets the model go on with a note saying so (no second ask until a screen that is not black was seen).
/// AgentLoop.protectedScreen runs it.
enum ProtectedScreen {
    /// A black screen this long is not an app still opening.
    nonisolated(unsafe) static var wait = 8.0  // tests shorten it
    static let reason = "the screen stayed black: the app in front hides it from Screen Mirroring"
    static let cause = "protected"

    /// What the user reads (help panel, notification).
    static var message: String {
        String(localized: "The screen shows only black in Screen Mirroring: the app in front hides this screen from mirroring, so the agent can't see it. Do this part yourself, then tap Continue, or tap Stop.")
    }

    /// The model's note when the user chose to go on over a black screen anyway.
    static let note = "\n\nNote: the screen is all black because the app in front hides it from Screen Mirroring (not "
        + "because the video stalled): waiting will not bring it back. Leave this screen (back, or another route) or finish without it."
}

/// The screen went all black and then no new frame came at all, so the recovery waited for one (`.frames`). A black
/// picture that stops is a screen hidden from Screen Mirroring, or a display that went dark: neither comes back while
/// the run waits, so after `ProtectedScreen.wait` the run ends naming it, not after the 5-minute recovery limit.
/// run_end: blind_mirroring with error `black_stall`. AgentLoop.waitForScreen runs it; pure.
enum BlackStall {
    static let cause = "black_stall"
    static var reason: String {
        String(localized: "The screen went black and no new picture came: the app in front may hide its screen from Screen Mirroring, or the screen turned off. Leave that screen or wake the iPhone, then start the task again.")
    }

    /// Black since `since` while waiting for a frame (`part` .frames): time to stop.
    static func due(part: Recovery.Part?, blackSince since: Double?, at t: Double) -> Bool {
        guard part == .frames, let since else { return false }
        return t - since >= ProtectedScreen.wait
    }
}

extension AgentLoop {
    /// ProtectedScreen: after a round, a black screen gets `ProtectedScreen.wait` to show something; still black, a
    /// fail step is recorded (true: ask the user). Asked once until a screen that is not black is seen again.
    func protectedScreen() async throws -> Bool {
        guard let screen, screen.live else { return false }
        let frame = screen.frame
        guard await Vision.off({ Vision.black(frame) }) else { protectedAsked = false; return false }
        guard !protectedAsked else { return false }
        try await gate?()
        cancelSpeculative("the screen is black")
        DebugLog.write("protected screen: the screen is black; waiting up to \(Int(ProtectedScreen.wait)) s for a picture")
        let started = now()
        while now() - started < ProtectedScreen.wait {
            try Task.checkCancellation()
            guard screen.live else { return false }  // a lost link is the recovery's
            try await Task.sleep(nanoseconds: 250_000_000)
            let latest = screen.frame
            if await !Vision.off({ Vision.black(latest) }) {
                DebugLog.write(String(format: "protected screen: a picture came after %.1f s", now() - started))
                return false
            }
        }
        DebugLog.write("protected screen: still black after \(Int(ProtectedScreen.wait)) s; asking the user")
        protectedAsked = true
        record(nil, ["action": .str("fail"), "reason": .str(ProtectedScreen.reason), "cause": .str(ProtectedScreen.cause),
                     "message": .str(ProtectedScreen.message)])
        return true
    }

    /// FrameLag: before the next look, wait for a frame from after the last action. True when none came in
    /// `FrameLag.wait` and a fail step was recorded (the caller asks the user). After `FrameLag.snapAfter` one snap is
    /// asked of the board. A frozen picture (no keyframe to decode from) gets that snap at once and, still frozen,
    /// asks to restart Screen Mirroring; another device holding the board's video is named. Any other screen that is
    /// not live is the recovery's (the look's waitForScreen), so the wait ends there.
    func frameLag() async throws -> Bool {
        let n = FrameLag.streak(steps)
        guard n >= FrameLag.after, !frameSince(lastActed), let screen else { return false }
        try await gate?()
        cancelSpeculative("no frame after the last \(n) actions")
        let bluetooth = videoOverBluetooth()
        if bluetooth, !slowVideoHinted { slowVideoHinted = true; onSlowVideo?() }
        DebugLog.write("frame lag: \(n) steps in a row got no frame after the action; waiting up to \(Int(FrameLag.wait)) s for one before the next look"
                       + (bluetooth ? " (video over Bluetooth)" : ""))
        let started = now()
        var snapped = false
        func ask(_ why: String) {
            let (reason, message) = FrameLag.ask(frozen: videoFrozen(), owner: videoOwnerElsewhere(), bluetooth: bluetooth)
            DebugLog.write("frame lag: \(why); asking the user (\(reason))")
            record(nil, ["action": .str("fail"), "reason": .str(reason), "message": .str(message)])
        }
        while !frameSince(lastActed) {
            try Task.checkCancellation()
            let frozen = videoFrozen()
            if frozen, snapped {
                ask("the picture stays frozen until the next keyframe")
                return true
            }
            guard frozen || screen.live else {
                DebugLog.write("frame lag: the screen is not live; recovery takes over")
                return false
            }
            // a frozen picture can't wait for the stream: the snap resends from the board's keyframe, if it still has one
            if !snapped, frozen || now() - started >= FrameLag.snapAfter {
                snapped = true
                DebugLog.write(frozen ? "frame lag: the picture is frozen; asking the board for a snap"
                                      : "frame lag: no frame in \(Int(FrameLag.snapAfter)) s; asking the board for a snap")
                let fresh = await screen.freshFrame()
                DebugLog.write("frame lag: snap \(fresh == true ? "came" : fresh == false ? "failed" : "unknown")")
                continue
            }
            if now() - started >= FrameLag.wait {
                ask("no frame in \(Int(FrameLag.wait)) s")
                return true
            }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        DebugLog.write(String(format: "frame lag: a frame from after the action came %.1f s later", now() - started))
        return false
    }

    /// A frame captured at or after `t` is shown. Unknown times (0, or no screen: the fakes) count as arrived.
    func frameSince(_ t: Double) -> Bool {
        guard let screen else { return true }
        let shown = screen.capturedAt > 0 ? screen.capturedAt : screen.updated
        return shown == 0 || shown >= t
    }

    /// After the round's settle, for a step that read as "no change": confirmed (`still`), or unknown for want of a
    /// frame after the action (`noframe`; the model reads "effect unknown"). A screen that moves by itself, or a tap on
    /// a part that does (`quiet`), proves nothing either way: neither. `final` false: right after the early settle
    /// (LookAhead), before the rest of the wait, where a frame may still come; set then, a speculative prompt stays
    /// the one the round ends with.
    func confirmStill(quiet: [CGRect], final: Bool = true) {
        let last = steps.count - 1
        guard last >= 0, steps[last]["changed"] == .bool(false) else { return }
        let target = steps[last]["x"]?.double.flatMap { x in steps[last]["y"]?.double.map { CGPoint(x: x / 1000, y: $0 / 1000) } }
        if StepWaits.moving || target.map({ p in quiet.contains { $0.contains(p) } }) == true {
            steps[last]["still"] = nil
            return
        }
        guard steps[last]["still"] == nil, steps[last]["noframe"] == nil else { return }
        // a tap whose pointer was not seen after it (tapChanged): the frames may be behind the phone, not still
        let behind = landingUnseen && steps[last]["action"]?.str == "tap"
        if frameSince(lastActed), !behind {
            steps[last]["still"] = .bool(true)
        } else if final {
            steps[last]["noframe"] = .bool(true)
            DebugLog.write("verdict: \(behind ? "the pointer not seen after the tap" : "no frame since the action");"
                           + " its effect is unknown, not \"no change\"")
        }
    }

    /// After a round: the same gesture changed nothing `StillRepeat.askAt` times. One more settle and a look at a
    /// frame from after it; still the same: a fail step is recorded (true: ask the user). Changed meanwhile: the step
    /// reads "changed" and the run goes on. No frame came: unknown, the run goes on.
    func stillAgain() async throws -> Bool {
        let n = StillRepeat.count(steps)
        guard n >= StillRepeat.askAt,
              let at = steps.lastIndex(where: { Actions.gestures.contains($0["action"]?.str ?? "") }) else { return false }
        try await gate?()
        cancelSpeculative("one more look before asking for help")
        let name = steps[at]["action"]?.str ?? ""
        let mask = [pointerAt] + pointerPath(steps[at], geometry: screen?.geometry)
        let looked = now()
        await screen?.settled(ignoring: mask)
        if !frameSince(looked) { _ = await screen?.fresh(since: looked) }
        guard frameSince(looked) else {
            DebugLog.write("still repeat: no frame on the second look; the result stays unknown, the run goes on")
            return false
        }
        let (before, after) = (shots[at], screen?.frame)
        if await Vision.off({ Vision.changed(before, after, ignore: mask) }) {
            DebugLog.write("still repeat: the \(name) changed the screen after a longer wait; the run goes on")
            steps[at]["changed"] = .bool(true)
            steps[at]["still"] = nil
            trace?.write(kind: "verdict", ["changed": .bool(true), "late": .bool(true)])
            prepareFrame(after)
            return false
        }
        DebugLog.write("still repeat: the same \(name) changed nothing \(n) times, nor on a second look; asking for help")
        record(nil, ["action": .str("fail"), "reason": .str(StillRepeat.reason), "message": .str(StillRepeat.message)])
        return true
    }
}
