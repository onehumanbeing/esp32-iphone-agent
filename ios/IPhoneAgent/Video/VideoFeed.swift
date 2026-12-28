import Foundation
import UIKit

/// What the agent and the pointer need from the screen (VideoFeed, or a fake in tests). Port of screen.py.
@MainActor protocol ScreenSource: AnyObject {
    var live: Bool { get }
    var frame: Data? { get }
    var updated: Double { get }
    /// When the shown image last differed from the one before (AirPlay repeats a still screen at full fps).
    var changed: Double { get }
    var capturedAt: Double { get }
    var aspect: Double { get }
    /// The shown frame is older than the last action and nothing newer came: fetch one before the model looks.
    var stale: Bool { get }
    /// How the frame sits on the device's screen; nil on iPhone (the frame is the screen).
    var geometry: ScreenGeometry? { get }
    /// No frame from after the last action arrived although the stream is healthy (iPad: AirPlay held frames back),
    /// so the shown frame says nothing about what the action did.
    var behind: Bool { get }
    /// After a gesture that ended at `since`: wait until the screen shows its result (and fetch it, in snap mode).
    /// `ignoring`: where the pointer was and went (fractions); changes there alone are not a result. Nor are changes
    /// only in `busy`: what moved by itself before the gesture (Vision.motion).
    func afterAction(since: Double, ignoring: [CGPoint], busy: [CGRect]) async
    /// A frame captured from now on, not the shown one (LinkCheck): false when none arrives; nil = can't tell.
    func freshFrame() async -> Bool?
    /// Throw when a source cannot recover without starting a new session (the phone's own capture was stopped).
    func checkAvailability() throws
}

/// How a run gets its frames: the live stream (`stream on`, the default: a frame in under a second), or one
/// snap after each action (`stream off`; waits for the board's whole GOP, often 20-30 s).
enum FrameMode: String {
    case stream, snap
    static let key = "frameModeV2"  // V2: drops the old saved "snap" left by earlier automatic fallbacks
    /// A command timeout switches the current run to snap; not saved, so the next run streams again.
    static var fallback: FrameMode?
    static var current: FrameMode {
        get { fallback ?? FrameMode(rawValue: UserDefaults.standard.string(forKey: key) ?? "") ?? .stream }
        set { UserDefaults.standard.set(newValue.rawValue, forKey: key); fallback = nil }
    }
}

/// What one agent step spent waiting for the screen. A screen that never stops moving (a video playing, a live
/// feed) makes every `settled` run to its `most`, several times per step; after one such long wait the rest of
/// the step only waits a short cap. `AgentLoop.step` resets this per step.
@MainActor enum StepWaits {
    /// A wait allowed at least this long that still ended without a quiet gap marks the screen as moving.
    static let longWait = 3.0
    /// The most any later `settled` in the same step waits.
    static let movingCap = 0.8
    static var moving = false
    /// When a step last found no still moment: a screen that keeps moving (a banner, a live map) does so in the next
    /// steps too, and each first wait ran to 4 s (2026-11-17, Meituan: 4 s in most steps). Within `recentFor`, the
    /// first wait is capped at `recentCap`.
    static var lastMoving = -1000.0
    static let recentFor = 120.0, recentCap = 1.0
    /// Steps in a row whose screen never stood still. From `alwaysAfter` on, every wait is capped at `movingCap` from
    /// the first: a game, a video or a live map never stops, and each step still waited 2 s before the cap, 3-7 s per
    /// step in all (2026-11-26, Kingdom Rush). A wait that finds a quiet moment ends it.
    static var movingSteps = 0, countedThisStep = false
    static let alwaysAfter = 1
    static var alwaysMoving: Bool { movingSteps >= alwaysAfter }
    static var settle = 0.0  // s spent in `settled`
    static var snaps = 0  // snaps asked for
    static var replied = 0.0  // when the actor's last reply arrived (AgentLoop.ask), for Metrics.Step.leadMs
    static var record = 0.0  // s the steps list took to update (AgentLoop.record)
    static var tree = ""  // the actor's tree this step: "server", "device total … ocr … cv …" (ms), "none"
    static func reset() { moving = false; countedThisStep = false; settle = 0; snaps = 0; replied = 0; record = 0; tree = "" }
}

extension ScreenSource {
    func checkAvailability() throws {}
    var changed: Double { updated }
    var stale: Bool { false }
    var geometry: ScreenGeometry? { nil }
    var behind: Bool { false }
    func afterAction(since: Double, ignoring spots: [CGPoint], busy: [CGRect]) async {
        await settled(ignoring: spots, busy: busy)
    }
    func freshFrame() async -> Bool? { nil }

