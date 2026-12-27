import XCTest
@testable import IPhoneAgent

/// The board acknowledges gestures but the iPhone takes no pointer from it: found early, the run asks with what to check.
@MainActor final class TouchCheckTests: XCTestCase {
    private func step(_ action: String, changed: Bool, landed: Int? = nil) -> JObject {
        var s: JObject = ["action": .str(action), "changed": .bool(changed), "x": .num(500), "y": .num(500)]
        if let landed { s["landed"] = .arr([.int(landed), .int(500)]) }
        return s
    }

    func testPointerRoundsThatChangeNothingAskForOneProbe() {
        var check = TouchCheck()
        XCTAssertEqual(check.note(step("key", changed: false), big: false), .wait, "keys go through the keyboard, not the pointer")
        XCTAssertEqual(check.note(step("type", changed: true), big: true), .wait, "a keyboard change says nothing about the pointer")
        XCTAssertEqual(check.note(step("tap", changed: false), big: false), .probe, "the first pointer step that changes nothing looks")
        XCTAssertTrue(check.probed(false))
        XCTAssertFalse(check.armed)
        XCTAssertEqual(check.note(step("tap", changed: false), big: false), .wait, "one verdict per run")
    }

    func testAnySignThePointerWorksDisarmsIt() {
        var changed = TouchCheck()
        _ = changed.note(step("tap", changed: false), big: false)
        _ = changed.note(step("tap", changed: true), big: true)
        XCTAssertFalse(changed.armed)
        var landed = TouchCheck()
        _ = landed.note(step("tap", changed: false, landed: 530), big: false)
        XCTAssertFalse(landed.armed, "the landing check saw the pointer on the target")
        var unsure = TouchCheck()
        XCTAssertFalse(unsure.probed(nil), "a probe that could not tell never stops the run")
        XCTAssertFalse(unsure.probed(true))
    }

    func testAPageThatChangedByTheEndOfTheProbeIsNoFail() {
        var check = TouchCheck()
        XCTAssertEqual(check.note(step("tap", changed: false), big: false), .probe)
        XCTAssertFalse(check.probed(false, changedLate: true), "Notes' new note drew late and hid the pointer (#1447)")
        XCTAssertTrue(check.works)
        XCTAssertFalse(check.armed)
    }

    func testASmallChangeOrAFarReadingIsNoSignThePointerWorks() {
        var small = TouchCheck()
        XCTAssertEqual(small.note(step("tap", changed: true), big: false), .probe, "e.g. a clock ticking")
        var far = TouchCheck()
        XCTAssertEqual(far.note(step("tap", changed: false, landed: 900), big: false), .probe,
                       "a reading far off the target may be something else on screen")
    }

    /// A tap that changed the screen a little where the probe could not find the pointer (on the iPhone X, a Calculator
    /// key: the display changed, the gray pointer on the dark key was not found) is no fail by itself: one more pointer
    /// round decides. A second small change: taps land. A round that changes nothing then probes and judges as before.
    func testASmallChangeGetsASecondLookBeforeAFail() {
        var keys = TouchCheck()
        XCTAssertEqual(keys.note(step("tap", changed: true), big: false), .probe)
        XCTAssertFalse(keys.probed(false), "no fail on the first look")
        XCTAssertTrue(keys.armed)
        XCTAssertEqual(keys.note(step("tap", changed: true), big: false), .wait, "the next key changed the screen too")
        XCTAssertFalse(keys.armed)

        var clock = TouchCheck()  // something moving by itself, then taps that change nothing: still found
        _ = clock.note(step("tap", changed: true), big: false)
        XCTAssertFalse(clock.probed(false))
        XCTAssertEqual(clock.note(step("tap", changed: false), big: false), .probe)
        XCTAssertTrue(clock.probed(false), "a round that changed nothing and no pointer: the fail")

        var none = TouchCheck()  // a tap that changed nothing at all fails on the first look, as before
        _ = none.note(step("tap", changed: false), big: false)
        XCTAssertTrue(none.probed(false))
    }

    func testAChangeAtTheTapsTargetIsNoFail() {
        var check = TouchCheck()
        _ = check.note(step("tap", changed: false), big: false)
        XCTAssertFalse(check.probed(false, atTarget: true))
        XCTAssertTrue(check.works)
        XCTAssertFalse(check.armed)
    }

