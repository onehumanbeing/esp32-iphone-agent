import UIKit

/// A pointer that lands far off its target (more than `miss` device pixels) has a calibration that no longer fits:
/// the learned correction only takes small, steady misses (Pointer.maxMiss) and fixes one landing at a time. Then
/// the pointer is calibrated again from the video before the next tap (homed, found at two known distances, the
/// check point measured), pixels only, no clicks. At most once every `every` taps, so a screen where the pointer
/// can't be read well never loops on it. Pure: the pointer feeds it its misses and taps.
///
/// One far landing that two readings agreed on (`confirmed`, Pointer.measureSure) is the tracked position gone
/// wrong more often than the calibration: the pointer is re-homed (the next gesture starts from the corner) and
/// only a second far landing in a row calibrates again. 2026-11-11: one far reading cost a 5.3 s recalibration
/// that came out at ±1.2%, i.e. the old calibration had been fine.
struct Recalibration {
    /// Device pixels between a target and where the pointer was found that call for a new calibration.
    static let miss = 100.0
    /// The same as a share of the screen on either side (Pointer.maxMiss): a landing past it is not learned from,
    /// so it must count here too. 2026-11-16: a steady +65 x (0.065 of the width, ~86 px) was past maxMiss but under
    /// `miss`, neither learned nor calibrated, and every tap on that phone missed alike.
    static let fraction = 0.06
    /// Taps after one recalibration before the next may run.
    static let every = 15
    /// A recalibration that failed (pointer not found: a busy screen) is tried again this many taps later, the wait
    /// doubling after each failure in a row (3, 6, 12 ... taps), never given up: the old calibration had already missed
    /// far (Henry 2026-11-11: lost = calibrate again). It used to stop for good after 3 failures, and taps that
    /// landed far off went on tapping wrong for the rest of the run.
    static let retryAfter = 3
    private(set) var failures = 0

    private(set) var pending = false
    private(set) var taps = 0
    private(set) var last: Int?  // `taps` at the last recalibration
    private(set) var rehomed = false  // the last landing was far but confirmed: re-homed instead
    private var farSide: (right: Bool, below: Bool)?  // which way the last far landing was off its target
    private(set) var early = false  // the last recalibration came before `every` taps: the next one waits for them

    /// The pointer was found at `found` for a move to `target` (screen fractions) on a screen of `pixels`. A miss
    /// within `every` taps of the last recalibration is left to the usual correction, unless it is the second far
    /// one in a row off the same way: then the scale is wrong (the tracking speed changed since the calibration),
    /// every tap until the 15th would miss alike, and `retryAfter` taps are enough. Once: if that one did not help
    /// (a screen where the pointer can't be read well), the next waits the full `every` taps again.
    /// Returns true when the caller should re-home the pointer instead (a first confirmed far landing).
    @discardableResult
    mutating func measured(_ target: CGPoint, _ found: CGPoint, pixels: CGSize, confirmed: Bool = false) -> Bool {
        let off = hypot((found.x - target.x) * pixels.width, (found.y - target.y) * pixels.height)
        let share = max(abs(found.x - target.x), abs(found.y - target.y))
        guard Double(off) > Self.miss || Double(share) > Self.fraction else { rehomed = false; farSide = nil; return false }
        let side = (right: found.x > target.x, below: found.y > target.y)
        let sameWay = farSide.map { $0 == side } ?? false
        farSide = side
        // Past `miss` in pixels but within `fraction` of the screen: one such landing is more often the tracked
        // position than the scale (a big screen's pixels count up fast: 0.045 of a 2556 px tall one is 115 px), and a
        // calibration made mid-run on a busy screen can come out worse than the one it replaces. The caller re-homes
        // (Pointer.rehomeOff) and the next tap is aimed; the same miss again calibrates.
        if Double(share) <= Self.fraction && !sameWay {
            aimLeft = max(aimLeft, 1)
            return false
        }
        let soon = sameWay && !early
        guard last.map({ taps - $0 >= (soon ? Self.retryAfter : Self.every) }) ?? true else { return false }
        let isEarly = last.map { taps - $0 < Self.every } ?? false
        if confirmed && !rehomed {
            rehomed = true
            aimLeft = max(aimLeft, 1)  // from the corner again: the next tap is found before it presses
            return true
        }
        pending = true
        early = isEarly
        return false
    }

    /// Before a tap: true = recalibrate first (the miss is then dealt with, whatever the result).
    mutating func tap() -> Bool {
        taps += 1
        if failures > 0 && !pending, let last, taps - last >= backoff { pending = true }
        return take()
    }

    /// Taps to wait before trying again after `failures` failed recalibrations in a row.
    var backoff: Int { Self.retryAfter << min(max(failures - 1, 0), 5) }