    /// Wait until the screen stops changing. AirPlay keeps sending frames of a still screen (5 fps of tiny
    /// P-frames), so this watches when the image last changed, not when a frame last arrived: waiting on
    /// arrivals hit the `most` cap on every step (frame 4.0 s per step, 2026-10-19). Mid-animation frames are
    /// big and can reach us late over BLE, so a gap is only "quiet" once it also covers the last frame's lag.
    ///
    /// With `ignoring` (where the pointer was and went), frames that differ only there or in the status bar are
    /// still: after a tap the pointer fades for seconds, and a tap that changed nothing waited ~2.2 s (2026-11-06).
    ///
    /// `busy`: what moved by itself just before the gesture (Vision.motion, fractions); frames that differ only there
    /// are still too. 2026-11-11: a spinner or a small video kept moving through every wait after a tap, so each one
    /// ran to its `most` (4 s, then the 0.8 s cap) although the gesture's result had long shown.
    ///
    /// Once a long wait in the step found no quiet gap, waits are capped at `StepWaits.movingCap` (see there).
    /// True when it found the quiet gap, false when it ran to its `most` (or was cancelled).
    @discardableResult
    func settled(quiet: Double = 0.5, least: Double = 0.3, most: Double = 3, ignoring spots: [CGPoint] = [],
                 busy: [CGRect] = []) async -> Bool {
        let started = now()
        let recent = !StepWaits.moving && started - StepWaits.lastMoving < StepWaits.recentFor
        let cap = StepWaits.moving || StepWaits.alwaysMoving ? StepWaits.movingCap : recent ? StepWaits.recentCap : most
        let most = max(min(most, cap), least)  // the cap shortens the wait for quiet, never the minimum look delay
        defer { StepWaits.settle += now() - started }
        try? await Task.sleep(nanoseconds: UInt64(least * 1e9))
        var still = frame, moved = changed, checked = changed  // moved: the last change that counts
        let masked = !spots.isEmpty || !busy.isEmpty
        var busy = busy, spot = BusySpot()
        while !Task.isCancelled && now() - moved < quiet + lag && now() - started < most {
            try? await Task.sleep(nanoseconds: 100_000_000)
            guard changed > checked else { continue }
            checked = changed
            let (a, b, mask) = (still, frame, busy)
            if !masked {
                let oscillating = await Task.detached(priority: .userInitiated) {
                    Vision.isMicroOscillation(a, b)
                }.value
                if oscillating { continue }
                still = b
                moved = checked
                continue
            }
            let (moving, rects) = await Task.detached(priority: .userInitiated, operation: {
                let changed = Vision.changed(a, b, ignore: spots, busy: mask)
                let moving = changed && !Vision.isMicroOscillation(a, b, ignore: spots, busy: mask)
                return (moving, moving ? Vision.changeRects(a, b, ignore: spots, busy: mask) : nil)
            }).value
            guard moving else { continue }
            still = b
            if let learned = spot.repeating(rects) {  // the same small spot again and again: a banner, not the result
                busy.append(learned)
                DebugLog.write(String(format: "settle: set aside a spot that keeps changing (%.2f,%.2f %.2fx%.2f)",
                                      learned.minX, learned.minY, learned.width, learned.height))
                continue
            }
            moved = checked
        }
        let stood = !Task.isCancelled && now() - started < most
        if stood { StepWaits.movingSteps = 0 }  // it stood still
        if !Task.isCancelled, now() - started >= most, StepWaits.moving || StepWaits.alwaysMoving || most >= StepWaits.longWait
            || recent && most >= StepWaits.recentCap, !StepWaits.countedThisStep {
            StepWaits.countedThisStep = true
            StepWaits.movingSteps += 1
            if StepWaits.movingSteps == StepWaits.alwaysAfter {
                DebugLog.write(String(format: "settle: the screen has not stood still for %d steps; every wait is capped at %.1f s until it does",
                                      StepWaits.alwaysAfter, StepWaits.movingCap))
            }
        }
        if !Task.isCancelled, !StepWaits.moving, most >= StepWaits.longWait || recent && most >= StepWaits.recentCap,
           now() - started >= most {
            StepWaits.moving = true
            StepWaits.lastMoving = now()
            DebugLog.write(String(format: "settle: no still moment in %.1f s; the screen keeps moving, later waits this step are capped at %.1f s", most, StepWaits.movingCap))
        }
        return stood
    }

    /// How late the shown frame arrived after the board got it (0 when unknown), capped.
    private var lag: Double { capturedAt > 0 ? min(max(updated - capturedAt, 0), 1) : 0 }

    /// The first frame captured after `since` (received, when capture times are unknown), or nil if none in time.
    func fresh(since: Double, timeout: Double = 0.8) async -> Data? {
        let deadline = now() + timeout
        while (capturedAt > 0 ? capturedAt : updated) <= since {
            if Task.isCancelled || now() > deadline { return nil }
            try? await Task.sleep(nanoseconds: 20_000_000)
        }
        return Task.isCancelled ? nil : frame
    }
}

