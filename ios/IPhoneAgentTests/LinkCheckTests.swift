import XCTest
@testable import IPhoneAgent

/// Rounds that change nothing check the link before the model acts again; a pointer far off target calibrates again.
@MainActor final class LinkCheckTests: XCTestCase {
    /// These tests check the iPhone's moves; the iPad's own tests set DeviceKind.isPad themselves (CI runs both).
    private static var wasPad = false
    override func setUp() {
        super.setUp()
        Self.wasPad = DeviceKind.isPad
        DeviceKind.isPad = false
    }
    override func tearDown() {
        DeviceKind.isPad = Self.wasPad
        super.tearDown()
    }

    /// A screen that still counts as live but whose fresh frame never comes (nil: can't tell).
    private final class StillScreen: ScreenSource {
        var live = true
        var frame: Data? = AgentTests.jpeg()
        var updated = 0.0, capturedAt = 0.0, aspect = 0.46
        var fresh: Bool?
        var answers: [Bool?] = []  // first answers, before `fresh`
        var checks = 0
        func freshFrame() async -> Bool? { checks += 1; return answers.isEmpty ? fresh : answers.removeFirst() }
    }

    private final class SilentBoard: HIDDevice {
        var links = 1, connected = true
        func send(_ command: String) async throws -> String { throw BoardTimeout(command: command, seconds: 8) }
        func waitConnected(_ timeout: TimeInterval) async -> Bool { true }
    }

    func testDueEveryFewUnchangedRounds() {
        XCTAssertEqual((0...7).filter(LinkCheck.due), [LinkCheck.rounds, 2 * LinkCheck.rounds])
    }

    func testABoardThatDoesNotAnswerOrNoFreshFrameFailsTheCheck() async {
        let screen = StillScreen()
        let ok = await LinkCheck.check(FakeDevice(), screen)
        XCTAssertNil(ok, "a screen that can't tell passes")
        let silent = await LinkCheck.check(SilentBoard(), screen)
        XCTAssertEqual(silent, .board)
        screen.fresh = false
        let frozen = await LinkCheck.check(FakeDevice(), screen)
        XCTAssertEqual(frozen, .frames)
        screen.live = false
        let lost = await LinkCheck.check(FakeDevice(), screen)
        XCTAssertNil(lost, "a known loss is the recovery's")
    }

    func testAStillScreenThatSendsNothingIsNudgedOnceBeforeItCountsAsFrozen() async {
        let screen = StillScreen(), board = FakeDevice()
        screen.answers = [false, true]  // no frame, then one after the pointer moved
        let woke = await LinkCheck.check(board, screen)
        XCTAssertNil(woke, "a frame after the nudge: mirroring works")
        XCTAssertEqual(board.sent, ["ping"] + LinkCheck.nudge)
        XCTAssertEqual(screen.checks, 2)
        let quiet = FakeDevice()
        screen.answers = [true]
        _ = await LinkCheck.check(quiet, screen)
        XCTAssertEqual(quiet.sent, ["ping"], "a frame at once: no nudge")
        screen.answers = [false, false]
        let frozen = await LinkCheck.check(FakeDevice(), screen)
        XCTAssertEqual(frozen, .frames, "still nothing after the nudge")
        screen.answers = [false]
        let silent = await LinkCheck.check(SilentBoard(), screen)
        XCTAssertEqual(silent, .board)
    }