    /// What PointerProof takes as evidence (the absolute mouse has no other): a big change after a pointer round, the
    /// pointer seen on the target, or the probe finding it. Not a small change, a probe that could not tell or a miss.
    func testThePointerWorksOnlyOnASign() {
        var big = TouchCheck()
        _ = big.note(step("tap", changed: true), big: true)
        XCTAssertTrue(big.works)
        var landed = TouchCheck()
        _ = landed.note(step("tap", changed: false, landed: 530), big: false)
        XCTAssertTrue(landed.works)
        var keys = TouchCheck()
        _ = keys.note(step("type", changed: true), big: true)
        XCTAssertFalse(keys.works, "the keyboard says nothing about the pointer")
        for seen: Bool? in [true, false, nil] {
            var probed = TouchCheck()
            XCTAssertEqual(probed.note(step("tap", changed: true), big: false), .probe)
            XCTAssertFalse(probed.works, "a small change is no sign")
            _ = probed.probed(seen)
            XCTAssertEqual(probed.works, seen == true)
            XCTAssertEqual(probed.secondLook, seen == false, "a small change gets one more pointer round before a verdict")
        }
    }

    /// The run tells the app once when the touch check saw the pointer work; never when it could not tell.
    func testTheRunReportsAWorkingPointerOnce() async {
        var told = 0
        _ = await run(visible: true, maxStalls: 4, onPointerWorks: { told += 1 })
        XCTAssertEqual(told, 1)
        told = 0
        _ = await run(visible: nil, maxStalls: 4, onPointerWorks: { told += 1 })
        XCTAssertEqual(told, 0, "could not tell: no evidence")
    }

    /// A probe that did not find the pointer, or could not tell (the absolute mouse always), is the app's sign
    /// that the absolute pointer may not be showing (AutoCalibrator.pointerNotSeen); a found pointer is not.
    func testTheRunReportsAPointerItCouldNotFind() async {
        var unproven = 0
        let (agent, _, _) = await run(visible: nil, maxStalls: 4, onPointerUnproven: { unproven += 1 })
        XCTAssertEqual(unproven, 1, "one probe per run")
        XCTAssertFalse(agent.touchCheck.works)
        unproven = 0
        _ = await run(visible: true, maxStalls: 4, onPointerUnproven: { unproven += 1 })
        XCTAssertEqual(unproven, 0)
    }

