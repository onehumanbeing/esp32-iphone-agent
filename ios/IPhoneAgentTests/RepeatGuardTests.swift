import XCTest
import ImageIO
@testable import IPhoneAgent

/// The same gesture right after it left the screen unchanged: held back once, the model asked again in the round.
@MainActor final class RepeatGuardTests: XCTestCase {
    private func tap(_ x: Double, _ y: Double, changed: Bool? = nil) -> JObject {
        var s: JObject = ["action": .str("tap"), "x": .num(x), "y": .num(y)]
        if let changed { s["changed"] = .bool(changed) }
        return s
    }

    /// One round after `before`, the model answering `replies` in turn.
    private func round(after before: [JObject], _ replies: [String], afterPause: Bool = false)
        async throws -> (AgentLoop, FakeGestures, FakeModel, [ModelCall], [Bool]) {
        let screen = FakeScreen(), phone = FakeGestures()
        screen.frame = AgentTests.jpeg()  // never changes
        var held: [Bool] = []
        JevGate.hold = false
        let model = FakeModel { held.append(JevGate.hold); return replies[min($0, replies.count) - 1] }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        var calls: [ModelCall] = []
        agent.onModelCall = { calls.append($0) }
        agent.steps = before
        agent.roundDroppedByPause = afterPause
        _ = try await agent.step()
        return (agent, phone, model, calls, held)
    }

    private func blocked(_ agent: AgentLoop) -> [JObject] {
        agent.steps.filter { $0["action"]?.str == RepeatGuard.action }
    }

    func testTheSameTapAfterAnUnchangedScreenIsNotSentAndTheModelIsAskedAgain() async throws {
        let (agent, phone, model, calls, held) = try await round(
            after: [tap(500, 500, changed: false)], ["THINK: again\nDO: tap 510 490", "THINK: other\nDO: back"])
        XCTAssertEqual(phone.calls, ["back", "tap"],  // back on a screen that stays put also taps the top-left arrow
                       "the repeat was never sent")
        XCTAssertEqual(blocked(agent).count, 1)
        XCTAssertEqual(blocked(agent).first?["reason"]?.str, RepeatGuard.reason("tap"))
        XCTAssertEqual(model.prompts.count, 2)
        XCTAssertTrue(model.prompts[1].contains("Not done: the same tap just left the screen unchanged"))
        XCTAssertEqual(calls.count, 2, "the second look is a model call like any other")
        XCTAssertTrue(calls.allSatisfy { $0.reply != nil })
        XCTAssertEqual(held, [false, true], "the second look goes to the user's model, not Jev")
    }

    func testNotHeldBackAfterAChangedScreenOrForAnotherTarget() async throws {
        for (before, reply) in [(tap(500, 500, changed: true), "DO: tap 500 500"),
                                (tap(500, 500, changed: false), "DO: tap 560 500")] {
            let (agent, phone, model, _, _) = try await round(after: [before], ["THINK: t\n" + reply])
            XCTAssertEqual(phone.calls.first, "tap")
            XCTAssertEqual(model.prompts.count, 1)
            XCTAssertTrue(blocked(agent).isEmpty)
        }
    }

    func testTheSameAnswerAgainIsSent() async throws {
        let (agent, phone, model, _, _) = try await round(
            after: [tap(500, 500, changed: false)], ["THINK: a\nDO: tap 500 500", "THINK: b\nDO: tap 500 500"])
        XCTAssertEqual(model.prompts.count, 3, "asked again, then once more plainly (#166), never more")
        XCTAssertEqual(blocked(agent).count, 2)
        XCTAssertEqual(phone.calls.first, "tap")
        XCTAssertEqual(agent.steps.last?["action"]?.str, "tap")
        XCTAssertEqual(agent.steps.last?["changed"], .bool(false), "the stall count sees it as before")
    }

    func testNotHeldBackRightAfterAPausedRound() async throws {
        let (agent, phone, model, _, _) = try await round(
            after: [tap(500, 500, changed: false)], ["DO: tap 500 500"], afterPause: true)
        XCTAssertEqual(model.prompts.count, 1, "the person may have changed the screen while paused")
        XCTAssertEqual(phone.calls.first, "tap")
        XCTAssertTrue(blocked(agent).isEmpty)
        XCTAssertFalse(agent.roundDroppedByPause)
    }

    func testOnlyGesturesAreHeldBack() {
        let still: (String) -> JObject = { ["action": .str($0), "changed": .bool(false)] }
        for name in ["wait", "done", "fail", "note", "home"] {
            XCTAssertNil(RepeatGuard.repeated([["action": .str(name)]], after: [still(name)]), name)
        }
        XCTAssertNotNil(RepeatGuard.repeated([["action": .str("back")]], after: [still("back")]))
        let type: (String) -> JObject = { ["action": .str("type"), "text": .str($0)] }
        XCTAssertNil(RepeatGuard.repeated([type("b")], after: [type("a").merging(["changed": .bool(false)])]))
        // several actions: the new round's first gesture against the previous round's last step
        let note: JObject = ["action": .str("note"), "text": .str("x")]
        XCTAssertNotNil(RepeatGuard.repeated([note, tap(500, 500), tap(100, 100)],
                                             after: [tap(100, 100), tap(500, 500, changed: false)]))
        XCTAssertNil(RepeatGuard.repeated([tap(100, 100)], after: [tap(100, 100), tap(500, 500, changed: false)]))
        // something in between (help, a takeover, a reconnect): the screen may be new
        XCTAssertNil(RepeatGuard.repeated([tap(500, 500)], after: [tap(500, 500, changed: false), ["action": .str("takeover")]]))
        XCTAssertNotNil(RepeatGuard.repeated([tap(500, 500)], after: [tap(500, 500, changed: false), ["action": .str("plan"), "plan": .str("1. x")]]))
    }