/// The phone's screen, mirrored over AirPlay to the board and forwarded over BLE, as JPEG frames.
/// A settle wait's memory of where the screen changed (VideoFeed.settled). 2026-11-29: a carousel banner or an
/// animated badge kept every wait at its cap, the rest of the screen long still. The third change in the same small
/// spot sets the spot aside for the rest of that wait; the first two still count, so a result that lands there and
/// loads in two steps is waited for. A change too big to place (nil) is the screen itself moving: no spot is learned.
/// A tiny spot (a text caret) goes aside at its second change: 2026-11-29, a caret blinking every 0.5 s in Notes kept
/// 30 of one A/B's waits at their cap and the look-ahead off, and a 1 s cap only sees it change twice.
struct BusySpot {
    private var seen: [CGRect] = []
    static let repeats = 3, tinyRepeats = 2, tiny = 0.005
    /// At most 2% of the screen: a caret, a spinner, a ticking counter. A block the size of a button that comes and
    /// goes is content and still counts (StillScreenTests, ActionSpeedTests).
    static let largest = 0.02

    mutating func repeating(_ rects: [CGRect]?) -> CGRect? {
        guard let rects, let first = rects.first else { seen = []; return nil }
        let box = rects.dropFirst().reduce(first) { $0.union($1) }
        let same = seen.filter { $0.intersects(box) }
        seen.append(box)
        guard same.count + 1 >= (box.width * box.height < Self.tiny ? Self.tinyRepeats : Self.repeats) else { return nil }
        let spot = same.reduce(box) { $0.union($1) }
        return spot.width * spot.height <= Self.largest ? spot : nil
    }
}

@MainActor final class VideoFeed: ObservableObject, ScreenSource {
    @Published private(set) var frame: Data?
    @Published private(set) var size = CGSize.zero
    @Published private(set) var note = ""  // last decoder problem, shown in Diagnostics
    private(set) var updated = 0.0
    private(set) var changed = 0.0
    /// When the board received the shown frame, in local time (≈; see `boardClock`).
    private(set) var capturedAt = 0.0
    /// A decode error or a lost chunk since the last good frame: the shown frame is stale until the next IDR.
    private(set) var broken = false
    private var noteLogged = 0.0
    private var clockOffset: Double?  // local s − board s, the smallest seen (≈ the link latency)
    var mirroring = false  // board status says ap == streaming
    /// Board status fz: its GOP filled up and no stream goes on from it, so nothing newer than the shown frame
    /// arrives until mirroring sends a keyframe (#25). The shown frame is stale, not "the screen didn't change".
    var frozen: Bool {
        get {
            #if DEBUG || HARNESS
            if Self.harnessFreeze.frozen(at: now()) { return true }
            #endif
            return boardFrozen
        }
        set { boardFrozen = newValue }
    }
    private var boardFrozen = false
    /// Decoding has failed since `decodeFailingSince` with no frame after it. A lost video packet breaks every
    /// frame after it until the next keyframe, which a still iPhone screen may not send for minutes (2026-11-12:
    /// six minutes blind, then "reconnect mirroring" only after 20 s). Three seconds of it is treated like a
    /// frozen feed: the user is asked to restart mirroring at once.
    private var decodeFailingSince: Double?
    var undecodable: Bool { decodeFailingSince.map { now() - $0 >= 3 } ?? false }
    var metrics: Metrics?
    weak var device: HIDDevice?
    /// The board streams every access unit over Wi-Fi while the app's session is up (see video_link.cpp), so
    /// the feed is always in step and a snap would only resend the GOP and stall that stream and BLE.
    var continuous: () -> Bool = { false }

    private var assembler = VideoAssembler()
    static let repeatBytes = 120  // a still 480x1040 screen streams ~75-byte P-frames (3 kbps at 5 fps)
    private var generation = 0
    private let decoder: H264Decoder
    @MainActor private final class DecodeDrain { var completed = false }

    init(decoder: H264Decoder = H264Decoder()) {
        self.decoder = decoder
        decoder.setScreen(UIScreen.main.nativeBounds.size)  // fixed per device: black bars are cropped (Letterbox)
        decoder.onFrame = { [weak self] f in DispatchQueue.main.async { self?.publish(f) } }
        decoder.onSessionLost = { [weak self] in self?.diag.sessionLost() }
        decoder.onChain = { [weak self] why, held in self?.chainChanged(why, held: held) }
        decoder.onError = { [weak self] msg in
            DispatchQueue.main.async {
                let bg = UIApplication.shared.applicationState == .background
                let note = bg ? "\(msg) [in background]" : msg
                if note != self?.note || now() - (self?.noteLogged ?? 0) > 5 {  // was only in Diagnostics
                    DebugLog.write("decoder: " + note)
                    self?.noteLogged = now()
                }
                self?.note = note
                self?.metrics?.decodeError(background: bg)
                self?.diag.decodeError()
                self?.broken = true
                if self?.decodeFailingSince == nil { self?.decodeFailingSince = now() }
                self?.resumeMs = nil  // the decoder needs the IDR again
            }
        }
    }