    private func run(visible: Bool?, maxStalls: Int = 12, answers: [AgentLoop.HelpChoice] = [.stop],
                     onPointerWorks: (() -> Void)? = nil, onPointerUnproven: (() -> Void)? = nil)
        async -> (agent: AgentLoop, phone: FakeGestures, asked: [String]) {
        // the fake screen never changes; taps move around, so NoProgress (one spot again and again) stays out of it
        let model = SystemRecorder { n in "THINK: try\nDO: tap \(100 + 50 * (n % 16)) 500" }
        let screen = FakeScreen(), phone = FakeGestures()
        screen.frame = AgentTests.jpeg()
        phone.pointerVisible = visible
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil, maxStalls: maxStalls)
        agent.onPointerWorks = onPointerWorks
        agent.onPointerUnproven = onPointerUnproven
        var asked: [String] = [], answers = answers
        agent.onHelp = { reason in asked.append(reason); return answers.isEmpty ? .stop : answers.removeFirst() }
        await agent.run()
        return (agent, phone, asked)
    }

    func testTapsThatNeverReachTheIPhoneStopEarlyWithWhatToCheck() async {
        let (agent, phone, asked) = await run(visible: false)
        XCTAssertEqual(asked, [TouchCheck.reason])
        XCTAssertEqual(agent.steps.filter { $0["action"]?.str == "tap" }.count, TouchCheck.rounds)
        XCTAssertEqual(phone.probes, 1)
    }

    func testAVisiblePointerLeavesTheRunToTheStallLimit() async {
        let (agent, phone, asked) = await run(visible: true, maxStalls: 5)
        XCTAssertEqual(asked, ["\(AgentLoop.stallReason) in 5 steps"])
        XCTAssertEqual(agent.steps.filter { $0["action"]?.str == "tap" }.count, 5)
        XCTAssertEqual(phone.probes, 1, "probed once, then disarmed")
    }

    func testAPhoneThatCannotSeeThePointerIsNeverStoppedForIt() async {
        let (_, phone, asked) = await run(visible: nil, maxStalls: 4)
        XCTAssertEqual(asked, ["\(AgentLoop.stallReason) in 4 steps"])
        XCTAssertEqual(phone.probes, 1)
    }

    /// One diagnosis per run: after Keep Going the user's call stands (desktop-de / Henry 2026-11-29).
    func testAfterKeepGoingTheCheckDoesNotStopTheRunAgain() async {
        let (_, phone, asked) = await run(visible: false, answers: [.resume, .stop])
        XCTAssertEqual(asked.first, TouchCheck.reason)
        XCTAssertEqual(asked.filter { $0 == TouchCheck.reason }.count, 1)
        XCTAssertEqual(phone.probes, 1)
    }

    func testTheFreeLineReportsItAsAStall() {
        let end = RunEnd(steps: [["action": .str("fail"), "reason": .str(TouchCheck.reason)]], moves: 3, calls: 3, firmware: nil)
        XCTAssertEqual(end.reason, .stall, "the gateway only takes its own list of reasons")
    }

    /// The cause: what the board reports first (USB input with no host = a power bank; Bluetooth input iOS hasn't
    /// connected), then AssistiveTouch off, then another paired device (#199). Unknown AssistiveTouch (the app in the
    /// background) never claims it is off.
    func testCauseFollowsTheBoardThenAssistiveTouch() {
        func status(hidm: String?, usb: String? = "ok", hid: String? = "ok") -> BoardStatus {
            var s = BoardStatus(); s.hidm = hidm; s.usb = usb; s.hid = hid; return s
        }
        let ble = status(hidm: "ble"), usb = status(hidm: "usb", hid: nil)
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: true, status: status(hidm: "usb", usb: "off", hid: nil)), .usbNotOnPhone)
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: false, status: status(hidm: "usb", usb: "off", hid: nil)), .usbNotOnPhone,
                       "the board's own report comes first")
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: true, status: status(hidm: "ble", hid: "off")), .bluetoothNotPaired)
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: true, status: status(hidm: nil, usb: nil, hid: "off")), .bluetoothNotPaired,
                       "a Bluetooth-only board")
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: true, status: status(hidm: "ble", usb: "off")), .otherHost,
                       "USB off means nothing while the input is Bluetooth")
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: false, status: ble), .otherHost,
                       "UIAccessibility's false is never trusted: it says off with AssistiveTouch on (iOS 27)")
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: true, status: ble), .otherHost)
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: nil, status: ble), .otherHost)
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: true, status: usb), .usb)
        XCTAssertEqual(TouchCheck.cause(assistiveTouch: true, status: nil), .usb)
        XCTAssertTrue(TouchCheck.Cause.bluetoothNotPaired.pairs)
        XCTAssertFalse(TouchCheck.Cause.usbNotOnPhone.pairs)
        XCTAssertEqual([TouchCheck.Cause.usbNotOnPhone, .bluetoothNotPaired, .assistiveTouchOff, .otherHost, .usb].filter(\.guess),
                       [.otherHost, .usb], "only a cause nothing reports asks the user if they see the pointer")
        XCTAssertEqual(TouchCheck.diagnosis(assistiveTouch: false, status: ble), TouchCheck.otherHostAdvice)
        XCTAssertEqual(TouchCheck.diagnosis(assistiveTouch: true, status: usb), TouchCheck.advice)
    }

    /// PointerProof: green on a find, red only with fresh frames and mirroring live, can't tell otherwise.
    func testPointerProofIsRedOnlyWhenSure() {
        XCTAssertEqual(PointerProof.judge(found: true, freshFrames: false, mirroring: true, absolute: false), .seen)
        XCTAssertEqual(PointerProof.judge(found: false, freshFrames: true, mirroring: true, absolute: false), .unseen)
        XCTAssertNil(PointerProof.judge(found: false, freshFrames: false, mirroring: true, absolute: false), "no new frame")
        XCTAssertNil(PointerProof.judge(found: false, freshFrames: true, mirroring: false, absolute: false), "mirroring off")
        XCTAssertNil(PointerProof.judge(found: false, freshFrames: true, mirroring: true, absolute: true), "iPad absolute")
    }

    /// A verdict holds for its link only; a look that can't tell keeps it; only "unseen" holds a run back.
    func testPointerProofPerLink() {
        var proof = PointerProof()
        XCTAssertNil(proof.verdict(on: 1))
        XCTAssertFalse(proof.blocks(on: 1), "nothing known never blocks")
        proof.record(.unseen, link: 1)
        XCTAssertTrue(proof.blocks(on: 1))
        XCTAssertFalse(proof.blocks(on: 2), "a new link (reconnected, re-paired) starts unknown")
        proof.record(nil, link: 1)
        XCTAssertTrue(proof.blocks(on: 1), "can't tell keeps what was known")
        proof.record(.seen, link: 1)
        XCTAssertFalse(proof.blocks(on: 1))
        XCTAssertEqual(proof.verdict(on: 1), .seen)
    }
}
