import XCTest
@testable import IPhoneAgent

/// Saved intents as scripts: moves, AI sub-goals, notebook steps, steps for the user and `until` rounds.
@MainActor final class ScriptTests: XCTestCase {
    private func step(_ action: JObject, frame: Data? = nil) -> Replay.Step { .init(action: action, sure: true, frame: frame) }

    /// "Read every page until the end": an AI step and a read, again until the judge says yes. No planner call.
    func testUntilRepeatsTheScriptAndCollects() async {
        let model = FakeModel { n in
            switch n {
            case 1, 4: return "THINK: on the list\nDO: done list open"
            case 2: return "A\nB"
            case 3: return "NO, more below"
            case 5: return "B\nC"
            default: return "YES, the end of the list"
            }
        }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: model, trace: nil)
        agent.replay = Replay(steps: [step(["action": .str("ai"), "goal": .str("Show the next page")]),
                                      step(["action": .str("read"), "what": .str("titles")])],
                              until: "the list shows its end", maxLoops: 3)
        await agent.run()
        XCTAssertEqual(model.prompts.count, 6)
        XCTAssertEqual(agent.notebook.items, ["A", "B", "C"])
        XCTAssertEqual(agent.steps.last?["action"], .str("done"))
        XCTAssertEqual(agent.steps.last?["notebook"], .arr(["A", "B", "C"].map { .str($0) }))
        XCTAssertEqual(agent.steps.filter { $0["action"] == .str("ai done") }.count, 2)
    }

    func testUntilGivesUpAfterMaxLoops() async {
        let model = FakeModel { n in n % 2 == 1 ? "THINK: x\nDO: done ok" : "NO" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: model, trace: nil)
        agent.replay = Replay(steps: [step(["action": .str("ai"), "goal": .str("next page")])], until: "the end", maxLoops: 2)
        await agent.run()
        XCTAssertEqual(agent.steps.last?["action"], .str("fail"))
        XCTAssertEqual(agent.steps.last?["reason"], .str("still not true after 2 rounds: the end"))
    }

    /// In a script a missed move is done by the model, then the script goes on (a plain recording would hand
    /// over the whole task instead).
    func testAMissedMoveIsRepairedAndTheScriptGoesOn() async {
        let screen = FakeScreen(); screen.frame = ReplayTests.screen(CGRect(x: 0.3, y: 0.3, width: 0.5, height: 0.5))
        screen.freshFrames = [ReplayTests.screen(CGRect(x: 0.3, y: 0.3, width: 0.5, height: 0.5))]  // newer, unchanged
        let phone = ScriptedPhone { _ in }
        let model = FakeModel { n in
            switch n {
            case 1: return "THINK: the button moved\nDO: tap 100 500"
            case 2: return "THINK: did it\nDO: done ok"
            case 3: return "X"
            case 4: return "1. Check"
            default: return "THINK: all good\nDO: done finished"
            }
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil)
        let reference = ReplayTests.screen(CGRect(x: 0.1, y: 0.2, width: 0.4, height: 0.2))
        agent.replay = Replay(steps: [step(["action": .str("tap"), "x": .int(613), "y": .int(702), "label": .str("Send")], frame: reference),
                                      step(["action": .str("read"), "what": .str("the title")])])
        await agent.run()
        XCTAssertEqual(phone.taps, 2)  // the model's tap changed nothing on the still fake screen: pressed once more
        // 2026-11-13: in words, never its spot; it may skip the step
        XCTAssertTrue(model.prompts[0].contains("Recorded step 1 was: Tap \"Send\""), model.prompts[0])
        XCTAssertTrue(model.prompts[0].contains("say done to skip it"))
        XCTAssertFalse(model.prompts[0].contains("613"))
        XCTAssertFalse(agent.steps.contains { $0["action"]?.str == "plan" && ($0["plan"]?.str ?? "").contains("{") })
        XCTAssertEqual(agent.replay.missed, [0])
        XCTAssertEqual(agent.notebook.items, ["X"])
        XCTAssertEqual(agent.steps.last?["answer"], .str("finished"))
    }

    /// Issue #215: the repair went on and did the next recorded taps too; it says "through step 3" and the script
    /// resumes after them instead of looking for each one (~3.3 s of reads) and asking the model to skip it.
    func testARepairThatDidLaterStepsSkipsThem() async {
        let screen = FakeScreen(); screen.frame = ReplayTests.screen(CGRect(x: 0.3, y: 0.3, width: 0.5, height: 0.5))
        let phone = ScriptedPhone { _ in }
        let model = FakeModel { n in
            switch n {
            case 1: return "THINK: signed up through the whole flow\nDO: done signed up through step 3"
            case 2: return "X"
            case 3: return "1. Check"
            default: return "THINK: all good\nDO: done finished"
            }
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil)
        let reference = ReplayTests.screen(CGRect(x: 0.1, y: 0.2, width: 0.4, height: 0.2))
        agent.replay = Replay(steps: [step(["action": .str("tap"), "x": .int(500), "y": .int(300), "label": .str("免费抽")], frame: reference),
                                      step(["action": .str("tap"), "x": .int(500), "y": .int(800), "label": .str("我要报名")], frame: reference),
                                      step(["action": .str("tap"), "x": .int(500), "y": .int(900), "label": .str("确认报名")], frame: reference),
                                      step(["action": .str("read"), "what": .str("the result")])])
        await agent.run()
        XCTAssertTrue(model.prompts[0].contains("2) Tap \"我要报名\"; 3) Tap \"确认报名\""), model.prompts[0])
        XCTAssertEqual(phone.taps, 0)
        XCTAssertEqual(agent.steps.first { $0["action"] == .str("skipped") }?["reason"],
                       .str("recorded steps 2-3 done while repairing step 1"))
        XCTAssertEqual(agent.replay.missed, [0], "steps 2 and 3 were never looked for")
        XCTAssertEqual(agent.notebook.items, ["X"])
    }

    func testDoneThroughStaysWithinTheListedSteps() {
        XCTAssertEqual(AgentLoop.doneThrough("ok, through step 4", after: 2, last: 5), 4)
        XCTAssertEqual(AgentLoop.doneThrough("Through Step 3.", after: 2, last: 5), 3)
        XCTAssertNil(AgentLoop.doneThrough("done", after: 2, last: 5))
        XCTAssertNil(AgentLoop.doneThrough("through step 2", after: 2, last: 5), "not past the repaired step")
        XCTAssertNil(AgentLoop.doneThrough("through step 9", after: 2, last: 5), "only steps it was shown")
        let moves = [step(["action": .str("tap"), "label": .str("Open")]), step(["action": .str("tap"), "label": .str("Join")]),
                     step(["action": .str("ai"), "goal": .str("x")]), step(["action": .str("tap"), "label": .str("Done")])]
        XCTAssertEqual(AgentLoop.laterMoves(moves, after: 0), ["Tap \"Join\""], "stops at a step that is not a move")
        XCTAssertFalse(AgentLoop.repairGoal(["action": .str("tap")], 1, seen: "A").contains("through step"))
    }

    /// A manual step waits for the user; after they hand back, the script goes on.
    /// 2026-11-13: an unlabelled tap on a screen that differs, with no text near its spot on its own screen, is
    /// skipped in a script: its spot would hit something else (the U key, a group chat).
    func testAMissedTapNothingNamesIsSkippedInAScript() async {
        let screen = FakeScreen(); screen.frame = ReplayTests.screen(CGRect(x: 0.3, y: 0.3, width: 0.5, height: 0.5))
        let phone = ScriptedPhone { _ in }
        let model = FakeModel { n in
            switch n {
            case 1: return "X"
            case 2: return "1. Check"
            default: return "THINK: all good\nDO: done finished"
            }
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil)
        let reference = ReplayTests.screen(CGRect(x: 0.1, y: 0.2, width: 0.4, height: 0.2))
        agent.replay = Replay(steps: [step(["action": .str("tap"), "x": .int(613), "y": .int(702)], frame: reference),
                                      step(["action": .str("read"), "what": .str("the title")])])
        await agent.run()
        XCTAssertEqual(phone.taps, 0)
        XCTAssertEqual(agent.steps.first { $0["action"] == .str("skipped") }?["reason"],
                       .str("skipped recorded tap: screen differs, nothing names it"))
        XCTAssertEqual(agent.notebook.items, ["X"], "the script went on")
        XCTAssertFalse(model.prompts.contains { $0.contains("613") })
        XCTAssertEqual(agent.replay.missed, [0])
    }

    /// The model is told what a recorded step did, never where (2026-11-13).
    func testRecordedStepsAreWordsWithoutSpots() {
        let named: JObject = ["action": .str("tap"), "x": .int(613), "y": .int(702), "label": .str("文件传输助手")]
        let unnamed: JObject = ["action": .str("tap"), "x": .int(613), "y": .int(702)]
        XCTAssertEqual(Replay.words(named), "Tap \"文件传输助手\"")
        XCTAssertEqual(Replay.words(unnamed, seen: "Photo & Video"), "Tap \"Photo & Video\"")
        XCTAssertFalse(Replay.words(unnamed).contains { $0.isNumber })
        XCTAssertEqual(Replay.words(["action": .str("swipe"), "x1": .int(500), "y1": .int(800), "x2": .int(500), "y2": .int(200)]),
                       "Swipe up (the finger moves up: the content moves up, showing what is below)")
        XCTAssertTrue(Replay.words(["action": .str("swipe"), "x1": .int(500), "y1": .int(300), "x2": .int(500), "y2": .int(700)])
            .hasPrefix("Swipe down (the finger moves down"))
        let goal = AgentLoop.repairGoal(unnamed, 4, seen: "Photo & Video")
        XCTAssertTrue(goal.hasPrefix("Recorded step 4 was: Tap \"Photo & Video\"."))
        XCTAssertFalse(goal.contains("613") || goal.contains("{"))
        let hints = Replay(steps: [step(named), step(unnamed), step(["action": .str("type"), "text": .str("ok")])]).hints
        XCTAssertEqual(hints, ["Recorded step 1: Tap \"文件传输助手\"", "Recorded step 2: Tap an icon or picture (no text names it)",
                               "Recorded step 3: Type \"ok\""])
    }

    func testManualStepWaitsForTheUser() async {
        let model = FakeModel { n in n == 1 ? "1. Check" : "THINK: ok\nDO: done ok" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: model, trace: nil)
        var asked: [String] = []
        agent.onHelp = { reason in asked.append(reason); return .resume }
        agent.replay = Replay(steps: [step(["action": .str("manual"), "reason": .str("Log in")])])
        await agent.run()
        XCTAssertEqual(asked, ["Log in"])
        XCTAssertEqual(agent.steps.map { $0["action"]?.str }, ["help", "takeover", "done"])
    }

    func testOnlyNewStepKindsOrUntilMakeAScript() {
        XCTAssertFalse(Replay(steps: [step(["action": .str("tap"), "x": .int(1), "y": .int(1)]),
                                      step(["action": .str("note"), "text": .str("x")])]).isScript)
        XCTAssertTrue(Replay(steps: [step(["action": .str("ai"), "goal": .str("x")])]).isScript)
        XCTAssertTrue(Replay(steps: [], until: "done").isScript)
        XCTAssertFalse(Replay(steps: [], until: "  ").isScript)
    }
}