    /// The app went to the background: decode on in a new session (H264Decoder.renew).
    func enteredBackground() { decoder.renew("in background") }

    /// After an action whose frame never came (the stream broke and the snap failed or was older too): the shown
    /// frame is stale, so the screen is not live until one captured after the action decodes. 2026-11-06: frames
    /// 5–14 minutes old went to the model, which then answered a listening exercise with the old matching pairs.
    private var staleBefore = 0.0
    private var lastVia = "", seqJumpsLogged = 0
    /// A seq gap: ask the board to go on from `resumeMs` (at most once a second). Set by the app.
    var onGap: (() -> Void)?
    private var lastGapAsk = 0.0

    /// A seq gap breaks the stream until the next IDR. 2026-11-06 (fw 0.2.3): gaps of ~65535 with no Wi-Fi loss,
    /// i.e. a chunk older than the last one: say which link each came over (BLE and Wi-Fi feed one assembler).
    private func noteSeqJump(from: UInt16?, to: UInt16?, via: String) {
        guard seqJumpsLogged < 200, let from, let to else { return }
        seqJumpsLogged += 1
        let back = to &- from >= 0x8000
        DebugLog.write("video: seq \(from) -> \(to) (\(back ? "back \(from &- to)" : "gap \(to &- from &- 1)")) via \(via), last via \(lastVia)")
    }
    var stale: Bool { capturedAt < staleBefore }

    /// The decoder's reference chain is broken (RefChain): it holds the last good frame back from smear until the next
    /// IDR, and the screen is not live, so the agent waits as for a frozen feed instead of acting. Not `stale`: that
    /// makes the look restore at once (a snap), and the board's GOP from its older IDR has the same hole.
    private(set) var chainBroken = false
    private var chainBrokenAt = 0.0

    private func chainChanged(_ why: String?, held: Int) {
        if let why {
            guard !chainBroken else { return }
            (chainBroken, chainBrokenAt) = (true, now())
            DebugLog.write("video: reference chain broken (\(why)); keeping the last good frame, screen stale until the next keyframe")
        } else if chainBroken {
            chainBroken = false
            DebugLog.write(String(format: "video: keyframe after %.1f s; reference chain whole again (%d frames held back)", now() - chainBrokenAt, held))
        }
    }

    /// The board's `lost` (AirPlay packets it dropped for good) went up between two statuses. A board that restarted
    /// counts from 0 again: lower is not a loss.
    nonisolated static func boardLost(previous: Int?, now: Int?) -> Bool {
        guard let previous, let now else { return false }
        return now > previous
    }

    private var lastLost: Int?, lastUp: Int?, lastOverflows: Int?

    /// Each board status: a packet the board lost breaks the reference chain from the previous status's time on (the
    /// decoder can't see it: the units still come in order). A GOP that filled while the app's stream goes on from the
    /// board's tail (fz 0) leaves the stream in step: only logged.
    func boardStatus(lost: Int?, up: Int?, overflows: Int?, frozen: Bool) {
        if Self.boardLost(previous: lastLost, now: lost), let lost, let previous = lastLost {
            decoder.breakChain("the board lost \(lost - previous) AirPlay video packet\(lost - previous == 1 ? "" : "s")",
                               after: lastUp.map { UInt32(clamping: $0) })
        }
        if let overflows, let previous = lastOverflows, overflows > previous, !frozen {
            DebugLog.write("video: the board's GOP filled (overflows \(overflows)); its stream goes on from the tail (fz 0)")
        }
        lastLost = lost ?? lastLost
        lastUp = up ?? lastUp
        lastOverflows = overflows ?? lastOverflows
    }
    var live: Bool { mirroring && !frozen && !chainBroken && frame != nil && !stale && (device?.connected ?? false) }

    /// Frame width / height (portrait iPhone as a fallback).
    var aspect: Double { size.width > 0 && size.height > 0 ? size.width / size.height : 9 / 19.5 }
    /// iPad only (nil on iPhone): the shown frame on the screen in its current orientation.
    var geometry: ScreenGeometry? {
        guard DeviceKind.isPad, size.width > 0, size.height > 0, frame != nil else { return nil }
        return DeviceScreen.geometry(frameAspect: aspect)
    }
    private(set) var behind = false
    /// iPad: seconds to wait for a frame after the pointer nudge (see afterAction).
    static let stallWait = 4.5
    /// iPad: mouse units the pointer is wiggled by (and back) to make the screen redraw; small, so it stays on target.
    static let stallNudge = 4