    func testAHeldBackActionIsNoMoveForNoProgress() async {
        let frameLagAfter = FrameLag.after
        FrameLag.after = .max  // frames never come here on purpose: this tests the guard behind FrameLag
        defer { FrameLag.after = frameLagAfter }
        let screen = FakeScreen(), phone = FakeGestures()
        screen.frame = AgentTests.jpeg()
        screen.updated = 1  // no frame after any action: an unknown result, which StillRepeat never counts
        phone.pointerVisible = true
        let model = FakeModel { _ in "THINK: try\nDO: tap 500 500" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        var asked: [String] = []
        agent.onHelp = { asked.append($0); return .stop }
        await agent.run()
        XCTAssertEqual(asked, [NoProgress.reason], "NoProgress still asks after the same repeats")
        XCTAssertEqual(agent.steps.filter { $0["action"]?.str == "tap" }.count, NoProgress.limit + 1)
        XCTAssertEqual(blocked(agent).count, 2 * NoProgress.limit, "twice in each round after the first (#166)")
        XCTAssertEqual(model.prompts.count, 1 + 3 * NoProgress.limit)
        XCTAssertTrue(StepText.notMoves.contains(RepeatGuard.action))
    }

    func testTheSameTextTypedAgainAfterItWasCommittedIsHeldBackOnce() {
        let enter0: JObject = ["action": .str("key"), "combo": .str("enter"), "changed": .bool(true)]
        let type: JObject = ["action": .str("type"), "text": .str("买牛奶")]
        let done = tap(903, 98, changed: true)
        // + / type / Done, then + and the same text again (2026-11-26: three reminders)
        let steps = [tap(863, 937, changed: true), type, done, tap(863, 937, changed: true)]
        XCTAssertNotNil(RetypeGuard.repeated([type], after: steps), "the same text after its commit")
        XCTAssertNil(RetypeGuard.repeated([["action": .str("type"), "text": .str("买面包")]], after: steps), "other text")
        XCTAssertNil(RetypeGuard.repeated([type], after: [tap(863, 937, changed: true), type]), "not committed yet")
        XCTAssertNil(RetypeGuard.repeated([type], after: [type, tap(903, 98, changed: false)]), "the commit changed nothing")
        let asked = steps + [["action": .str(RepeatGuard.action), "reason": .str(RetypeGuard.reason("买牛奶"))]]
        XCTAssertNil(RetypeGuard.repeated([type], after: asked), "its second answer stands")
        let write: JObject = ["action": .str("write")]
        XCTAssertNil(RetypeGuard.repeated([type], after: asked + [write]), "a notebook step in between does not re-arm it")
        let clear: JObject = ["action": .str("clear")]
        XCTAssertNil(RetypeGuard.repeated([type], after: [type, clear, enter0, tap(89, 80, changed: true)]),
                     "a clear took the text out: typing it again puts it back")
        let enter: JObject = ["action": .str("key"), "combo": .str("enter"), "changed": .bool(true)]
        XCTAssertNotNil(RetypeGuard.repeated([type], after: [type, enter]), "Return committed it")
        var refused = enter
        refused["result"] = .str("not sent: the field holds only part of the text (not typed: \"买牛奶\").")
        XCTAssertNil(RetypeGuard.repeated([type], after: [type, refused]), "a Return the app did not send")
    }

    func testATapOnTheConfirmedStepsSpotIsHeldBackOnce() {
        let confirmed: JObject = ["action": .str("confirmed"), "reason": .str("add to cart")]
        let steps = [tap(500, 900, changed: true), confirmed, tap(500, 938, changed: true)]
        XCTAssertNotNil(CommitGuard.repeated([tap(505, 930)], after: steps), "the same button again")
        XCTAssertNil(CommitGuard.repeated([tap(500, 600)], after: steps), "another target")
        XCTAssertNil(CommitGuard.repeated([tap(500, 938)], after: [tap(500, 938, changed: true)]), "nothing confirmed")
        XCTAssertNil(CommitGuard.repeated([tap(500, 938)], after: [confirmed]), "the commit itself")
        let asked = steps + [["action": .str(RepeatGuard.action), "reason": .str(CommitGuard.reason)]]
        XCTAssertNil(CommitGuard.repeated([tap(500, 938)], after: asked), "its second answer stands")
        let nextRow = steps + [["action": .str("swipe"), "x1": .num(800), "y1": .num(400), "x2": .num(200), "y2": .num(400)]]
        XCTAssertNil(CommitGuard.repeated([tap(500, 938)], after: nextRow), "a bulk delete: another gesture came between")
    }

    func testAConfirmationStaysInThePromptAfterItScrollsOut() {
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        agent.steps = [["action": .str("confirmed"), "reason": .str("the user said yes, do it now: delete 20 orders")]]
            + (0..<9).map { tap(500, Double(100 + $0 * 50), changed: true) }
        XCTAssertTrue(agent.actorUserPrompt().contains("The user confirmed earlier (still holds):\n- the user said yes, do it now: delete 20 orders"))
        agent.steps = Array(agent.steps.prefix(3))
        XCTAssertFalse(agent.actorUserPrompt().contains("confirmed earlier"), "still in the recent actions")
    }

    func testTheSameAnswerAfterTheHoldIsAskedOnceMoreThenSent() async throws {
        let (agent, phone, model, _, _) = try await round(after: [tap(500, 500, changed: false)],
            ["THINK: a\nDO: tap 500 500", "THINK: b\nDO: tap 505 500", "THINK: c\nDO: back"])
        XCTAssertEqual(model.prompts.count, 3)
        XCTAssertEqual(blocked(agent).map { $0["reason"]?.str }, [RepeatGuard.reason("tap"), RepeatGuard.insist("tap")])
        XCTAssertEqual(phone.calls, ["back", "tap"],  // back on a screen that stays put also taps the top-left arrow
                       "neither repeat was sent")
    }

    func testSameTapGuardHoldsTheSeventhTapOnOneSpotEvenWhenTheScreenChanges() {
        func tap(_ x: Int, _ y: Int) -> JObject { ["action": .str("tap"), "x": .int(x), "y": .int(y), "changed": .bool(true)] }
        let start = tap(500, 865), wait: JObject = ["action": .str("wait")]
        let five = [tap(500, 865), tap(498, 866), tap(500, 864), tap(501, 865), tap(499, 866)]
        XCTAssertNil(SameTapGuard.repeated([start], after: five), "sixth tap: 浇 5 次 and one more go on")
        XCTAssertNotNil(SameTapGuard.repeated([start], after: [tap(500, 865), tap(486, 866), wait, tap(498, 865),
                                                               tap(500, 865), tap(500, 866), tap(499, 865)]),
                        "the consent loop: seventh tap, a wait between does not break it")
        XCTAssertNil(SameTapGuard.repeated([start], after: [tap(500, 865), tap(500, 865), tap(500, 865), tap(200, 300),
                                                            tap(498, 865), tap(500, 865), tap(500, 865)]),
                     "another spot between")
        let held: JObject = ["action": .str(RepeatGuard.action), "reason": .str(SameTapGuard.reason)]
        XCTAssertNil(SameTapGuard.repeated([start], after: five + [tap(500, 865), held]),
                     "the answer after the hold stands")
        XCTAssertNotNil(SameTapGuard.repeated([start], after: [held] + five + [tap(500, 865)]),
                        "held again after six more")
        let swipe: JObject = ["action": .str("swipe"), "x1": .int(500), "y1": .int(700), "x2": .int(500), "y2": .int(400)]
        XCTAssertNil(SameTapGuard.repeated([swipe], after: Array(repeating: swipe, count: 7)), "taps only")
        XCTAssertTrue(SameTapGuard.reason.contains("confirm"), "a consent dialog goes to the user")
    }

    func testScrollGuardHoldsTheFourthScrollInARowOnce() {
        let swipe: JObject = ["action": .str("swipe"), "x1": .int(500), "y1": .int(700), "x2": .int(500), "y2": .int(400)]
        let tap: JObject = ["action": .str("tap"), "x": .int(1), "y": .int(1)]
        XCTAssertNil(ScrollGuard.repeated([swipe], after: [tap, swipe, swipe]), "two in a row")
        XCTAssertNotNil(ScrollGuard.repeated([swipe], after: [tap, swipe, swipe, swipe]))
        let held: JObject = ["action": .str(RepeatGuard.action), "reason": .str(ScrollGuard.reason)]
        XCTAssertNil(ScrollGuard.repeated([swipe], after: [swipe, swipe, swipe, held]), "asked once already")
        let read: JObject = ["action": .str("read"), "what": .str("x")]
        XCTAssertNil(ScrollGuard.repeated([swipe], after: [swipe, swipe, read, swipe]), "a read in between")
        XCTAssertNil(ScrollGuard.repeated([tap], after: [swipe, swipe, swipe]), "not a scroll")
    }

    func testScrollGuardGivesBrowsingTasksTwelveSwipes() {
        let swipe: JObject = ["action": .str("swipe"), "x1": .int(500), "y1": .int(700), "x2": .int(500), "y2": .int(400)]
        for goal in ["在抖音刷 5 条视频", "翻一下这条的评论", "查明天去上海的车次", "browse the feed"] {
            XCTAssertNil(ScrollGuard.repeated([swipe], after: Array(repeating: swipe, count: 11), goal: goal), goal)
            XCTAssertNotNil(ScrollGuard.repeated([swipe], after: Array(repeating: swipe, count: 12), goal: goal), goal)
        }
        XCTAssertNotNil(ScrollGuard.repeated([swipe], after: [swipe, swipe, swipe], goal: "打开设置进 Wi-Fi"), "not browsing")
    }

    func testFeedHeaderOnlyWhenTheSwipeBroughtItUp() {
        XCTAssertEqual(Feed.reached(["订单信息", "猜你喜欢"], before: ["配送地址"]), "猜你喜欢")
        XCTAssertNil(Feed.reached(["猜你喜欢"], before: ["猜你喜欢"]), "already on screen before")
        XCTAssertNil(Feed.header(["我们为你推荐了几家附近评分很高的店铺，欢迎下单"]), "a sentence, not a header")
        XCTAssertEqual(Feed.header(["You may also like"]), "You may also like")
    }

    /// "tap X" and "done" in one reply: the done is cut (a done after a gesture never goes blind) but kept on the tap.
    /// When the tap changes nothing, the run ends with that answer at once instead of asking the model again.
    func testADoneCutAfterATapEndsTheRunWhenTheTapChangesNothing() async throws {
        let acts = try Actions.parseActions("THINK: confirm\nDO: tap 500 500\nDO: done Sent the reply")
        XCTAssertEqual(acts.map { $0["action"]?.str }, ["tap"])
        XCTAssertEqual(acts[0][HeldDone.cutField]?.str, "Sent the reply")
        XCTAssertNil(try Actions.parseActions("DO: tap 1 1\nDO: tap 2 2\nDO: done x").last?[HeldDone.cutField], "one gesture only")
        var cut = tap(500, 500)
        cut[HeldDone.cutField] = .str("Sent the reply")
        XCTAssertEqual(HeldDone.pending([cut]), "Sent the reply")
        XCTAssertFalse(HeldDone.stands([cut]), "the tap's effect not known yet")
        cut["changed"] = .bool(false)
        XCTAssertTrue(HeldDone.stands([cut]))
        XCTAssertEqual(HeldDone.hint([cut]), "", "no blocked line to point at")
        cut["changed"] = .bool(true)
        XCTAssertNil(HeldDone.pending([cut]), "the screen moved on: the next look decides")
        XCTAssertNil(HeldDone.latest([cut, ["action": .str("done"), "answer": .str("other")]]))

        // the whole loop: the screen never changes, so the tap changes nothing and the run ends with the cut done
        let screen = FakeScreen(), phone = FakeGestures()
        screen.frame = AgentTests.jpeg()
        let model = FakeModel { n in n == 1 ? "THINK: confirm\nDO: tap 500 500\nDO: done Sent the reply" : "THINK: again\nDO: done Sent the reply" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        await agent.run()
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
        XCTAssertEqual(agent.steps.last?["answer"]?.str, "Sent the reply")
        XCTAssertEqual(model.prompts.count, 1, "not asked for the same done again")
    }

    /// 2026-12-09: a held done keeps its answer; the prompt shows it while nothing changed the screen since.
    func testAHeldDoneKeepsItsAnswerUntilAMoveChangesTheScreen() {
        let hold: JObject = ["action": .str(RepeatGuard.action), "reason": .str(DeliberationGuard.reason),
                             HeldDone.field: .str("2 lists")]
        XCTAssertEqual(HeldDone.answer([tap(1, 1), ["action": .str("done"), "answer": .str("x")]]), "x")
        XCTAssertNil(HeldDone.answer([tap(1, 1)]))
        XCTAssertEqual(HeldDone.pending([tap(1, 1, changed: true), hold]), "2 lists")
        XCTAssertTrue(HeldDone.hint([hold]).contains("\"2 lists\""))
        XCTAssertEqual(HeldDone.pending([hold, ["action": .str("wait")], tap(1, 1, changed: false)]), "2 lists")
        XCTAssertNil(HeldDone.pending([hold, tap(1, 1, changed: true)]), "the screen moved on")
        XCTAssertEqual(HeldDone.latest([hold, tap(1, 1, changed: true)]), "2 lists")
        XCTAssertEqual(HeldDone.hint([hold, tap(1, 1, changed: true)]), "")
        XCTAssertNil(HeldDone.latest([hold, ["action": .str("done"), "answer": .str("3 lists")]]), "a later done is the result")
        XCTAssertNil(HeldDone.latest([hold, ["action": .str("takeover")]]), "the person did something by hand")
        let gestureHold: JObject = ["action": .str(RepeatGuard.action), "reason": .str(RepeatGuard.reason("tap"))]
        XCTAssertNil(HeldDone.latest([gestureHold]), "a held gesture holds no done")
        XCTAssertFalse(HeldDone.stands([hold]), "no move yet")
        XCTAssertFalse(HeldDone.stands([hold, ["action": .str("wait")]]))
        XCTAssertTrue(HeldDone.stands([hold, tap(1, 1, changed: false)]), "a move that changed nothing")
        XCTAssertFalse(HeldDone.stands([tap(1, 1, changed: false), hold]), "the move came before the hold")
    }

    /// The re-ask after a held done goes to the actor that gave it, with the answer in its prompt, not to the planner.
    func testAHeldDoneIsAskedAgainOfTheActorWithItsAnswer() async throws {
        let rambling = "THINK: count\nDO: done 2 lists. But wait — let me check again."
        let actor = FakeModel { $0 == 1 ? rambling : "THINK: two\nDO: done 2 lists" }
        let planner = FakeModel { _ in "THINK: look around\nDO: tap 100 100" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: actor, planner: nil, trace: nil)
        agent.checkpointModel = planner
        agent.checkpoints.used(at: 0)  // past the first round
        let acts = try await agent.decide()
        XCTAssertEqual(planner.prompts.count, 0, "the planner did not answer the done's re-ask")
        XCTAssertEqual(actor.prompts.count, 2)
        XCTAssertTrue(actor.prompts[1].contains("Its answer was: \"2 lists. But wait — let me check again.\""))
        XCTAssertFalse(actor.prompts[1].contains(HeldDone.field), "shown once, in full, not in the history line")
        XCTAssertEqual(blocked(agent).first?[HeldDone.field]?.str, "2 lists. But wait — let me check again.")
        XCTAssertEqual(acts.first?.act["answer"]?.str, "2 lists")
    }

    func testAHeldGestureStillGoesToThePlanner() async throws {
        let actor = FakeModel { _ in "THINK: again\nDO: tap 500 500" }
        let planner = FakeModel { _ in "THINK: other\nDO: back" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: actor, planner: nil, trace: nil)
        agent.checkpointModel = planner
        agent.checkpoints.used(at: 0)
        agent.steps = [tap(500, 500, changed: false)]
        _ = try await agent.decide()
        XCTAssertEqual(planner.prompts.count, 1)
        XCTAssertNil(blocked(agent).first?[HeldDone.field])
    }

    /// A held done, then a move that changes nothing: the run ends with the held answer instead of tapping on.
    func testTheRunEndsWithTheHeldDoneWhenTheNextMoveChangesNothing() async {
        let screen = FakeScreen(), phone = FakeGestures()
        screen.frame = AgentTests.jpeg()  // never changes
        let model = FakeModel { $0 == 1 ? "THINK: count\nDO: done 2 lists. Hmm, let me look again." : "THINK: look\nDO: tap 300 300" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        agent.onHelp = { _ in XCTFail("no help: the held answer is the result"); return .stop }
        await agent.run()
        let last = agent.steps.last { $0["action"]?.str != "timing" }
        XCTAssertEqual(last?["action"]?.str, "done")
        XCTAssertEqual(last?["answer"]?.str, "2 lists. Hmm, let me look again.")
        XCTAssertEqual(agent.steps.filter { $0["action"]?.str == "tap" }.count, 1)
    }

    /// Help and Stop end with the held done only while nothing changed the screen since the hold; after a change the
    /// held answer may be stale, so a stop stays a stop.
    func testTheHeldDoneEndsTheRunOnlyWhileTheScreenIsUnchanged() {
        let hold: JObject = ["action": .str(RepeatGuard.action), "reason": .str(DoneGuard.reason), HeldDone.field: .str("ok")]
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        agent.steps = [hold, tap(1, 1, changed: true), ["action": .str("stopped")]]
        XCTAssertFalse(agent.endWithHeldDone("stopped"))
        XCTAssertEqual(agent.steps.last?["action"]?.str, "stopped", "a stop after the run moved on stays a stop")
        agent.steps = [hold, tap(1, 1, changed: false), ["action": .str("stopped")]]
        XCTAssertTrue(agent.endWithHeldDone("stopped"))
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
        XCTAssertEqual(agent.steps.last?["answer"]?.str, "ok")
    }

    /// The screen changed after the hold, then a fail: the person is asked for help as before.
    func testAFailAfterTheScreenMovedOnSinceAHeldDoneAsksForHelp() async {
        let screen = FakeScreen()
        screen.frame = AgentTests.jpeg()
        let model = FakeModel { _ in "THINK: no\nDO: fail cannot see it" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: nil, trace: nil)
        agent.steps = [["action": .str(RepeatGuard.action), "reason": .str(DoneGuard.reason), HeldDone.field: .str("ok")],
                       tap(1, 1, changed: true)]
        var asked: [String] = []
        agent.onHelp = { asked.append($0); return .stop }
        await agent.run()
        XCTAssertEqual(asked.count, 1)
        XCTAssertEqual(agent.steps.last?["action"]?.str, "stopped")
        XCTAssertFalse(agent.steps.contains { $0["action"]?.str == "done" })
    }

    /// A held done, then a fail: the held answer is the result, not an ask for help.
    func testAFailAfterAHeldDoneEndsWithTheHeldAnswer() async {
        let model = FakeModel { $0 == 1 ? "THINK: count\nDO: done 2 lists. But wait, let me check." : "THINK: no\nDO: fail cannot see it" }
        let screen = FakeScreen()
        screen.frame = AgentTests.jpeg()
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: nil, trace: nil)
        var asked: [String] = []
        agent.onHelp = { asked.append($0); return .stop }
        await agent.run()
        XCTAssertEqual(asked, [])
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
        XCTAssertEqual(agent.steps.last?["answer"]?.str, "2 lists. But wait, let me check.")
    }

    // MARK: - a done is terminal

    /// A frame of one grey level (Vision.changed tells two levels apart).
    private static func frame(_ gray: CGFloat) -> Data {
        let ctx = CGContext(data: nil, width: 60, height: 130, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.setFillColor(CGColor(gray: gray, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: 60, height: 130))
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    func testOnlyDone() {
        XCTAssertTrue(Actions.onlyDone([["action": .str("done")]]))
        XCTAssertTrue(Actions.onlyDone([["action": .str("note")], ["action": .str("done")]]))
        XCTAssertFalse(Actions.onlyDone([["action": .str("tap")], ["action": .str("done")]]))
        XCTAssertFalse(Actions.onlyDone([["action": .str("fail")]]))
        XCTAssertFalse(Actions.onlyDone([]))
    }

    /// The early look's done ends the run although the screen moved after it (test phone 2026-12-02..08: dropped, it
    /// was asked again and came back done). A gesture from a moved screen is still
    /// dropped and looked at again.
    func testAnEarlyDoneEndsTheRunThoughTheScreenMoved() async throws {
        let screen = FakeScreen()
        screen.frame = Self.frame(0.2)
        let actor = FakeModel { _ in "THINK: look again\nDO: wait 1" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: actor, planner: nil, trace: nil)
        let seen = Self.frame(0.8)
        agent.pendingLook = .init(prompt: agent.actorUserPrompt(),
                                  task: Task { () throws -> (String, Double, Data?) in ("THINK: sent\nDO: done Sent.", 1, seen) })
        let over = try await agent.step()
        XCTAssertTrue(over)
        XCTAssertEqual(actor.prompts.count, 0, "not asked again")
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
        XCTAssertEqual(agent.steps.last?["answer"]?.str, "Sent.")

        agent.pendingLook = .init(prompt: agent.actorUserPrompt(),
                                  task: Task { () throws -> (String, Double, Data?) in ("THINK: next\nDO: tap 500 500", 1, seen) })
        let early = try await agent.takeSpeculative(agent.actorUserPrompt())
        XCTAssertNil(early, "a tap read off a screen that moved is looked at again")
    }

    /// A run that ends cancels the look still in flight: it would only spend a model call.
    func testFinishCancelsTheEarlyLook() async {
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: FakeModel { _ in "DO: wait" }, planner: nil, trace: nil)
        let look = Task { () throws -> (String, Double, Data?) in
            try await Task.sleep(nanoseconds: 5_000_000_000)
            return ("DO: wait", 1, nil)
        }
        agent.pendingLook = .init(prompt: "p", task: look)
        agent.finish()
        XCTAssertNil(agent.pendingLook)
        XCTAssertTrue(look.isCancelled)
    }
}

/// The run guards: back and forth, swipes on the Home Screen, an early done, a send after a typing
/// stop, too many holds, long swipes, and the one app a task names.
final class DefectGuardTests: XCTestCase {
    private func g(_ name: String, _ x: Double = 0, _ y: Double = 0, changed: Bool? = nil) -> JObject {
        var s: JObject = ["action": .str(name), "x": .num(x), "y": .num(y)]
        if let changed { s["changed"] = .bool(changed) }
        return s
    }
    private func swipe(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double) -> JObject {
        ["action": .str("swipe"), "x1": .num(x1), "y1": .num(y1), "x2": .num(x2), "y2": .num(y2)]
    }

    func testBackAndForthIsHeldButNotThreeDifferentMoves() {
        let a = g("tap", 100, 900, changed: true), b = g("tap", 900, 900, changed: true)
        XCTAssertNotNil(LoopGuard.repeated([g("tap", 900, 900)], after: [a, b, a]))
        XCTAssertNil(LoopGuard.repeated([g("tap", 500, 500)], after: [a, b, a]))
        XCTAssertNil(LoopGuard.repeated([g("tap", 900, 900)], after: [b, a]), "needs three before it")
        XCTAssertNil(LoopGuard.repeated([g("tap", 900, 900)], after: [a, b, a], sameScreen: { _, _ in false }),
                     "the same two moves on new content (a bulk delete)")
    }

    func testTwoTapsInTurnOnAChangingScreenAreHeldThenHandedToTheUser() {
        let a = g("tap", 300, 120, changed: true), b = g("tap", 700, 120, changed: true)
        let seven = [a, b, a, b, a, b, a]
        XCTAssertNotNil(PingPongGuard.repeated([b], after: seven), "the fourth round of the same two taps")
        XCTAssertNil(PingPongGuard.repeated([b], after: Array(seven.dropFirst())), "three rounds are not enough")
        XCTAssertNil(PingPongGuard.repeated([g("tap", 500, 800)], after: seven), "a different tap breaks it")
        XCTAssertNil(PingPongGuard.repeated([g("swipe", 500, 500)], after: [a, b, a, b, a, b, a]))
        XCTAssertNil(PingPongGuard.repeated([a], after: [a, a, a, a, a, a, a]), "one tap repeated is another guard's")
        let hold: JObject = ["action": .str(RepeatGuard.action), "reason": .str(PingPongGuard.reason)]
        XCTAssertFalse(PingPongGuard.again(seven, [b]), "first time: asked once, not stuck")
        XCTAssertNil(PingPongGuard.repeated([a], after: seven + [hold, b]), "the model went on: its answer stands")
        XCTAssertFalse(PingPongGuard.again(seven + [hold, b], [g("tap", 500, 800)]), "it changed course")
        let more = seven + [hold, b, a, b, a, b, a, b]
        XCTAssertNotNil(PingPongGuard.repeated([a], after: more), "four more rounds after the hold")
        XCTAssertTrue(PingPongGuard.again(more, [a]), "still the same pair: the user is asked")
        let later = seven + [hold, b, g("swipe", 500, 500), a, b, a, b, a, b, a]
        XCTAssertNotNil(PingPongGuard.repeated([b], after: later))
        XCTAssertFalse(PingPongGuard.again(later, [b]), "a new stretch of the pair after other moves is held once again")
    }

    func testASwipeOnTheHomeScreenIsHeldButNotFromAnEdgeOrInAnApp() {
        XCTAssertNotNil(HomeSwipeGuard.repeated([swipe(800, 500, 200, 500)], after: [], startsOnHome: true))
        XCTAssertNil(HomeSwipeGuard.repeated([swipe(800, 500, 200, 500)], after: []), "a run not started from Home")
        XCTAssertNotNil(HomeSwipeGuard.repeated([swipe(800, 500, 200, 500)], after: [g("tap", 1, 1), g("home"), swipe(800, 500, 200, 500)]))
        XCTAssertNil(HomeSwipeGuard.repeated([swipe(950, 10, 950, 300)], after: [], startsOnHome: true), "Control Center")
        XCTAssertNil(HomeSwipeGuard.repeated([swipe(500, 700, 500, 400)], after: [g("open")]))
        XCTAssertNil(HomeSwipeGuard.repeated([swipe(500, 700, 500, 400)], after: [["action": .str("resumed")]]))
    }

    /// Held once per stay on the Home Screen, never for a goal about the Home Screen (on our test phone a goal to
    /// screenshot every Home Screen page was held at each page swipe until the stuck guard asked for help).
    func testAHomeScreenSwipeIsHeldOnceAndNeverForAHomeScreenGoal() {
        let held: JObject = ["action": .str(RepeatGuard.action), "reason": .str(HomeSwipeGuard.reason)]
        let snap: JObject = ["action": .str("snap"), "text": .str("page-01.jpg")]
        XCTAssertNil(HomeSwipeGuard.repeated([swipe(800, 500, 200, 500)], after: [held, snap], startsOnHome: true),
                     "the second swipe goes")
        XCTAssertNotNil(HomeSwipeGuard.repeated([swipe(800, 500, 200, 500)], after: [held, g("home")], startsOnHome: true),
                        "a new stay on the Home Screen is held once again")
        let sort = "Take a screenshot of every Home Screen page, then go back to the first one"
        XCTAssertNil(HomeSwipeGuard.repeated([swipe(800, 500, 200, 500)], after: [], startsOnHome: true, goal: sort))
        XCTAssertNil(HomeSwipeGuard.repeated([swipe(800, 500, 200, 500)], after: [], startsOnHome: true, goal: "把主屏幕每一页都截图"))
        XCTAssertNotNil(HomeSwipeGuard.repeated([swipe(800, 500, 200, 500)], after: [], startsOnHome: true, goal: "打开时钟"))
        XCTAssertEqual(ScrollGuard.limit(sort), ScrollGuard.browsing, "paging through its pages is the task")
        let pages = Array(repeating: swipe(800, 500, 200, 500), count: ScrollGuard.after)
        XCTAssertNil(ScrollGuard.repeated([swipe(800, 500, 200, 500)], after: pages, goal: sort))
        XCTAssertNotNil(ScrollGuard.repeated([swipe(800, 500, 200, 500)], after: pages, goal: "find the Clock app"))
    }

    func testDoneBeforeAnyChangeIsHeldOnce() {
        let done: [JObject] = [["action": .str("done"), "answer": .str("ok")]]
        XCTAssertTrue(DoneGuard.premature(done, after: [], earlierRuns: true))
        XCTAssertFalse(DoneGuard.premature(done, after: [], earlierRuns: false), "no earlier run to mistake for this one")
        XCTAssertTrue(DoneGuard.premature(done, after: [g("tap", 5, 5, changed: false)], earlierRuns: true))
        XCTAssertFalse(DoneGuard.premature(done, after: [g("tap", 5, 5, changed: true)], earlierRuns: true))
        XCTAssertFalse(DoneGuard.premature(done, after: [["action": .str("resumed")]], earlierRuns: true))
        let autoOpen: JObject = ["action": .str("open"), "app": .str("时钟"), "auto": .bool(true), "changed": .bool(true)]
        XCTAssertTrue(DoneGuard.premature(done, after: [autoOpen], earlierRuns: true), "the app's own open is not the run's doing")
        let asked: JObject = ["action": .str(RepeatGuard.action), "reason": .str(DoneGuard.reason)]
        XCTAssertFalse(DoneGuard.premature(done, after: [asked], earlierRuns: true), "the second done stands")
    }

    func testADoneOnTheFirstLookIsDueOnlyBeforeAnyMove() {
        let done: [JObject] = [["action": .str("done"), "answer": .str("ok")]]
        XCTAssertTrue(FirstLookDone.due(done, after: []))
        let autoOpen: JObject = ["action": .str("open"), "app": .str("时钟"), "auto": .bool(true), "changed": .bool(true)]
        XCTAssertTrue(FirstLookDone.due(done, after: [autoOpen]), "the app's own open is not a move of the run")
        XCTAssertFalse(FirstLookDone.due(done, after: [g("tap", 5, 5, changed: false)]))
        XCTAssertFalse(FirstLookDone.due(done, after: [["action": .str("resumed")]]))
        XCTAssertFalse(FirstLookDone.due([g("tap", 5, 5)], after: []))
        let asked: JObject = ["action": .str(RepeatGuard.action), "reason": .str(FirstLookDone.reason)]
        XCTAssertFalse(FirstLookDone.due(done, after: [asked]), "the second done stands")
    }

    /// The first look caught an app still loading: the screen changed after it, so the done is held once and the
    /// answer comes from the screen as it is now.
    @MainActor func testADoneOnAFirstLookThatWasStillLoadingIsAskedAgain() async {
        let screen = FakeScreen()
        screen.frame = ProtectedScreenTests.jpeg(gray: 0.9)  // the app still drawing
        var asked = 0
        let model = FakeModel { n in
            asked = n
            if n == 1 { screen.frame = ProtectedScreenTests.jpeg(gray: 0.2, band: true); return "THINK: empty\nDO: done no chats" }
            return "THINK: loaded\nDO: done 3 chats"
        }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: nil, trace: nil)
        await agent.run()
        XCTAssertEqual(asked, 2)
        XCTAssertEqual(agent.steps.filter { $0["reason"]?.str == FirstLookDone.reason }.count, 1)
        let last = agent.steps.last { $0["action"]?.str == "done" }
        XCTAssertEqual(last?["answer"]?.str, "3 chats")
    }

    /// The screen did not change after the first look: the done stands at once, no second call.
    @MainActor func testADoneOnASettledFirstLookStandsAtOnce() async {
        let screen = FakeScreen()
        screen.frame = ProtectedScreenTests.jpeg(gray: 0.5)
        var asked = 0
        let model = FakeModel { n in asked = n; return "THINK: shown\nDO: done it is 9:41" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: nil, trace: nil)
        await agent.run()
        XCTAssertEqual(asked, 1)
        XCTAssertEqual(agent.steps.last { $0["action"]?.str == "done" }?["answer"]?.str, "it is 9:41")
    }

    /// "Nothing found" right after typing a search is held once (2026-11-27, case 11: Notes results not up yet).
    func testNothingFoundRightAfterASearchIsHeldOnce() {
        let none: [JObject] = [["action": .str("done"), "answer": .str("在备忘录中搜索“harness”，共找到 0 条结果。")]]
        let typed: JObject = ["action": .str("type"), "text": .str("harness")]
        let enter: JObject = ["action": .str("key"), "combo": .str("enter")]
        XCTAssertTrue(EmptyResultGuard.premature(none, after: [g("tap", 1, 1), typed]))
        XCTAssertTrue(EmptyResultGuard.premature(none, after: [typed, enter]))
        XCTAssertFalse(EmptyResultGuard.premature(none, after: [typed, g("tap", 1, 1)]), "looked at the results since")
        let some: [JObject] = [["action": .str("done"), "answer": .str("找到 6 条")]]
        XCTAssertFalse(EmptyResultGuard.premature(some, after: [typed]))
        let asked: JObject = ["action": .str(RepeatGuard.action), "reason": .str(EmptyResultGuard.reason)]
        XCTAssertFalse(EmptyResultGuard.premature(none, after: [typed, asked, typed]), "the second done stands")
        XCTAssertTrue(EmptyResultGuard.negative("No results for Notion"))
    }

    func testASendAfterAChineseTypeThatStoppedIsHeld() {
        var typed: JObject = ["action": .str("type"), "text": .str("你好"), "typed": .str("left: hao")]
        let enter: JObject = ["action": .str("key"), "combo": .str("enter")]
        XCTAssertNotNil(TypedGuard.repeated([enter], after: [typed]))
        typed["text"] = .str("hello")
        XCTAssertNil(TypedGuard.repeated([enter], after: [typed]), "English stops are not pinyin")
        XCTAssertNil(TypedGuard.repeated([enter], after: [["action": .str("type"), "text": .str("你好")]]))
    }

    /// Amap 2026-11-20: pinyin typed 上海 and stopped, the suggestion list already showed the place; the tap on that
    /// row (what listedHint asks for) goes through, it is not a send.
    func testATapOnASuggestionAfterAPartWayTypeIsNotHeld() {
        let typed: JObject = ["action": .str("type"), "text": .str("上海西岸艺术中心"),
                              "typed": .str("\"西\" is not among the candidates for xi; typed \"上海\", not typed: \"西岸艺术中心\"")]
        XCTAssertNil(TypedGuard.repeated([g("tap", 500, 260)], after: [g("tap", 500, 90), typed]))
    }

    func testTheThirdHoldInAShortWhileIsStuck() {
        let hold: JObject = ["action": .str(RepeatGuard.action)]
        XCTAssertFalse(StuckGuard.stuck([hold]))
        XCTAssertTrue(StuckGuard.stuck([hold, g("tap"), hold]))
        XCTAssertFalse(StuckGuard.stuck([hold, hold] + Array(repeating: g("tap"), count: 12)))
        let repeatHold: JObject = ["action": .str(RepeatGuard.action), "reason": .str(RepeatGuard.reason("tap"))]
        XCTAssertFalse(StuckGuard.stuck([repeatHold, repeatHold, repeatHold]), "the repeat guard's own holds stall as before")
    }

    func testLongSwipesAreCutButEdgeSwipesAreNot() {
        var a = swipe(500, 800, 500, 300)
        SwipeClamp.apply(&a)
        XCTAssertEqual(a["y2"]?.double, 400)
        XCTAssertNotNil(a["result"])
        // a page turn (a video feed's next video) keeps its length; a gliding phone's limit stays at 300 or more
        var page = swipe(500, 850, 500, 150)
        SwipeClamp.apply(&page, limit: SwipeClamp.limit(gain: 2))
        XCTAssertEqual(page["y2"]?.double, 150)
        XCTAssertNil(page["result"])
        XCTAssertEqual(SwipeClamp.limit(gain: 2), 300)
        XCTAssertEqual(SwipeClamp.limit(gain: 1), 400)
        var edge = swipe(500, 990, 500, 100)
        SwipeClamp.apply(&edge)
        XCTAssertEqual(edge["y2"]?.double, 100)
        var short = swipe(500, 600, 500, 400)
        SwipeClamp.apply(&short)
        XCTAssertNil(short["result"])
    }

    /// 2026-11-27, 快手 (acceptance case 101): ~395-unit swipes never left the first video; in a feed goal a
    /// vertical swipe is sent as a whole video's swipe. A list goal, a no-play goal, a sideways or edge swipe: as before.
    func testFeedSwipesTurnAWholeVideo() {
        XCTAssertTrue(SwipeClamp.feed("打开快手，看 5 个视频，每个看几秒再滑到下一个"))
        XCTAssertTrue(SwipeClamp.feed("Open TikTok and watch videos for a minute"))
        XCTAssertFalse(SwipeClamp.feed("打开哔哩哔哩，告诉我首页第一个视频的标题（不要播放）"))
        XCTAssertFalse(SwipeClamp.feed("打开设置，告诉我 iOS 版本号"))
        var up = swipe(500, 700, 500, 300)
        SwipeClamp.pageTurn(&up)
        XCTAssertEqual([up["y1"]?.double, up["y2"]?.double], [850, 150])
        SwipeClamp.apply(&up, limit: SwipeClamp.limit(gain: 2))
        XCTAssertEqual(up["y2"]?.double, 150, "the clamp leaves a page turn alone")
        var down = swipe(500, 300, 500, 650)
        SwipeClamp.pageTurn(&down)
        XCTAssertEqual([down["y1"]?.double, down["y2"]?.double], [150, 850])
        for var same in [swipe(500, 600, 500, 450), swipe(800, 500, 200, 500), swipe(500, 990, 500, 400)] {
            let before = same
            SwipeClamp.pageTurn(&same)
            XCTAssertEqual(same, before)
        }
    }

    /// A press-and-drag swipe (`hold`) moves an icon or list row to a chosen destination rather than scrolling a list,
    /// and an explicit `flick` keeps its full stroke too: SwipeClamp must neither rewrite them to a feed page turn nor
    /// shorten them across the clamp and page boundaries.
    func testHoldAndFlickSwipesKeepExactEndpointsAcrossClampBoundaries() throws {
        XCTAssertTrue(SwipeClamp.feed("watch videos"))
        for span in [399, 401, 520, 599, 600, 601] {
            for modifier in ["hold", "flick"] {
                var down = try Actions.parseCommand("swipe 500 200 500 \(200 + span) \(modifier)")
                let expectedDown = down
                SwipeClamp.pageTurn(&down)
                SwipeClamp.apply(&down)
                SwipeClamp.apply(&down, limit: SwipeClamp.limit(gain: 2))
                XCTAssertEqual(down, expectedDown, "downward \(modifier) span \(span)")

                var up = try Actions.parseCommand("swipe 500 800 500 \(800 - span) \(modifier)")
                let expectedUp = up
                SwipeClamp.pageTurn(&up)
                SwipeClamp.apply(&up)
                SwipeClamp.apply(&up, limit: SwipeClamp.limit(gain: 2))
                XCTAssertEqual(up, expectedUp, "upward \(modifier) span \(span)")
            }
        }
        // Plain swipes without hold or flick still follow the existing clamp and page-turn rules.
        var plain399 = try Actions.parseCommand("swipe 500 200 500 599")
        SwipeClamp.apply(&plain399)
        XCTAssertEqual(plain399["y2"]?.int, 599, "399 <= 400 at gain 1")
        SwipeClamp.apply(&plain399, limit: SwipeClamp.limit(gain: 2))
        XCTAssertEqual(plain399["y2"]?.int, 500, "399 > 300 at gain 2")

        var plain401 = try Actions.parseCommand("swipe 500 200 500 601")
        SwipeClamp.apply(&plain401)
        XCTAssertEqual(plain401["y2"]?.int, 600)

        var plain599 = try Actions.parseCommand("swipe 500 200 500 799")
        SwipeClamp.apply(&plain599)
        XCTAssertEqual(plain599["y2"]?.int, 600)

        var plain600 = try Actions.parseCommand("swipe 500 200 500 800")
        SwipeClamp.apply(&plain600)
        XCTAssertEqual(plain600["y2"]?.int, 800, "600 == page is not shortened")
    }

    func testEnterIsHeldOnceAfterTypingThatStoppedPartWay() {
        var g = SendGuard()
        g.typed("我们晚上七点见", missing: SendGuard.missing("\"七点\" is not among the candidates for qidian (cleared); typed \"我们晚上\", not typed: \"七点见\""))
        XCTAssertEqual(g.missing, "七点见")
        XCTAssertNotNil(g.enter(step: 3))
        XCTAssertNil(g.enter(step: 4), "enter again: sent as it is")
        g.typed("好的", missing: SendGuard.missing("\"好的\" did not show up in the field after committing it (cleared); typed \"好的\""))
        XCTAssertNotNil(g.enter(step: 5), "a note without the rest: unsure, held once")
        g.cleared()
        XCTAssertNil(g.enter(step: 6), "cleared: nothing held")
    }

    /// A text that went in whole but for full-width marks typed as ASCII is not held: the field holds the message.
    func testEnterIsNotHeldWhenOnlyFullWidthMarksWentInAsAscii() {
        var g = SendGuard()
        g.typed("您好，有的。请留下手机号！", missing: nil, at: 2)
        XCTAssertNil(g.missing)
        XCTAssertNil(g.enter(step: 3), "sent at once")
        XCTAssertTrue(HanTyper.asciiMarksNote("，。！").contains("Enter sends it"))
        XCTAssertNil(SendGuard.missing(HanTyper.asciiMarksNote("，")).flatMap { $0.isEmpty ? nil : $0 },
                     "the note names nothing as missing")
    }

    /// 2026-11-22: a DM went out garbled through the Send button; a send button is held like Enter.
    func testASendButtonAfterAPartWayTypeIsHeldOnce() {
        XCTAssertTrue(SendGuard.isSend("发送"))
        XCTAssertTrue(SendGuard.isSend(" Send "))
        XCTAssertFalse(SendGuard.isSend("发送位置"), "a longer label is not the send button")
        XCTAssertFalse(SendGuard.isSend(nil))
        var g = SendGuard()
        g.typed("我们晚上七点见", missing: "七点见")
        let held = g.enter(step: 3, again: "tap it again") ?? ""
        XCTAssertTrue(held.contains("tap it again to send it as it is"), held)
        XCTAssertNil(g.enter(step: 4, again: "tap it again"), "the same tap again: sent as it is")
        g.typed("好的", missing: nil)
        XCTAssertNil(g.enter(step: 5, again: "tap it again"), "typed in full: sent at once")
    }

    func testTheSameTextEnteredAgainIsHeldOnce() {
        var g = SendGuard()
        g.typed("hello", missing: nil)
        XCTAssertNil(g.enter(step: 2))
        XCTAssertNil(g.enter(step: 3), "enter with nothing typed since: not a repeat")
        g.typed("hello", missing: nil)
        XCTAssertEqual(g.enter(step: 6)?.contains("step 2"), true)
        XCTAssertNil(g.enter(step: 7), "enter again: entered a second time")
        g.typed("hello", missing: nil)
        XCTAssertNotNil(g.enter(step: 9), "a third time is held again")
        g.typed("bye", missing: nil)
        XCTAssertNil(g.enter(step: 10))
        XCTAssertTrue(Actions.isEnter(["action": .str("key"), "combo": .str("Return")]))
        XCTAssertFalse(Actions.isEnter(["action": .str("key"), "combo": .str("cmd+enter")]))
    }

    private func screen(_ texts: String...) -> [DemoAnalysis.Line] { texts.map { .init(text: $0, x: 400, y: 600) } }

    /// 2026-11-23 (Wiki #1007): a real send with part of the text missing is held once, then asked, never sent.
    func testARealSendWithPartOfTheTextIsAskedNeverSent() {
        var g = SendGuard()
        g.typed("我们晚上七点见", missing: "七点见", at: 2)
        guard case .hold(let why) = g.send(step: 3, lines: nil, again: "tap it again") else { return XCTFail() }
        XCTAssertTrue(why.contains("七点见"), why)
        guard case .ask(let reason) = g.send(step: 4, lines: screen("我们晚上"), again: "tap it again") else { return XCTFail("sent half") }
        XCTAssertTrue(reason.hasPrefix("send:"), reason)
        g.went(step: 5)  // the user said yes
        g.typed("好的", missing: nil, at: 6)
        XCTAssertEqual(g.send(step: 7, lines: screen("好的"), again: "tap it again"), .go, "typed in full: sent at once")
    }

    /// The guard must not stop a normal run: each of these goes out at once or after the old single hold.
    func testANormalSendIsNeverAsked() {
        var g = SendGuard()
        g.typed("我们晚上七点见", missing: "", at: 2)  // the typer was unsure, the field shows it all
        XCTAssertEqual(g.send(step: 3, lines: screen("我们晚上七点见"), again: "tap it again"), .go, "the screen overrules the typer")
        g.typed("好的👍，明天见!", missing: nil, at: 4)  // OCR drops emoji and punctuation, misreads 见 as 贝
        XCTAssertEqual(g.send(step: 5, lines: screen("好的 明天贝"), again: "tap it again"), .go)
        g.typed("hello there", missing: nil, at: 6)  // Latin text is not read back
        XCTAssertEqual(g.send(step: 7, lines: screen("helo"), again: "key enter again"), .go)
        g.typed("西岸", missing: "岸", at: 8)  // a search typed part way, a result tapped, never entered
        XCTAssertEqual(g.send(step: 20, lines: screen("回复"), again: "tap it again").isHold, true, "old: the soft hold only")
        XCTAssertEqual(g.send(step: 21, lines: screen("回复"), again: "tap it again"), .go)
        for (i, step) in [30, 34, 38].enumerated() {  // one reply to three chats
            g.typed("收到", missing: nil, at: step)
            let first = g.send(step: step + 1, lines: screen("收到"), again: "tap it again")
            if i == 0 { XCTAssertEqual(first, .go) } else {
                XCTAssertTrue(first.isHold, "the same text: held once")
                XCTAssertEqual(g.send(step: step + 2, lines: screen("收到"), again: "tap it again"), .go, "then sent, never asked")
            }
        }
    }

    func testChineseNotOnScreenIsHeldThenAsked() {
        var g = SendGuard()
        g.typed("明天见", missing: nil, at: 2)
        XCTAssertTrue(g.send(step: 3, lines: screen("mingtianjian"), again: "key enter again").isHold)
        guard case .ask = g.send(step: 4, lines: screen("mingtianjian"), again: "key enter again") else { return XCTFail() }
        g.cleared()
        g.typed("明天见", missing: nil, at: 5)
        XCTAssertEqual(g.send(step: 6, lines: nil, again: "key enter again"), .go, "typed in this round: not known, not held")
    }

    func testEnterSendsOnlyWithASendKeyLowOnTheScreen() {
        XCTAssertTrue(SendGuard.sendShown([.init(text: "发送", x: 900, y: 960)]))
        XCTAssertFalse(SendGuard.sendShown([.init(text: "搜索", x: 900, y: 960)]), "a search field: Enter is not a send")
        XCTAssertFalse(SendGuard.sendShown([.init(text: "回复", x: 900, y: 700)]), "a comment list's reply links")
        XCTAssertFalse(SendGuard.sendShown([.init(text: "Send", x: 500, y: 120)]), "a title up top is not the key")
        XCTAssertEqual(SendGuard.seen("今天我们晚上七点", in: [.init(text: "我们晚上七点", x: 400, y: 600)]), 0.75)
    }

    func testPersonalHotspotIsTheBridgeOnItsSubnet() {
        XCTAssertTrue(Hotspot.sharing([("en0", "192.168.4.2"), ("bridge100", "172.20.10.1")]))
        XCTAssertFalse(Hotspot.sharing([("en0", "172.20.10.3")]), "joined to another iPhone's hotspot: not sharing")
        XCTAssertFalse(Hotspot.sharing([("bridge0", "192.168.2.1"), ("pdp_ip0", "10.1.2.3")]))
    }

    func testSchemesByAnyName() {
        XCTAssertEqual(AppNames.schemeURLs("微信").map(\.absoluteString), ["weixin://", "wechat://"], "hand list first")
        XCTAssertEqual(AppNames.schemeURLs("Weixin").map(\.absoluteString), ["weixin://", "wechat://"])
        XCTAssertEqual(AppNames.schemeURLs("RED").map(\.absoluteString), ["xhsdiscover://"])
        XCTAssertTrue(AppNames.schemeURLs("设置").isEmpty, "no public scheme: the old way")
        XCTAssertTrue(AppNames.schemeURLs("SkyTrip").isEmpty, "unknown app: the old way")
        XCTAssertTrue(AppNames.schemes.keys.allSatisfy { en in AppNames.table.contains { $0[1] == en } }, "every scheme has a table row")
    }

    /// A music app the table does not know was opened as Apple Music (its name ends in 音乐). A plain-noun system name counts only on its own; the longer name goes to the usual search.
    func testAPlainNounInsideALongerNameIsNotTheSystemApp() {
        for task in ["打开汽水音乐播放热歌", "打开墨迹天气看明天", "在某某地图里搜咖啡", "Open Deezr Music and play jazz",
                     "打开汽水音乐播放音乐", "Open Deezr Music and play music"] {
            XCTAssertNil(AppNames.only(in: task), "an app the table does not know: the usual search, \(task)")
        }
        XCTAssertEqual(AppNames.only(in: "打开网易云音乐听歌"), "网易云音乐")
        XCTAssertEqual(AppNames.only(in: "用QQ音乐放一首歌"), "QQ音乐")
        XCTAssertEqual(AppNames.only(in: "打开腾讯视频看电视剧"), "腾讯视频")
        XCTAssertEqual(AppNames.only(in: "open Spotify Music"), "Spotify")
        XCTAssertEqual(AppNames.only(in: "打开音乐播放周杰伦"), "音乐")
        XCTAssertEqual(AppNames.only(in: "播放音乐"), "音乐")
        XCTAssertEqual(AppNames.only(in: "在地图里搜咖啡"), "地图")
        XCTAssertEqual(AppNames.only(in: "音乐里放一首歌"), "音乐", "the start of the task")
        XCTAssertEqual(AppNames.only(in: "打开 Music 放一首歌"), "Music", "a Chinese word before the space")
        XCTAssertEqual(AppNames.only(in: "Open Music and play jazz"), "Music")
        XCTAssertEqual(AppNames.only(in: "open Apple Music"), "Music", "the same row: Apple Music")
        XCTAssertEqual(AppNames.only(in: "打开天气看明天"), "天气")
        XCTAssertEqual(AppNames.only(in: "设个闹钟"), "闹钟", "not a plain-noun name: unchanged")
    }

    func testTheOneAppATaskNames() {
        XCTAssertEqual(AppNames.only(in: "给妈妈发短信说晚点回家"), "短信")
        XCTAssertEqual(AppNames.only(in: "Open WeChat and send hi to File Transfer"), "WeChat")
        XCTAssertNil(AppNames.only(in: "Turn on dark mode on my iPhone"), "iPhone is not Phone")
        XCTAssertNil(AppNames.only(in: "把淘宝的链接发到微信"), "two apps")
        XCTAssertEqual(AppNames.only(in: "打开美团外卖，收集订单"), "美团外卖", "not 美团")
        XCTAssertEqual(AppNames.only(in: "打开美团外卖，收集 2026年11月9日到今天的所有外卖订单，按收货地区归类，整理成带截图的结果文件。"),
                       "美团外卖", "文件 later in the task is not the Files app")
        XCTAssertEqual(AppNames.schemeURLs("美团外卖").map(\.absoluteString), ["meituanwaimai://"], "its own, never 美团's")
        XCTAssertEqual(AppNames.only(in: "在美团上找一家火锅"), "美团")
        XCTAssertEqual(AppNames.only(in: "打开携程看订单"), "携程")
        XCTAssertNil(AppNames.only(in: "设置一个明天早上的提醒"), "loose words only")
        XCTAssertNil(AppNames.only(in: "Check SkyTrip for my next departure. Set an alarm in Clock 30 minutes before"),
                     "the app the table knows is a later step's")
        XCTAssertEqual(AppNames.only(in: "先在美团看下订单，然后在微信告诉妈妈"), "美团", "the first step's app")
        XCTAssertEqual(AppNames.only(in: "查一下 Uber 的行程，然后打开时钟设个闹钟"), "Uber", "Clock comes after then")
        XCTAssertEqual(AppNames.only(in: "In Clock, add an alarm for 7:00"), "Clock")
    }

    /// The collected scheme list (AppSchemes.swift): apps the hand table did not know, and its extra schemes.
    func testCollectedSchemes() {
        XCTAssertEqual(AppNames.schemeURLs("抖音").map(\.absoluteString), ["snssdk1128://"])
        XCTAssertEqual(AppNames.schemeURLs("Douyin").map(\.absoluteString), ["snssdk1128://"])
        XCTAssertEqual(AppNames.schemeURLs("QQ").map(\.absoluteString), ["mqq://"], "mqqapi left out: other apps answer it")
        XCTAssertEqual(AppNames.schemeURLs("飞书").map(\.absoluteString), ["feishu://"], "lark left out")
        XCTAssertFalse(AppNames.schemeURLs("Messages").map(\.absoluteString).contains("sms://"))
        XCTAssertEqual(AppNames.only(in: "打开抖音刷十分钟视频"), "抖音")
        XCTAssertEqual(AppNames.only(in: "用滴滴打车去机场"), "滴滴")
        XCTAssertNil(AppNames.only(in: "Zoom in on the map and find a cafe"), "a plain word, not the Zoom app")
        XCTAssertNil(AppNames.only(in: "帮我点个外卖"), "外卖 alone names no app")
        let names = AppNames.table.flatMap { $0 }.map(AppNames.norm)
        XCTAssertEqual(AppNames.table.count, Set(AppNames.table.map { AppNames.norm($0[1]) }).count, "one row per app")
        XCTAssertGreaterThan(names.count, 300)
    }

    /// A third same tap with the screen much the same each time is held, even when each read as changed; a tap that
    /// moves the screen a lot (Continue) is not.
    func testAThirdTapOnAStillScreenIsHeldButNotOneThatMovesIt() {
        func tap(_ x: Double, _ y: Double, changed: Bool? = nil) -> JObject {
            var s: JObject = ["action": .str("tap"), "x": .num(x), "y": .num(y)]
            if let changed { s["changed"] = .bool(changed) }
            return s
        }
        let t = tap(500, 500, changed: true)
        var still = NoProgress()
        _ = still.note([t], big: false)
        XCTAssertNil(ThirdTapGuard.repeated([tap(505, 495)], progress: still), "the second tap goes")
        _ = still.note([t], big: false)
        XCTAssertNotNil(ThirdTapGuard.repeated([tap(505, 495)], progress: still), "the third is held")
        XCTAssertNil(ThirdTapGuard.repeated([tap(700, 200)], progress: still), "another spot goes")
        XCTAssertTrue(StuckGuard.repeatHold(ThirdTapGuard.reason))
        var moving = NoProgress()
        _ = moving.note([t], big: true)
        _ = moving.note([t], big: true)
        XCTAssertNil(ThirdTapGuard.repeated([tap(500, 500)], progress: moving))
    }
}

/// Fallbacks of 2026-11-17: paste with read-back, pixel coordinates, the Home Screen icon, the second repeat.
@MainActor final class FallbackTests: XCTestCase {

    func testOffScreenNoteGivesThePointAPixelYWouldBe() {
        let a: JObject = ["action": .str("tap"), "x": .int(270), "y": .int(1100)]
        let note = OffScreen.reason(a, image: CGSize(width: 540, height: 1170)) ?? ""
        XCTAssertTrue(note.hasPrefix("not tapped:"), note)
        XCTAssertTrue(note.contains("x 500, y 940"), note)
        // past the image too: only the plain note
        let far: JObject = ["action": .str("tap"), "x": .int(270), "y": .int(1300)]
        XCTAssertFalse(OffScreen.reason(far, image: CGSize(width: 540, height: 1170))!.contains("pixel"))
        XCTAssertNil(OffScreen.reason(["action": .str("tap"), "x": .int(270), "y": .int(900)], image: CGSize(width: 540, height: 1170)))
    }

    func testPastedTextIsSeenByItsStartAndEnd() {
        XCTAssertTrue(AgentLoop.shows("こんにちは", ["メッセージ", "こんにちは"]))
        XCTAssertTrue(AgentLoop.shows("안녕하세요", ["안녕하세요 |"]))
        XCTAssertFalse(AgentLoop.shows("안녕하세요", ["메시지"]))
        let long = "東京駅の近くでおすすめのラーメン屋さんを教えてください"
        XCTAssertTrue(AgentLoop.shows(long, ["東京駅の近くでおすすめの", "ラーメン屋さんを教えてください"]))
        XCTAssertFalse(AgentLoop.shows("", ["anything"]))
    }

    func testCurrentAppIsTheLastOpenedUntilHome() {
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        XCTAssertNil(agent.currentApp)
        agent.openedAtStart = "LINE"
        XCTAssertEqual(agent.currentApp, "LINE")
        agent.record(nil, ["action": .str("open"), "app": .str("Notes"), "opened": .str("not_found")])
        XCTAssertEqual(agent.currentApp, "LINE")
        agent.record(nil, ["action": .str("open"), "app": .str("KakaoTalk"), "opened": .str(OpenResult.opened.rawValue)])
        agent.record(nil, ["action": .str("tap"), "x": .int(500), "y": .int(500)])
        XCTAssertEqual(agent.currentApp, "KakaoTalk")
        agent.record(nil, ["action": .str("home")])
        XCTAssertNil(agent.currentApp)
    }

    func testHomeScreenOnlyWhenNoSchemeOpenedTheApp() {
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        agent.startsOnHome = true
        XCTAssertTrue(agent.homeAtStart)
        agent.openedAtStart = "WeChat"
        XCTAssertFalse(agent.homeAtStart)
    }

    func testHomeIconSpotIsAboveTheOnlyLabel() {
        let size = CGSize(width: 1000, height: 2000)
        let lines: [(text: String, box: [Int])] = [("微信", [400, 800, 600, 840]), ("备忘录", [100, 800, 300, 840])]
        let p = AgentLoop.homeIconSpot(lines, labels: ["微信", "WeChat"], size: size)
        XCTAssertEqual(p?.x ?? 0, 0.5, accuracy: 0.001)
        XCTAssertEqual(p?.y ?? 0, (800 - 1.5 * 40) / 2000, accuracy: 0.001)
        // the name twice (a widget, a folder): Spotlight decides
        let twice = lines + [("微信", [400, 1200, 600, 1240])]
        XCTAssertNil(AgentLoop.homeIconSpot(twice, labels: ["微信"], size: size))
        XCTAssertNil(AgentLoop.homeIconSpot(lines, labels: ["淘宝"], size: size))
    }

    func testTheSecondAskIsLeftOutOfTheStuckCount() {
        XCTAssertTrue(StuckGuard.repeatHold(RepeatGuard.insist("tap")))
        XCTAssertNil(RepeatGuard.first([["action": .str("done")]]))
        XCTAssertEqual(RepeatGuard.first([["action": .str("plan")], ["action": .str("tap")]])?["action"]?.str, "tap")
    }
}

final class AlreadyOpenTests: XCTestCase {
    private func opened(_ app: String, _ result: OpenResult = .opened) -> JObject {
        ["action": .str("open"), "app": .str(app), "opened": .str(result.rawValue)]
    }

    func testInsideTheAppItOpenedNothingIsSent() {
        let steps = [opened("美团外卖"), ["action": .str("tap"), "x": .int(1), "y": .int(2)], ["action": .str("back")]]
        XCTAssertTrue(AlreadyOpen.holds("美团外卖", steps))
        XCTAssertTrue(AlreadyOpen.holds("Meituan Waimai", steps), "another name of the same app")
    }

    func testAfterHomeOrAnotherAppItOpens() {
        XCTAssertFalse(AlreadyOpen.holds("美团外卖", [opened("美团外卖"), ["action": .str("home")]]))
        XCTAssertFalse(AlreadyOpen.holds("美团外卖", [opened("美团外卖"), opened("微信")]))
        XCTAssertFalse(AlreadyOpen.holds("备忘录", [opened("备忘录"), ["action": .str("tap")], ["action": .str("switch")]]),
                       "the app switcher may have put another app in front")
        XCTAssertFalse(AlreadyOpen.holds("美团外卖", [opened("美团外卖", .notOpened)]))
        XCTAssertFalse(AlreadyOpen.holds("美团外卖", []))
    }

    func testAskedTwiceInARowItReallyOpens() {
        XCTAssertFalse(AlreadyOpen.holds("美团外卖", [opened("美团外卖"), opened("美团外卖", .already)]))
    }

    /// 2026-12-03: a Xianyu task linked over to Taobao; with taps between the opens, "already open" came 13 times.
    func testAlreadyOpenIsSaidOncePerRealOpen() {
        let tap: JObject = ["action": .str("tap"), "x": .int(500), "y": .int(500)]
        XCTAssertTrue(AlreadyOpen.holds("闲鱼", [opened("闲鱼"), tap]), "first ask after a tap: still the cached open")
        XCTAssertFalse(AlreadyOpen.holds("闲鱼", [opened("闲鱼"), tap, opened("闲鱼", .already), tap]),
                       "asked again after an already-open: opened for real")
        XCTAssertTrue(AlreadyOpen.holds("闲鱼", [opened("闲鱼", .already), tap, opened("闲鱼"), tap]),
                      "a real open after it arms it again")
    }

    /// 2026-12-05: "already open (this screen is one of its pages)" over Safari, WeChat and the Home Screen kept the
    /// model from opening the app. The result gives the steps' word and leaves the call to the model, who sees the screen.
    @MainActor func testAlreadyOpenLetsTheModelOpenAgainWhenTheScreenIsAnotherApp() {
        let said = AgentLoop.effect(["changed": .bool(false), "app": .str("WhatsApp"), "opened": .str(OpenResult.already.rawValue)])
        XCTAssertFalse(said.contains("this screen is one of its pages"), said)
        XCTAssertTrue(said.contains("`open WhatsApp` again"), said)
        XCTAssertTrue(said.contains("nothing was sent"), said)
    }

    /// Right after "opened" the model asks again (by another name): it does not see the app, so it is opened for real.
    func testAskedAgainRightAfterOpenedItReallyOpens() {
        XCTAssertFalse(AlreadyOpen.holds("Reminders", [opened("提醒事项")]))
        XCTAssertFalse(AlreadyOpen.holds("提醒事项", [opened("提醒事项")]))
    }

    /// 2026-11-27, case 11: Notes stuck on "Searching.."; the run waited 9 min in silence. After 60 s of waits with the
    /// loading words still up, it stops and says why, in the goal's language.
    func testWaitingOnAStuckLoadingScreenStopsAndSaysWhy() {
        func step(_ name: String, _ t: Double) -> JObject { ["action": .str(name), "t": .num(t)] }
        let steps = [step("type", 0), step("key", 2), step("wait", 10), step(RepeatGuard.action, 30), step("wait", 40), step("wait", 70)]
        XCTAssertEqual(LoadingGuard.waitingSince(steps), 10)
        let wait: [JObject] = [["action": .str("wait")]]
        XCTAssertTrue(LoadingGuard.due(wait, after: steps, now: 71))
        XCTAssertFalse(LoadingGuard.due(wait, after: steps, now: 69), "under a minute of waiting")
        XCTAssertFalse(LoadingGuard.due([["action": .str("tap"), "x": .int(1), "y": .int(1)]], after: steps, now: 200))
        XCTAssertNil(LoadingGuard.waitingSince([step("wait", 0), step("tap", 5)]), "the last move was not a wait")
        XCTAssertEqual(LoadingGuard.loading(["All Accounts", "Searching..", "Q harness"]), "Searching..")
        XCTAssertEqual(LoadingGuard.loading(["正在加载…"]), "正在加载…")
        XCTAssertNil(LoadingGuard.loading(["How we cut loading time in half on every page of our site"]))
        let zh = LoadingGuard.reason(app: "备忘录", shown: "Searching..", seconds: 61, goal: "打开备忘录，搜索“harness”")
        XCTAssertTrue(zh.contains("「备忘录」") && zh.contains("61 秒") && zh.contains("重新打开"))
        XCTAssertTrue(LoadingGuard.reason(app: nil, shown: "Loading", seconds: 60, goal: "Search Notes").hasPrefix("The app stayed on"))
    }

    /// 2026-11-27, case 13: the done answer was the model's deliberation, a count of 2 and then 3. Held once.
    func testADoneThatThinksAloudIsAskedForTheAnswerAlone() {
        let rambling: [JObject] = [["action": .str("done"), "answer": .str("I see Reminders and 任务, 2 lists. But wait — Recently Deleted too. Let me read again: I should report 3.")]]
        XCTAssertTrue(DeliberationGuard.rambling(rambling, after: []))
        XCTAssertFalse(DeliberationGuard.rambling(rambling, after: [["action": .str(RepeatGuard.action), "reason": .str(DeliberationGuard.reason)]]),
                       "the second done stands")
        XCTAssertFalse(DeliberationGuard.rambling([["action": .str("done"), "answer": .str("共有 2 个列表：Reminders、任务")]], after: []))
        XCTAssertFalse(DeliberationGuard.thinking("Your table is booked; the restaurant will hold it 15 minutes."))
        XCTAssertTrue(DeliberationGuard.thinking("找到 3 条。等等，第三条是旧的，我应该只算 2 条。"))
    }

    /// 2026-11-27, case 43: a video opened against "不要播放" played on into the next runs. Only such goals pause it.
    func testOnlyAGoalThatSaysNotToPlayStopsOtherAppsSound() {
        XCTAssertTrue(MediaStop.forbidsPlaying("打开哔哩哔哩，在首页热门里找到排第一的视频，告诉我标题和播放量（不要播放）"))
        XCTAssertTrue(MediaStop.forbidsPlaying("Open YouTube and tell me the top video, don't play it"))
        XCTAssertFalse(MediaStop.forbidsPlaying("打开汽水音乐，播放周杰伦的歌"))
    }
}