    private func run(fresh: Bool?, maxStalls: Int = 12) async -> (AgentLoop, StillScreen, FakeGestures) {
        let model = SystemRecorder { n in "THINK: try\nDO: tap \(100 + 50 * (n % 16)) 500" }  // the screen never changes
        let screen = StillScreen(), phone = FakeGestures()
        phone.landed = CGPoint(x: 0.5, y: 0.5)  // the pointer found after each tap: `checks` counts link checks only
        screen.fresh = fresh
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil, maxStalls: maxStalls)
        agent.onHelp = { _ in .stop }
        await agent.run()
        return (agent, screen, phone)
    }

    /// Attended: a failed check waits in Recovery for a fresh frame (its banner and ask) and ends the run only when
    /// none comes within the limit, as a frames loss, never at once.
    func testAFrozenLinkWaitsForAFrameAndEndsOnlyWhenNoneComes() async {
        let model = SystemRecorder { n in "THINK: try\nDO: tap \(100 + 50 * (n % 16)) 500" }
        let screen = StillScreen(), phone = FakeGestures()
        phone.landed = CGPoint(x: 0.5, y: 0.5)  // the pointer found after each tap: `checks` counts link checks only
        screen.fresh = false
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil, maxStalls: 12)
        agent.recoveryLimit = 0.3
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: 0) }  // no frame since the loss
        var stages: [Recovery.Part?] = []
        agent.onRecover = { stages.append($0?.part) }
        agent.onHelp = { _ in .stop }
        await agent.run()
        let reason = agent.steps.last?["reason"]?.str ?? ""
        XCTAssertNotEqual(reason, LinkCheck.reason)
        XCTAssertTrue(Recovery.matches(reason, .frames), reason)
        XCTAssertEqual(agent.steps.filter { $0["action"]?.str == "tap" }.count, LinkCheck.rounds)
        XCTAssertEqual(stages.first, .frames, "the user sees it wait for the screen")
        XCTAssertEqual(screen.checks, 2, "once, and once more after the nudge")
        XCTAssertEqual(phone.probes, 1, "the pointer check looks after one round; with no fresh frame it can't tell and never stops the run")
        let end = RunEnd(steps: agent.steps, moves: 3, calls: 3, firmware: nil)
        XCTAssertEqual(end.reason, .blindMirroring)
    }

    /// Attended: the frame comes back during that wait (mirroring restarted, Bluetooth back): the run goes on.
    func testAFrozenLinkWhoseFrameComesBackGoesOn() async {
        var restores = 0, frameAt = 0.0
        let model = SystemRecorder { n in restores > 0 ? "THINK: there\nDO: done ok" : "THINK: try\nDO: tap \(100 + 50 * (n % 16)) 500" }
        let screen = StillScreen()
        screen.fresh = false
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: model, trace: nil, maxStalls: 12)
        agent.recoveryLimit = 5
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: frameAt) }
        agent.onRecover = { stage in if stage != nil { frameAt = now() + 0.05 } }  // the user restarts mirroring
        agent.restore = { restores += 1; screen.fresh = true }
        agent.onHelp = { _ in .stop }
        await agent.run()
        XCTAssertEqual(restores, 1)
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
    }

    func testAWorkingLinkLeavesTheRunAsBefore() async {
        let (agent, screen, _) = await run(fresh: true, maxStalls: 7)
        XCTAssertEqual(agent.steps.last?["action"]?.str, "stopped")
        XCTAssertEqual(agent.steps.filter { $0["action"]?.str == "tap" }.count, 7)
        XCTAssertEqual(screen.checks, 2, "after 3 and 6 unchanged rounds")
    }

    // MARK: recalibration

    func testAFarMissRecalibratesBeforeTheNextTapAtMostOnceInAWhile() {
        let pixels = CGSize(width: 1170, height: 2532), target = CGPoint(x: 0.5, y: 0.5)
        var r = Recalibration()
        r.measured(target, CGPoint(x: 0.55, y: 0.52), pixels: pixels)  // ~81 px: the usual correction
        XCTAssertFalse(r.tap())
        r.measured(target, CGPoint(x: 0.5, y: 0.545), pixels: pixels)  // ~114 px, under `fraction`: once is not enough
        XCTAssertFalse(r.tap())
        XCTAssertEqual(r.aimLeft, 1, "the next tap is aimed instead")
        r.measured(target, CGPoint(x: 0.5, y: 0.545), pixels: pixels)  // the same miss again: the scale
        XCTAssertTrue(r.tap())
        XCTAssertFalse(r.tap(), "once per miss")
        // far the same way again and again (a screen where the pointer reads wrong): one early recalibration after
        // `retryAfter` taps, then none until `every` taps have passed
        var early = 0
        while r.taps - (r.last ?? 0) < Recalibration.every {
            r.measured(target, CGPoint(x: 0.9, y: 0.9), pixels: pixels)
            if r.tap() { early += 1 }
        }
        XCTAssertEqual(early, 1, "one early recalibration, not one every \(Recalibration.retryAfter) taps")
        r.measured(target, CGPoint(x: 0.9, y: 0.9), pixels: pixels)
        XCTAssertTrue(r.tap())
    }

    /// A big screen counts pixels fast: 45 units of 1000 on a 2556 px tall one is 115 px, past `miss`, while a
    /// mid-run calibration on a busy list can come out worse than the old one. One such miss re-homes and aims the
    /// next tap; only the same miss again calibrates.
    func testOneMiddlingMissOnABigScreenAimsTheNextTapInsteadOfCalibrating() {
        let pixels = CGSize(width: 1179, height: 2556), target = CGPoint(x: 0.5, y: 0.6)
        var r = Recalibration()
        XCTAssertFalse(r.measured(target, CGPoint(x: 0.5, y: 0.555), pixels: pixels))
        XCTAssertFalse(r.pending)
        XCTAssertTrue(r.aimTap())
        XCTAssertFalse(r.aimTap(), "one tap only")
        r.measured(target, CGPoint(x: 0.5, y: 0.595), pixels: pixels)  // near: the trouble is over
        r.measured(target, CGPoint(x: 0.5, y: 0.555), pixels: pixels)
        XCTAssertFalse(r.pending, "not the same way twice in a row: a near landing came between")
        r.measured(target, CGPoint(x: 0.5, y: 0.556), pixels: pixels)
        XCTAssertTrue(r.pending, "the same way twice: calibrate")
    }

    /// A mid-run calibration's first taps are aimed; the first one that lands far puts the old calibration back.
    func testAMidRunCalibrationIsUndoneWhenItsFirstAimedTapLandsFar() {
        let old = Data("old".utf8)
        var r = Recalibration()
        r.calibratedAgain(previous: old)
        XCTAssertTrue(r.aimTap())
        XCTAssertEqual(r.probation(far: true), old)
        XCTAssertNil(r.previous)
        XCTAssertFalse(r.aimTap(), "undone: no more aimed taps for it")

        var good = Recalibration()
        good.calibratedAgain(previous: old)
        XCTAssertTrue(good.aimTap())
        XCTAssertNil(good.probation(far: false))
        XCTAssertNotNil(good.previous, "one more aimed tap to go")
        XCTAssertTrue(good.aimTap())
        XCTAssertNil(good.probation(far: false))
        XCTAssertNil(good.previous, "two near landings: the new calibration stands")
        XCTAssertNil(good.probation(far: true), "nothing to undo any more")
        XCTAssertFalse(good.aimTap())
    }

    /// A first confirmed far landing re-homes, and the tap after it is aimed.
    func testAConfirmedFarLandingAimsTheNextTap() {
        var r = Recalibration()
        XCTAssertTrue(r.measured(CGPoint(x: 0.11, y: 0.33), CGPoint(x: 0.09, y: 0.12), pixels: CGSize(width: 1179, height: 2556),
                                 confirmed: true))
        XCTAssertTrue(r.aimTap())
    }

    /// 2026-11-16: a steady +65 x (0.065 of the width, ~86 px on 1320) was past Pointer.maxMiss, so never learned,
    /// and under `miss`, so never calibrated. A share past maxMiss on either side counts as far now.
    func testAFarShareOfTheWidthCountsEvenUnderTheMissInPixels() {
        let pixels = CGSize(width: 1320, height: 2868), target = CGPoint(x: 0.3, y: 0.5), found = CGPoint(x: 0.365, y: 0.5)
        var r = Recalibration()
        XCTAssertTrue(r.measured(target, found, pixels: pixels, confirmed: true), "first confirmed far: re-home")
        XCTAssertFalse(r.measured(target, found, pixels: pixels, confirmed: true))
        XCTAssertTrue(r.take(), "second far the same: calibrate now")
        XCTAssertFalse(r.take(), "once")
        var near = Recalibration()
        near.measured(target, CGPoint(x: 0.35, y: 0.5), pixels: pixels)  // 0.05: the usual correction
        XCTAssertFalse(near.take())
    }

    func testAFailedRecalibrationKeepsThePreviousOneAndRehomes() async throws {
        let device = FakeDevice(), screen = FakeScreen()
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".json")
        defer { try? FileManager.default.removeItem(at: file) }
        let pointer = Pointer(device: device, calibrationFile: file, screen: screen)
        pointer.finishCalibration(x: 0.5, y: 0.25)
        let span = pointer.span
        pointer.recalibration.measured(CGPoint(x: 0.5, y: 0.5), CGPoint(x: 0.9, y: 0.9), pixels: CGSize(width: 1170, height: 2532))
        try await pointer.tap(0.5, 0.5)
        XCTAssertEqual(device.sent.first, "home", "calibration starts from the corner")
        XCTAssertEqual(pointer.span, span, "the pointer is never seen on this screen: the old calibration stays")
        XCTAssertEqual(device.sent.last, "click")
    }
}