    /// Totals for the background summary: access units assembled, and frames shown after decoding.
    private(set) var unitsReceived = 0, framesShown = 0
    /// The `vdiag` line's window (AppModel logs it every 5 s while a run goes).
    var diag = VideoDiag()

    /// One video chunk, from BLE (BoardLink) or Wi-Fi (VideoStream): both feed the one assembler.
    func receive(_ chunk: Data, via: String = "ble") {
        metrics?.videoBytes(chunk.count)
        let dropsBefore = assembler.drops, lastSeq = assembler.lastSeq
        let unit = assembler.add(chunk)
        if assembler.drops > dropsBefore {
            metrics?.videoDrops(assembler.drops - dropsBefore)
            diag.seqDrops += assembler.drops - dropsBefore
            broken = true
            noteSeqJump(from: lastSeq, to: assembler.lastSeq, via: via)
            if now() - lastGapAsk > 1 { lastGapAsk = now(); onGap?() }
        }
        lastVia = via
        guard var unit else { return }
        unitsReceived += 1
        diag.units += 1
        unit.generation = generation
        if !unit.snap { boardClock(ms: Int(unit.boardMs)) }  // snap units are resent late: their ages say nothing
        if unit.idr { metrics?.idrSeen() }
        if !unit.config { resumeMs = unit.boardMs }
        unitAt = now()
        decoder.queue.async { [decoder] in decoder.decode(unit) }
    }

    /// When the last video unit arrived (0: none yet).
    private(set) var unitAt = 0.0
    private var frozenAskedAt = 0.0

    /// The board says its GOP is frozen, no unit came for 3 s and the decoder knows where it was: ask the board to go
    /// on from there (its tail ring past the frozen GOP). The board stops following a stream whose keep-alive came
    /// 3 s late, and the link itself stayed up, so no reconnect sent the resume: no picture for 6 minutes until
    /// the run timed out (2026-11-27, case 36). Every 10 s at most; true when it is due.
    nonisolated static func frozenResumeDue(frozen: Bool, resumeMs: UInt32?, unitAge: Double, sinceAsked: Double) -> Bool {
        frozen && resumeMs != nil && unitAge > 3 && sinceAsked > 10
    }

    func askResumeIfFrozen(_ resume: () -> Void) {
        let t = now()
        guard Self.frozenResumeDue(frozen: frozen, resumeMs: resumeMs, unitAge: t - unitAt, sinceAsked: t - frozenAskedAt)
        else { return }
        frozenAskedAt = t
        DebugLog.write("video: the board's GOP is frozen and no video came for \(Int(t - unitAt)) s; asking it to go on after \(resumeMs ?? 0)")
        resume()
    }

    /// Board timestamp of the last unit handed to the decoder: a reconnecting Wi-Fi stream asks the board to go on
    /// right after it (`hello <token> at <ms>`) instead of resending the GOP. nil once the decoder lost its place.
    private(set) var resumeMs: UInt32?
    func forgetResume() { resumeMs = nil }

    /// The link (re)connected: chunk numbering starts over.
    func resetStream() { assembler.reset(); clockOffset = nil; shownMs = nil }  // the board may have rebooted: its clock too

    /// A board timestamp (status `up`, or a streamed unit) just arrived: keep the smallest offset.
    func boardClock(ms: Int) {
        let offset = now() - Double(ms) / 1000
        clockOffset = min(clockOffset ?? offset, offset)
    }

    /// Show a still frame (demo data).
    func show(_ jpeg: Data, width: Int, height: Int) {
        publish(H264Decoder.Frame(jpeg: jpeg, width: width, height: height, decodeMs: 4.2,
                                  unit: AccessUnit(data: Data(), idr: false, config: false, snap: false, boardMs: 0, generation: generation)))
    }

    /// Board time of the shown frame. A replay (the board resending its GOP from the IDR after a link switch, or
    /// the decoder's own after a lost session) is decoded to catch up but never shown: 2026-11-06 the model was
    /// handed the Screen Mirroring panel, Spotlight and a Home folder from minutes before, mid-lesson, and tapped
    /// Stop Mirroring. Snaps are exempt: the model only looks once the whole snap is decoded.
    private var shownMs: UInt32?
    /// When a replayed (hidden) frame last decoded: the board is resending its GOP and the stream is catching up.
    private var replayingAt = 0.0

    #if DEBUG || HARNESS
    static var harnessFreeze = HarnessFreeze()

    /// Harness `-freeze-video SECONDS [frozen|black]`, how the video stops. `stall`: decoded frames are dropped (the
    /// stream went quiet). `frozen`: also, the first snap asked in it gets the board's "video frozen" answer and the
    /// feed is frozen from then on, as when the board's buffer filled with no keyframe. `black`: an all-black frame is
    /// shown first (a screen hidden from Screen Mirroring, or a display gone dark) and the feed is frozen at once.
    struct HarnessFreeze {
        enum Mode: String { case stall, frozen, black }
        var until = 0.0
        var mode = Mode.stall
        var frozenSince: Double?