    /// Far from the target again right after a re-home (two far landings around it): the calibration is off, not the
    /// tracked position, so calibrate again now rather than press where the pointer is known to be wrong. Only the
    /// wait after failed tries holds it (`backoff`), not the `every` taps that guard against stray single readings.
    mutating func farFromCorner() -> Bool {
        if failures > 0, let last, taps - last < backoff { return false }
        pending = true
        return take()
    }

    /// The pointer was found pinned at a screen edge (past `edge` of it) while the target sits well inside
    /// (`maxMiss` or more from that edge): the move ran into the edge and iOS stopped the pointer there, so neither the
    /// tracked position nor the scale can be trusted, and the next taps would miss alike.
    static let edge = 0.005
    static func pinned(_ target: CGPoint, _ found: CGPoint) -> Bool {
        let inside = Pointer.maxMiss
        return (found.x <= edge && target.x >= inside) || (found.x >= 1 - edge && target.x <= 1 - inside)
            || (found.y <= edge && target.y >= inside) || (found.y >= 1 - edge && target.y <= 1 - inside)
    }

    /// A landing pinned at an edge: calibrate again before the next tap, without waiting for `every` taps (only the
    /// wait after failed tries holds it, as for `farFromCorner`).
    mutating func pinnedAtEdge() {
        if failures > 0, let last, taps - last < backoff { return }
        pending = true
    }

    /// A pending recalibration, taken now (mid-aim) rather than before the next tap.
    mutating func take() -> Bool {
        guard pending else { return false }
        (pending, last, rehomed) = (false, taps, false)
        return true
    }

    /// The recalibration's result: a failure asks for another try a few taps later.
    mutating func finished(ok: Bool) { failures = ok ? 0 : failures + 1 }

    /// Taps aimed (the pointer found and corrected before the press) after a far landing or a mid-run calibration.
    /// A tap is only checked when it changed nothing, so a tap that hit the row next to its target counted as fine
    /// and every later one missed alike: these few are checked whatever the screen does.
    static let aimAfterCalibration = 2
    private(set) var aimLeft = 0
    /// The calibration a mid-run one replaced, until the new one's aimed taps landed near (`probation`).
    private(set) var previous: Data?

    /// A mid-run calibration was kept: its first taps are aimed, and the one before it is kept to go back to.
    mutating func calibratedAgain(previous: Data?) {
        aimLeft = Self.aimAfterCalibration
        self.previous = previous
    }

    /// Before a tap: whether to aim it (one of the taps after trouble).
    mutating func aimTap() -> Bool {
        guard aimLeft > 0 else { return false }
        aimLeft -= 1
        return true
    }

    /// An aimed tap after a mid-run calibration was found `far` (past Pointer.maxMiss) from its target: the old
    /// calibration to put back, else nil. Near on its last aimed tap: the new calibration stands.
    mutating func probation(far: Bool) -> Data? {
        guard let old = previous else { return nil }
        if far {
            (previous, aimLeft) = (nil, 0)
            return old
        }
        if aimLeft == 0 { previous = nil }
        return nil
    }

    /// The phone's screen in pixels (the app runs on the iPhone it controls).
    @MainActor static var pixels: CGSize {
        CGSize(width: DeviceScreen.size.width * DeviceScreen.scale, height: DeviceScreen.size.height * DeviceScreen.scale)
    }
}

extension Pointer {
    /// Calibrate again from the video, mid-run, as AutoCalibrator's fallback does but without its board (the run's
    /// app stays in front) and without the vision model (slow). A failed or poor result puts the old one back; the
    /// pointer is re-homed either way, so the next tap starts from the corner.
    func recalibrate() async throws {
        // The absolute mouse has nothing to calibrate (AutoCalibrator.run): it would overwrite the relative mouse's.
        guard !absolute, let before = snapshot(), screen?.live == true, FrameMode.current == .stream else { return }
        let model = locate
        locate = nil
        defer { locate = model }
        log("pointer: landed far from the target; calibrating again")
        StepReport.shared.recalibrated()
        do {
            guard try await startCalibration(), let error = try await verify(), error <= AutoCalibrator.rejectAbove else {
                recalibration.finished(ok: false)
                log("pointer: calibration again failed; the previous one stays, trying again in \(recalibration.backoff) taps")
                return restore(before)
            }
            recalibration.finished(ok: true)
            recalibration.calibratedAgain(previous: before)
            log(String(format: "pointer: calibrated again, ±%.1f%%; the next %d taps are aimed", error * 100,
                       Recalibration.aimAfterCalibration))
        } catch {
            restore(before)
            throw error
        }
    }
}