        func frozen(at t: Double) -> Bool { t < until && frozenSince != nil }
        /// A snap asked at `t`: true when the board would answer "video frozen" (the feed is frozen from then on).
        mutating func snapRefused(at t: Double) -> Bool {
            guard t < until, mode != .stall else { return false }
            if frozenSince == nil { frozenSince = t }
            return true
        }
    }

    /// The harness freeze in `mode` for `seconds`. `black` shows its black frame first.
    func harnessFreeze(_ seconds: Double, mode: HarnessFreeze.Mode) {
        Self.harnessFreeze = HarnessFreeze()  // an earlier freeze would drop the black frame
        if mode == .black { show(Self.blackJPEG(size), width: max(1, Int(size.width)), height: max(1, Int(size.height))) }
        let t = now()
        Self.harnessFreeze = HarnessFreeze(until: t + seconds, mode: mode, frozenSince: mode == .black ? t : nil)
    }

    /// An all-black JPEG the size of the screen's frames (a 60 x 130 one before any).
    static func blackJPEG(_ size: CGSize) -> Data {
        let (w, h) = size.width > 0 && size.height > 0 ? (Int(size.width), Int(size.height)) : (60, 130)
        let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.setFillColor(CGColor(gray: 0, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        return UIImage(cgImage: ctx.makeImage()!).jpegData(compressionQuality: 0.8) ?? Data()
    }
    #endif

    private func publish(_ f: H264Decoder.Frame) {
        guard f.unit.generation == generation else { return }
        #if DEBUG || HARNESS
        if now() < Self.harnessFreeze.until { return }  // -freeze-video: the frame is dropped
        #endif
        if let shownMs, f.unit.boardMs > 0, !f.unit.snap, f.unit.boardMs < shownMs { replayingAt = now(); return }
        if f.unit.boardMs > 0 { shownMs = f.unit.boardMs }
        // A repeat of a still screen: a tiny P-frame (skipped blocks only) or the very same image.
        let tiny = !f.unit.data.isEmpty && !f.unit.idr && !f.unit.config && f.unit.data.count < Self.repeatBytes
        let repeated = tiny || f.jpeg == frame
        frame = f.jpeg
        framesShown += 1
        updated = now()
        diag.shown(at: updated)
        if !repeated { changed = updated }
        capturedAt = clockOffset.map { Double(f.unit.boardMs) / 1000 + $0 } ?? updated
        broken = false
        decodeFailingSince = nil
        if size.width != CGFloat(f.width) || size.height != CGFloat(f.height) {
            size = CGSize(width: f.width, height: f.height)
            if DeviceKind.isPad { DebugLog.write("video: frames are \(f.width)x\(f.height)") }  // rotation, display size
        }
        metrics?.frameDecoded(ms: f.decodeMs)
    }

    /// The app asked the board to forward the stream (`stream on`).
    private(set) var streamOn = false

    /// Seconds a snap may take: the buffered GOP over the measured BLE rate, doubled, at least 8 s.
    var snapTimeout: Double {
        let gopBytes = Double(metrics?.board?.gop ?? 0)
        let kbps = max(metrics?.bleKbps ?? 0, metrics?.board?.ble?.kbps ?? 0, metrics?.board?.udp?.kbps ?? 0, 40)
        return max(8, gopBytes * 8 / 1000 / kbps * 2 + 3)
    }

    /// A current frame for the model. While the board streams, the live stream has it (an IDR comes every
    /// ~2 s): use a frame younger than `maxAge`, or wait for the next one. Snap only as a fallback, retried
    /// once with a longer timeout. Returns where the frame came from, for the log.
    @discardableResult
    func currentFrame(maxAge: Double = 1, wait: Double = 3) async throws -> String {
        if streamOn && mirroring {
            try Task.checkCancellation()
            if !broken && !frozen && frame != nil && now() - updated < maxAge { return "live" }
            if await fresh(since: now() - maxAge, timeout: wait) != nil && !broken { return "live (waited)" }
        }
        do {
            try await snap()
        } catch is BoardTimeout {
            DebugLog.write("snap timed out; retrying once with a longer timeout")
            try await snap(timeout: snapTimeout * 1.5)
        }
        return "snap"
    }

    private var inStep: Bool { continuous() && mirroring && !broken && !frozen && !chainBroken && frame != nil }

    /// The stream's next frame (a still screen still sends an IDR every ~2 s), else one real snap, even in step.
    func freshFrame() async -> Bool? {
        if streamOn && mirroring, await fresh(since: now(), timeout: 4) != nil, !broken { return true }
        do { try await snap(force: true) } catch { return false }
        return !frozen
    }

    /// Ask the board for the current GOP and wait until it is decoded. Returns the latency in ms. `force`: even when
    /// the stream is in step (where a snap is normally skipped).
    @discardableResult
    func snap(timeout: Double? = nil, decodeWait: Double = 1, force: Bool = false) async throws -> Double {
        try Task.checkCancellation()
        guard let device, device.connected else { throw DeviceError(message: "board not connected") }
        #if DEBUG || HARNESS
        if Self.harnessFreeze.snapRefused(at: now()) {
            DebugLog.write("harness: snap answered as the board does with a frozen buffer")
            throw DeviceError(message: "video frozen (restart screen mirroring)")
        }
        #endif
        let started = now(), previousFrame = updated
        StepWaits.snaps += 1
        if inStep && !force {
            // Already in step: take a newer frame if the screen moves within a second, else the current one is it
            // (2026-10-20: a 14 s snap stalled calibration, a 24 s one the run start).
            _ = await fresh(since: started, timeout: 1)
            staleBefore = 0  // in step: the shown frame is the screen now, however long ago it last changed
            DebugLog.write(String(format: "snap: skipped, Wi-Fi stream in step (frame %.1f s old)", now() - updated))
            return (now() - started) * 1000
        }
        if let channel = device as? CommandChannel {
            try await channel.send("snap", timeout: timeout ?? snapTimeout)
        } else {
            try await device.send("snap")
        }
        try Task.checkCancellation()
        // A snap delivers the whole GOP at once; decoding it can take seconds (≈45 fps in the 2026-10-17 log),
        // so `decodeWait` only starts once the decoder has caught up with it.
        let drain = DecodeDrain()
        let drainLimit = now() + max(decodeWait, 15)
        let acked = now()
        var caughtUp: Double?
        decoder.queue.async { DispatchQueue.main.async { drain.completed = true } }
        while !drain.completed || frame == nil || updated <= previousFrame || broken {
            try Task.checkCancellation()
            if drain.completed, caughtUp == nil { caughtUp = now() }
            guard now() < caughtUp.map({ $0 + max(0, decodeWait) }) ?? drainLimit else {
                broken = true
                DebugLog.write("snap: no new image (decoder \(drain.completed ? "caught up" : "still busy"), frame \(frame == nil ? "none" : String(format: "%.1f s old", now() - updated)))")
                throw DeviceError(message: String(localized: "The board answered, but no new screen image arrived. Keep Screen Mirroring connected and try again."))
            }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        try Task.checkCancellation()
        let ms = (now() - started) * 1000
        DebugLog.write(String(format: "snap: ack after %.0f ms, decoded +%.0f ms", (acked - started) * 1000, (now() - acked) * 1000))
        metrics?.snapLatency(ms)
        return ms
    }

    func stream(_ on: Bool) async throws {
        try await device?.send("stream \(on ? "on" : "off")")
        streamOn = on
    }

    /// The model must never see a frame from before the action that ended at `since`. Stream: let the screen
    /// settle, then wait (bounded) for a frame captured after the action; none while the stream is healthy means
    /// the screen did not change, but a broken stream (waiting for an IDR) needs a snap. Snap: give the UI a moment,
    /// snap, and snap once more if the GOP still ends before the action.
    func afterAction(since: Double, ignoring spots: [CGPoint], busy: [CGRect]) async {
        var snapped = false
        behind = false
        do {
            if FrameMode.current == .snap {
                try await Task.sleep(nanoseconds: 700_000_000)
                try await currentFrame()
                guard capturedAt < since else { return }
                DebugLog.write(String(format: "frame: snap ends %.1f s before the action; snapping again", since - capturedAt))
                try await Task.sleep(nanoseconds: 500_000_000)
                try await currentFrame()
            } else {
                await settled(ignoring: spots, busy: busy)
                if await newer(than: since, timeout: 1.5) { return }
                if frozen { return DebugLog.write("frame: none after the action; the board's video is frozen (no keyframe)") }
                if chainBroken { return DebugLog.write("frame: none after the action; the reference chain is broken (no keyframe yet)") }
                if DeviceKind.isPad, !broken, streamOn { return await padStalled(since) }
                guard broken || !streamOn else { return DebugLog.write("frame: none after the action; screen unchanged") }
                // the next IDR (~2 s) mends the stream; a snap meanwhile took 12–30 s and gave the board's old GOP
                if streamOn, await newer(than: since, timeout: 4) { return DebugLog.write("frame: stream mended by the next keyframe") }
                // a resend already under way: a snap would send the same GOP again, behind it (run 8, 2026-11-06:
                // snaps of 12-42 s while the stream replayed the GOP at 1.3 Mbps)
                if await caughtUp(since) { return DebugLog.write("frame: the board's resend caught up; no snap") }
                DebugLog.write("frame: stream stale (waiting for an IDR); snapping")
                snapped = !inStep  // a stream in step skips the snap: a still screen sends no new frame (2026-11-06:
                try await snap()   // marked stale anyway, recovery re-homed the pointer every 0.7 s for 4 minutes)
            }
        } catch {
            DebugLog.write("frame after action failed: \(error.localizedDescription)")
        }
        guard capturedAt < since else { return }
        DebugLog.write(String(format: "frame: still %.1f s older than the action", since - capturedAt))
        // a healthy stream sends nothing for a still screen: only a broken one (or a snap) proves the frame stale.
        // The snap clears `broken` but can still hand back the board's old GOP: 196 s old, a Screen Mirroring menu
        // long closed, was sent and tapped on (2026-11-06)
        if FrameMode.current == .snap || snapped || broken || frozen { staleBefore = since }
    }

    /// iPad: a healthy stream and no frame after the action is no proof the screen stayed the same. AirPlay on iPad
    /// held frames back for ~50 s (0-0.2 fps) while the pointer moved (2026-10-26), and every old frame read as
    /// "screen did NOT change". Nudge the pointer, which redraws the screen and must stream a frame, and wait a little
    /// more; if still none, the action's effect is unknown (`behind`) rather than "unchanged".
    private func padStalled(_ since: Double) async {
        let waited = now()
        DebugLog.write("frame: none 1.5 s after the action; the sender stalled, nudging the pointer")
        _ = try? await device?.send("move \(Self.stallNudge) 0")
        _ = try? await device?.send("move -\(Self.stallNudge) 0")
        if await newer(than: since, timeout: Self.stallWait) {
            return DebugLog.write(String(format: "frame: arrived %.1f s after the nudge", now() - waited))
        }
        behind = true
        DebugLog.write(String(format: "frame: still %.1f s older than the action; its effect is unknown", since - capturedAt))
    }

    /// While the board's resend goes on (hidden frames still decoding): true once a frame from after `t` shows.
    private func caughtUp(_ t: Double) async -> Bool {
        while now() - replayingAt < 2 && !Task.isCancelled {
            if await newer(than: t, timeout: 1) { return true }
        }
        return false
    }

    /// Waits until the shown frame was captured after `t`; false on timeout.
    private func newer(than t: Double, timeout: Double) async -> Bool {
        let deadline = now() + timeout
        while capturedAt < t {
            if Task.isCancelled || now() > deadline { return false }
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        return true
    }

    /// The link dropped: the board forgets `stream on`.
    func linkLost() {
        streamOn = false
        broken = true
        shownMs = nil  // a new link may be a rebooted board, its clock started over
        generation += 1  // a late decode from the old link must not make its stale image healthy again
    }
}

/// The app's side of the video every 5 s while a run goes, logged next to the board's `diag` lines (diag.h in the
/// firmware): together they tell whether frames stall on the board's shared radio (BLE HID) or after it.
///   vdiag: hid <usb|ble> via <wifi|ble>, <s> s: units N, frames N, max frame gap S s, frame age S s, seq drops N,
///          decode errors N, session lost N, fz <0|1>
/// Counts are this window's; the gap is the longest between two shown frames, or since the last one.
struct VideoDiag {
    static let interval = 5.0
    var units = 0, seqDrops = 0
    private(set) var frames = 0, decodeErrors = 0, sessionLosses = 0
    private var maxGap = 0.0, lastShown: Double?, since: Double?

    mutating func shown(at t: Double) {
        if let lastShown { maxGap = max(maxGap, t - lastShown) }
        lastShown = t
        frames += 1
    }
    mutating func decodeError() { decodeErrors += 1 }
    mutating func sessionLost() { sessionLosses += 1 }

    /// Every tick: the line once a window is over while `active`, else nil. Each window starts from zero.
    mutating func tick(at t: Double, active: Bool, hid: String, via: String, frozen: Bool) -> String? {
        guard active else { since = nil; return nil }
        guard let start = since else { restart(t); return nil }
        guard t - start >= Self.interval else { return nil }
        let age = lastShown.map { t - $0 }
        let line = String(format: "vdiag: hid %@ via %@, %.0f s: units %d, frames %d, max frame gap %.1f s, frame age %@, seq drops %d, decode errors %d, session lost %d, fz %d",
                          hid, via, t - start, units, frames, max(maxGap, age ?? t - start),
                          age.map { String(format: "%.1f s", $0) } ?? "-", seqDrops, decodeErrors, sessionLosses, frozen ? 1 : 0)
        restart(t)
        return line
    }

    private mutating func restart(_ t: Double) {
        since = t
        (units, frames, seqDrops, decodeErrors, sessionLosses, maxGap) = (0, 0, 0, 0, 0, 0)
    }
}
