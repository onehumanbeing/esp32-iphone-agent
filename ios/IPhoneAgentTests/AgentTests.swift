import ImageIO
import XCTest
@testable import IPhoneAgent

/// Port of server/tests/test_agent.py.
@MainActor final class AgentTests: XCTestCase {
    override func setUp() { super.setUp(); WaitFor.plainMost = 0.6 }  // the fake screen never changes by itself
    override func tearDown() { WaitFor.plainMost = WaitFor.most; super.tearDown() }

    /// 2026-11-26: a plain `wait` on a loaded page that never moved took the whole 15 s, twice in a run.
    func testPlainWaitOnAScreenWhereNothingMovesEndsAfterStillEnough() async throws {
        WaitFor.plainMost = 15
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        let began = now()
        let said = try await agent.waitForChange()
        XCTAssertLessThan(now() - began, WaitFor.stillEnough + 1.5)
        XCTAssertTrue(said?.contains("stood still") == true, said ?? "nil")
    }

    func testWirelessPointerLossPausesWithWorkingScreenAndControlLink() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        let agent = AgentLoop(phone: phone, screen: screen, actor: nil, planner: nil, trace: nil)
        var needsPointer = true
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: now(), needsPointer: needsPointer) }
        var stages: [Recovery.Part] = []
        agent.onRecover = { stage in
            if let stage {
                stages.append(stage.part)
                needsPointer = false
            }
        }
        var restored = false
        agent.restore = { restored = true }
        let waited = try await agent.waitForScreen(poll: 0.01, deadline: now() + 2)
        XCTAssertNotNil(waited)
        XCTAssertEqual(stages, [.pointer])
        XCTAssertTrue(restored)
        XCTAssertTrue(phone.calls.isEmpty)
    }

    func testReconnectDuringHTTPDiscardsOldCoordinatesAndRestoresBeforeLookingAgain() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        let device = try XCTUnwrap(phone.device as? FakeDevice)
        let oldFrame = screen.frame, freshFrame = Data([2])
        let model = FakeModel { call in
            if call == 1 {
                device.links += 1  // reconnect while the actor's HTTP request is outstanding
                return "THINK: old screen\nDO: tap 900 900"
            }
            return "THINK: fresh screen\nDO: tap 100 200"
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        var restored = 0, calls: [ModelCall] = []
        agent.restore = {
            restored += 1
            screen.frame = freshFrame
            screen.updated = now()
        }
        agent.onModelCall = { calls.append($0) }
        _ = try await agent.step()
        XCTAssertEqual(restored, 1)
        XCTAssertEqual(model.images, [oldFrame, freshFrame])
        XCTAssertEqual(phone.taps, [CGPoint(x: 0.1, y: 0.2)])
        XCTAssertEqual(calls.count, 2, "The discarded completed request still contributes usage")
        XCTAssertTrue(calls.allSatisfy { $0.reply != nil })
    }

    func testNetworkFailureAfterReconnectRestoresAndRetries() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        let device = try XCTUnwrap(phone.device as? FakeDevice)
        let model = ConnectionFailureModel { device.links += 1 }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        var restored = 0, calls: [ModelCall] = []
        agent.restore = { restored += 1; screen.frame = Data([3]); screen.updated = now() }
        agent.onModelCall = { calls.append($0) }
        let acts = try await agent.nextActions()
        XCTAssertEqual(model.calls, 2)
        XCTAssertEqual(restored, 1)
        XCTAssertEqual(acts.first?.act["action"], .str("wait"))
        XCTAssertEqual(calls.count, 2)
        XCTAssertNotNil(calls.first?.error)
        XCTAssertNotNil(calls.last?.reply)
    }

    func testLinkChangesAtActionGateCannotExecuteAcceptedOldReply() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        let device = try XCTUnwrap(phone.device as? FakeDevice)
        let actor = FakeModel { call in
            call == 1 ? "THINK: old screen\nDO: tap 900 900"
                : call == 2 ? "THINK: fresh screen\nDO: tap 100 200" : "THINK: done\nDO: done ok"
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        var gates = 0, restored = 0
        agent.gate = {
            gates += 1
            if gates == 2 { device.links += 1 }  // the look, then its first action gate
        }
        agent.restore = { restored += 1; screen.frame = Data([4]); screen.updated = now() }
        await agent.run()
        XCTAssertEqual(restored, 1)
        XCTAssertEqual(phone.taps, [CGPoint(x: 0.1, y: 0.2)])
        XCTAssertEqual(agent.steps.last?["action"], .str("done"))
    }

    func testCancelledRequestRecoveryDoesNotWaitForTheBoard() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        let device = try XCTUnwrap(phone.device as? FakeDevice)
        let replied = expectation(description: "Old response returned after the board disconnected")
        let actor = FakeModel { _ in
            device.connected = false
            replied.fulfill()
            return "THINK: stale\nDO: tap 900 900"
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: actor, trace: nil)
        let query = Task { try await agent.nextActions() }
        await fulfillment(of: [replied], timeout: 1)
        query.cancel()
        do { _ = try await query.value; XCTFail("Recovery must observe cancellation") }
        catch { XCTAssertTrue(error is CancellationError) }
        XCTAssertTrue(phone.calls.isEmpty)
    }

    func testRepeatedReconnectsShareOneRecoveryDeadline() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        let device = try XCTUnwrap(phone.device as? FakeDevice)
        let actor = FakeModel { _ in
            device.links += 1
            return "THINK: stale\nDO: tap 900 900"
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: actor, trace: nil)
        agent.recoveryLimit = 0.02
        agent.restore = { screen.frame = Data([5]); screen.updated = now() }
        do { _ = try await agent.nextActions(); XCTFail("Flapping must not retry forever") }
        catch { XCTAssertTrue(error is BlindError) }
        XCTAssertLessThanOrEqual(actor.prompts.count, 2)
        XCTAssertTrue(phone.calls.isEmpty)
    }

    func testTimeoutRetriesOnceAndChecksGateAgain() async throws {
        let model = TimeoutModel(failures: 1)
        let agent = AgentLoop(phone: nil, screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        var gates = 0
        var retryShown = false
        agent.gate = { gates += 1 }
        agent.onDoing = { if case .retrying = $0 { retryShown = true } }
        let acts = try await agent.nextActions()
        XCTAssertEqual(model.calls, 2)
        XCTAssertEqual(gates, 2)
        XCTAssertTrue(retryShown)
        XCTAssertEqual(acts.first?.act["action"], .str("wait"))
    }

    func testTimeoutStopsAfterOneRetry() async {
        let model = TimeoutModel(failures: 10)
        let agent = AgentLoop(phone: nil, screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        do { _ = try await agent.nextActions(); XCTFail("Expected timeout") }
        catch { XCTAssertTrue(ModelRequestFailure.isTimeout(error)) }
        XCTAssertEqual(model.calls, 2)
        XCTAssertTrue(agent.steps.isEmpty)
    }

    func testActorShowsPendingThenReceiving() async throws {
        let model = ProgressModel()
        let agent = AgentLoop(phone: nil, screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        var states: [String] = []
        agent.onDoing = {
            switch $0 {
            case .waiting: states.append("waiting")
            case .planning: states.append("planning")
            case .thinking: states.append("thinking")
            default: break
            }
        }
        _ = try await agent.nextActions()
        XCTAssertEqual(states.first, "thinking", "Think from the start: no Wait/Think flip on a quick answer")
        XCTAssertFalse(states.contains("waiting"))
        XCTAssertEqual(states.last, "thinking")
        XCTAssertFalse(states.contains("planning"))
        XCTAssertNil(model.onProgress)
    }

    /// A done answer over several lines keeps all of them (2026-11-27, case 13: only "共有 2 个常规列表：" was kept);
    /// a THINK or DO line after it ends it, and the blank lines at the end go.
    /// A done that says the goal could not be done is a fail (2026-11-27, cc19dc69: counted as succeeded); a fact found
    /// that says "can't" stays a done.
    func testADoneThatSaysItCouldNotIsAFail() throws {
        let acts = try Actions.parseActions("THINK: no way in\nDO: done 账户按钮点不到，其他 App 也打不开，无法完成查看物流")
        XCTAssertEqual(acts[0]["action"]?.str, "fail")
        XCTAssertEqual(acts[0]["reason"]?.str, "账户按钮点不到，其他 App 也打不开，无法完成查看物流")
        XCTAssertNil(acts[0]["answer"])
        let fact = try Actions.parseActions("THINK: read it\nDO: done 这件商品不支持七天无理由退货")
        XCTAssertEqual(fact[0]["action"]?.str, "done")
        XCTAssertEqual(try Actions.parseActions("DO: done I couldn't open the app")[0]["action"]?.str, "fail")
        // 2026-11-28: "未能继续" slipped through as a done
        XCTAssertEqual(try Actions.parseActions("DO: done 已保存草稿。返回无法退出，未能继续处理剩下的项目")[0]["action"]?.str, "fail")
    }

    func testAMultiLineDoneAnswerKeepsItsLines() throws {
        let reply = "THINK: Read both lists.\nDO: done 共有 2 个列表：\n1. Reminders（0 条）\n2. 任务（5 条）\n\n\n"
        XCTAssertEqual(try Actions.parseActions(reply)[0]["answer"]?.str, "共有 2 个列表：\n1. Reminders（0 条）\n2. 任务（5 条）")
        XCTAssertEqual(try Actions.parseActions("THINK: Done.\nDO: done 好了\n\n").first?["answer"]?.str, "好了")
        let failed = try Actions.parseActions("THINK: Stuck.\nDO: fail 打不开：\n- 没装\nTHINK: x")
        XCTAssertEqual(failed[0]["reason"]?.str, "打不开：\n- 没装")
    }

    func testParseSingleAction() throws {
        let acts = try Actions.parseActions("THINK: The Search pill is visible, so I tap it.\nDO: tap 500 814")
        XCTAssertEqual(acts, [["thought": .str("The Search pill is visible, so I tap it."), "thought_zh": .str(""),
                               "action": .str("tap"), "x": .int(500), "y": .int(814)]])
        XCTAssertEqual(acts[0].keys, ["thought", "thought_zh", "action", "x", "y"])
    }

    func testParseSeveralActionsKeepsThoughtOnFirst() throws {
        let acts = try Actions.parseActions("THINK: Type and search.\nDO: type Whiteboard\nDO: key enter")
        XCTAssertEqual(acts.map { $0["action"]?.str }, ["type", "key"])
        XCTAssertEqual(acts[0]["text"], .str("Whiteboard"))
        XCTAssertEqual(acts[1]["combo"], .str("enter"))
        XCTAssertNil(acts[1]["thought"])
    }

    func testParseStopsWhereTheModelIsBlind() throws {
        let send = try Actions.parseActions("THINK: Focus, type, send.\nDO: tap 420 908\nDO: type 你好\nDO: tap 917 908")
        XCTAssertEqual(send.map { $0["action"]?.str }, ["tap", "type"])
        let search = try Actions.parseActions("THINK: Search.\nDO: tap 500 815\nDO: type Notes\nDO: key enter\nDO: tap 1 1")
        XCTAssertEqual(search.map { $0["action"]?.str }, ["tap", "type", "key"])
        let early = try Actions.parseActions("THINK: Check it.\nDO: wait\nTHINK: Sent.\nDO: done")
        XCTAssertEqual(early.map { $0["action"]?.str }, ["wait"])
        XCTAssertEqual(try Actions.parseActions("THINK: Sent.\nDO: done").map { $0["action"]?.str }, ["done"])
        let open = try Actions.parseActions("THINK: Bilibili.\nDO: open Bilibili\nDO: tap 1 1")
        XCTAssertEqual(open.map { $0["app"]?.str ?? $0["action"]?.str }, ["Bilibili"])
        let ime = try Actions.parseActions("THINK: English.\nDO: key cmd+a\nDO: key ctrl+space\nDO: type Hello")
        XCTAssertEqual(ime.map { $0["combo"]?.str ?? $0["action"]?.str }, ["cmd+a", "ctrl+space"])
    }

    func testParseCapsAtSixActions() throws {
        let reply = "THINK: draw\n" + (0..<10).map { "DO: tap \($0) \($0)" }.joined(separator: "\n")
        XCTAssertEqual(try Actions.parseActions(reply).count, 6)
    }

    func testParsePathAndCircle() throws {
        XCTAssertEqual(try Actions.parseCommand("path 100 200 300 400 500 600")["points"],
                       .arr([.arr([.int(100), .int(200)]), .arr([.int(300), .int(400)]), .arr([.int(500), .int(600)])]))
        XCTAssertEqual(try Actions.parseCommand("circle 500 450 200"),
                       ["action": .str("circle"), "x": .int(500), "y": .int(450), "r": .int(200)])
    }

    func testParseRejectsBadCommands() {
        for line in ["fly 1 2", "tap 500", "path 1 2 3"] {
            XCTAssertThrowsError(try Actions.parseCommand(line), line)
        }
    }

    func testParseRequiresADoLine() throws {
        XCTAssertThrowsError(try Actions.parseActions("THINK: I am not sure what to do."))
        // 2026-11-23: Qwen's "tap 发送" without quotes made the whole reply off-format, and it was asked again (5 s)
        let bare = try Actions.parseActions("THINK: send it.\n\nDO: type 七点之前到就行。\nDO: tap 发送")
        XCTAssertEqual(bare.first?["text"]?.str, "七点之前到就行。")
        XCTAssertEqual(try Actions.parseCommand("tap 发送")["text"]?.str, "发送")
        XCTAssertEqual(try Actions.parseCommand("tap 100 200")["x"]?.int, 100)
        let kept = try Actions.parseActions("DO: tap 100 200\nDO: frobnicate now")
        XCTAssertEqual(kept.count, 1, "the good line before an odd one stays")
    }

    func testParsePlanWithAndWithoutLanguages() {
        XCTAssertTrue(Actions.parsePlan("EN:\n1. Tap Search\nZH:\n1. 点搜索") == ("1. Tap Search", "1. 点搜索"))
        XCTAssertTrue(Actions.parsePlan("1. Tap Search") == ("1. Tap Search", "1. Tap Search"))
    }

    func testCircleIsClosedAndRoundOnATallScreen() {
        let aspect = 0.46  // width / height of a portrait iPhone frame
        let pts = circle(0.5, 0.5, 0.2, aspect: aspect)
        XCTAssertEqual(pts[0].x, pts.last!.x, accuracy: 1e-9)
        XCTAssertEqual(pts[0].y, pts.last!.y, accuracy: 1e-9)
        for p in pts {  // equal radius in pixels: y offsets shrink by the aspect ratio
            XCTAssertEqual(hypot(p.x - 0.5, (p.y - 0.5) / aspect), 0.2, accuracy: 1e-9)
        }
    }

    func testPreciseTapFlag() throws {
        XCTAssertEqual(try Actions.parseCommand("tap 120 640 precise"),
                       ["action": .str("tap"), "x": .int(120), "y": .int(640), "precise": .bool(true)])
        XCTAssertNil(try Actions.parseCommand("tap 120 640")["precise"])
    }

    // MARK: - beyond the Python tests

    func testHistoryIsFormattedLikePythonJSONDumps() async throws {
        let actor = FakeModel { _ in "THINK: ok\nDO: wait" }
        let agent = AgentLoop(phone: nil, screen: FakeScreen(), actor: actor, planner: actor, trace: nil)
        agent.steps = [
            ["t": .num(1), "shot": .bool(true), "action": .str("plan"), "plan": .str("1. x")],
            ["t": .num(2), "shot": .bool(true), "thought": .str("hi"), "action": .str("tap"), "x": .int(1), "y": .int(2),
             "think_s": .num(1.5), "changed": .bool(true)],
            ["t": .num(3), "shot": .bool(false), "action": .str("type"), "text": .str("café")],
        ]
        _ = try await agent.nextActions()
        XCTAssertTrue(actor.prompts[0].hasSuffix(
            "Recent actions:\n{\"action\": \"tap\", \"x\": 1, \"y\": 2} -> screen changed\n"
            + "{\"action\": \"type\", \"text\": \"caf\\u00e9\"}\n\n" + AgentLoop.replyFormat))
    }

    func testRunStopsAfterThreeErrorsInARow() async {
        let model = FakeModel { _ in "no action here" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: model, trace: nil)
        await agent.run()
        XCTAssertEqual(agent.steps.last?["action"], .str("fail"))
        XCTAssertEqual(agent.steps.last?["reason"], .str("3 errors in a row"))
    }

    func testRunStopsAtOnceWhenTheFreeLineEndsIt() async {
        let model = FakeModel { _ in "THINK: x\nDO: wait" }
        model.error = LLMError.trialRunEnded
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: model, trace: nil)
        await agent.run()
        XCTAssertEqual(model.prompts.count, 1)  // no retries: every further call would be refused too
        XCTAssertEqual(agent.steps.last?["action"], .str("error"))
    }

    func testStepTimingIsKeptForTheNextRequest() async {
        let model = FakeModel { n in n == 1 ? "THINK: home\nDO: home" : "THINK: there\nDO: done ok" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        await agent.run()
        let header = StepReport.shared.take()[StepReport.header] ?? ""
        XCTAssertTrue(header.hasPrefix("llm="), header)
        XCTAssertTrue(header.contains(",settle=") && header.contains(",mode=stream,gap="), header)
        XCTAssertFalse(StepWaits.moving)
    }

    func testRunFinishesOnDone() async {
        let model = FakeModel { n in n == 1 ? "THINK: home\nPLAN:\n1. Go home\nDO: home" : "THINK: there\nDO: done ok" }
        let phone = FakeGestures()
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        await agent.run()
        XCTAssertEqual(phone.calls, ["home"])
        XCTAssertEqual(agent.steps.map { $0["action"]?.str }, ["plan", "home", "done"])
        XCTAssertEqual(agent.plan, "1. Go home")
        XCTAssertEqual(agent.steps.last?["answer"], .str("ok"))
        XCTAssertTrue(model.prompts[0].contains("Plan:\n(none yet: write one)"))  // one call plans and acts
        XCTAssertTrue(model.prompts[1].contains("Plan:\n1. Go home\n\nRecent actions:"))  // the layout Jev reads
    }

    func testOnceEverythingIsCollectedThePhoneIsHandedBackAndTheResultWrittenWithoutIt() async throws {
        let task = "handback\(UUID().uuidString.prefix(6)) orders"
        let model = FakeModel { n in
            switch n {
            case 1: return "THINK: one\nDO: tap 500 500\nDO: note Shop A ¥5\nDO: progress 1/1 orders"
            case 2: return ##"THINK: write\##nDO: file {"command":"create","path":"README.md","file_text":"# Orders\n- Shop A ¥5"}"##
            case 3: return "THINK: look again\nDO: tap 500 500"
            default: return "THINK: there\nDO: done ok"
            }
        }
        let phone = FakeGestures()
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        var handed = 0
        agent.onHandBack = { handed += 1 }
        try agent.start(task)
        await agent.waitUntilStopped()
        let folder = try XCTUnwrap(agent.runFolder)
        defer { try? FileManager.default.removeItem(at: MemoryFiles.root.appendingPathComponent(folder)) }
        XCTAssertEqual(handed, 1)
        XCTAssertEqual(phone.calls.filter { $0.hasPrefix("tap") }.count, 1, "no gesture after the hand back")
        XCTAssertNotNil(model.images[1], "the round that turned to writing still had the screen")
        XCTAssertNil(model.images[2], "after the hand back: text only")
        XCTAssertTrue(model.prompts[2].contains("handed back"))
        XCTAssertTrue(agent.steps.contains { $0["reason"]?.str == HandBack.refusal })
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
        let dir = MemoryFiles.root.appendingPathComponent(folder)
        XCTAssertTrue(FileManager.default.fileExists(atPath: dir.appendingPathComponent("README.md").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: dir.appendingPathComponent("notes.md").path), "the README says it all")
        XCTAssertFalse(HandBack.starts(["file"], count: (1, nil)), "total unknown: keep the phone")
        XCTAssertFalse(HandBack.starts(["snap", "file"], count: (1, 1)))
    }

    func testAWriteUpThatNeverWritesLeavesTheNotesAsTheResult() async throws {
        let task = "handback\(UUID().uuidString.prefix(6)) orders"
        let model = FakeModel { n in
            n == 1 ? "THINK: one\nDO: note Shop A ¥5\nDO: progress 1/1 orders" : "THINK: hmm\nDO: tap 500 500"
        }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        try agent.start(task)
        await agent.waitUntilStopped()
        let folder = try XCTUnwrap(agent.runFolder)
        let dir = MemoryFiles.root.appendingPathComponent(folder)
        defer { try? FileManager.default.removeItem(at: dir) }
        XCTAssertTrue(agent.handedBack)
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
        let readme = try String(contentsOf: dir.appendingPathComponent("README.md"), encoding: .utf8)
        XCTAssertTrue(readme.contains("Shop A ¥5"))
        XCTAssertFalse(FileManager.default.fileExists(atPath: dir.appendingPathComponent("notes.md").path))
    }

    // MARK: - the model keeps its own plan

    /// A plain grey JPEG (Vision.changed needs a decodable frame).
    static func jpeg() -> Data {
        let ctx = CGContext(data: nil, width: 60, height: 130, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.setFillColor(CGColor(gray: 0.5, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: 60, height: 130))
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    func testPlanBlockParsing() {
        XCTAssertEqual(Actions.planBlock("THINK: a\nPLAN:\n1. Open Duolingo\n2. Answer until the results\nDO: open Duolingo"),
                       "1. Open Duolingo\n2. Answer until the results")
        XCTAssertEqual(Actions.planBlock("THINK: a\nPLAN: 1. One line\nDO: wait"), "1. One line")
        XCTAssertNil(Actions.planBlock("THINK: a\nDO: wait"))
        XCTAssertNil(Actions.planBlock("THINK: a\nPLAN:\nDO: wait"))
    }

    func testAPlanUpdateReplacesThePlanOnlyWhenItChanges() async throws {
        let model = FakeModel { n in
            n == 1 ? "THINK: lesson\nPLAN:\n1. Answer until the results screen\nDO: tap 1 2"
                : n == 2 ? "THINK: same\nPLAN:\n1. Answer until the results screen\nDO: tap 3 4" : "THINK: ok\nDO: wait"
        }
        let agent = AgentLoop(phone: nil, screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        agent.plan = "1. Open Duolingo\n2. Do one exercise"
        for _ in 0..<3 { _ = try await agent.nextActions() }
        XCTAssertEqual(agent.plan, "1. Answer until the results screen")
        XCTAssertEqual(agent.steps.filter { $0["action"]?.str == "plan" }.count, 1)
    }

    func testNoHarnessRuleOverridesTheModel() async throws {
        // the same move again after it changed nothing goes through: the model sees the result and decides
        let model = FakeModel { _ in "THINK: again, precisely\nDO: tap 500 921 precise" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        agent.steps = [["action": .str("tap"), "x": .int(500), "y": .int(921), "changed": .bool(false)],
                       ["action": .str("tap"), "x": .int(500), "y": .int(921), "changed": .bool(false)]]
        let acts = try await agent.nextActions()
        XCTAssertEqual(acts[0].act["action"], .str("tap"))
        XCTAssertEqual(model.prompts.count, 1)
    }

    /// 2026-11-06: the pointer landed 3% above the Search pill, outside the target's mask; the pointer alone
    /// read as "changed". Found where it really is, the tap reads as a miss.
    func testAPointerLandedOffTargetIsNotAScreenChange() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        screen.frame = v.screen(pointer: (249, 518))
        phone.onTap = { screen.frame = v.screen(pointer: (232, 852)) }
        phone.landed = v.p(232, 852)
        let model = FakeModel { _ in "THINK: Search\nDO: tap 500 814" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        agent.pointerAt = v.p(249, 518)
        _ = try await agent.step()
        XCTAssertEqual(agent.steps.last?["changed"], .bool(false))
        XCTAssertNotNil(agent.steps.last?["landed"])
        XCTAssertEqual(agent.pointerAt, v.p(232, 852))
        // new content still counts, with the pointer found
        let other = FakeGestures(), shown = FakeScreen()
        shown.frame = v.screen(pointer: (249, 518))
        other.onTap = { shown.frame = v.screen(pointer: (232, 852), checked: true) }
        other.landed = v.p(232, 852)
        let again = AgentLoop(phone: other, screen: shown, actor: FakeModel { _ in "THINK: x\nDO: tap 500 814" },
                              planner: nil, trace: nil)
        again.pointerAt = v.p(249, 518)
        _ = try await again.step()
        XCTAssertEqual(again.steps.last?["changed"], .bool(true))
    }

    /// 12-04 (13 Pro Notes; user runs: Clock's tab 45 off): with the look-ahead on, a pointer that landed just off
    /// the target shows in the target's box alone. That is no change: the landing is checked, the tap pressed again.
    func testWithTheLookAheadAPointerJustOffTheTargetIsNotAChange() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        screen.frame = v.screen(pointer: (249, 518))
        phone.onTap = { screen.frame = v.screen(pointer: (220, 879)) }  // 29 px left of the target, in its box
        phone.landed = v.p(220, 879)
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: Search\nDO: tap 500 814" },
                              planner: nil, trace: nil)
        agent.speculate = true
        agent.pointerAt = v.p(249, 518)
        _ = try await agent.step()
        agent.cancelSpeculative("test end")
        XCTAssertNotNil(agent.steps.last?["landed"], "the landing is checked \(agent.steps) \(phone.calls)")
        XCTAssertEqual(phone.aims.last, true, "pressed again with the pointer aimed")
    }

    func testATapTwiceIsOneAimAndASecondClickInPlace() async throws {
        XCTAssertEqual(try Actions.parseCommand("tap 348 395 twice")["count"], .int(2))
        XCTAssertEqual(try Actions.parseCommand("tap 350 750 hold")["hold"], .bool(true))
        XCTAssertNil(try Actions.parseCommand("tap 350 750")["hold"])
        XCTAssertEqual(try Actions.parseCommand("swipe 100 500 100 800 hold")["hold"], .bool(true))
        XCTAssertEqual(try Actions.parseCommand("switch")["action"], .str("switch"))
        XCTAssertNil(try Actions.parseCommand("tap 348 395")["count"])
        for reply in ["THINK: wave\nDO: tap 480 20 twice", "THINK: build\nDO: tap 348 395\nDO: tap 348 395"] {
            let phone = FakeGestures(), screen = FakeScreen()
            screen.frame = Self.jpeg()
            let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in reply }, planner: nil, trace: nil)
            _ = try await agent.step()
            XCTAssertEqual(Array(phone.calls.prefix(2)), ["tap", "click"], reply)  // the second is not aimed again
            XCTAssertEqual(phone.aims.first, false, reply)
        }
    }

    func testFlickReleasesWithoutEndHoldWhilePlainPathAndSwipeHold() async throws {
        let flickPath = try Actions.parseCommand("path 500 800 500 200 flick")
        XCTAssertEqual(flickPath["points"], .arr([.arr([.int(500), .int(800)]), .arr([.int(500), .int(200)])]))
        XCTAssertEqual(flickPath["flick"], .bool(true))

        let plainPath = try Actions.parseCommand("path 500 800 500 200")
        XCTAssertNil(plainPath["flick"])

        let flickSwipe = try Actions.parseCommand("swipe 500 800 500 200 flick")
        XCTAssertEqual(flickSwipe["flick"], .bool(true))
        XCTAssertNil(flickSwipe["hold"])

        let holdSwipe = try Actions.parseCommand("swipe 500 200 500 720 hold")
        XCTAssertEqual(holdSwipe["hold"], .bool(true))
        XCTAssertNil(holdSwipe["flick"])

        let phone = FakeGestures()
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        try await agent.perform(flickPath)
        try await agent.perform(plainPath)
        XCTAssertEqual(phone.drags.count, 2)
        XCTAssertEqual(phone.drags[0].points, [CGPoint(x: 0.5, y: 0.8), CGPoint(x: 0.5, y: 0.2)])
        XCTAssertFalse(phone.drags[0].hold)
        XCTAssertEqual(phone.drags[1].points, [CGPoint(x: 0.5, y: 0.8), CGPoint(x: 0.5, y: 0.2)])
        XCTAssertTrue(phone.drags[1].hold)

        try await agent.perform(flickSwipe)
        try await agent.perform(try Actions.parseCommand("swipe 500 800 500 200"))
        XCTAssertEqual(phone.swipes.count, 2)
        XCTAssertFalse(phone.swipes[0].hold)
        XCTAssertTrue(phone.swipes[1].hold)
    }

    func testHoldSwipeReachesPressDragUnclampedEvenInVideoFeedGoal() async throws {
        for span in [399, 401, 520, 599, 600, 601] {
            let phone = FakeGestures(), screen = FakeScreen()
            screen.frame = Self.jpeg()
            let reply = "THINK: move row\nDO: swipe 500 200 500 \(200 + span) hold"
            let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in reply }, planner: nil, trace: nil)
            agent.task = "watch videos"
            agent.scrollGain = 2
            _ = try await agent.step()
            XCTAssertEqual(phone.pressDrags.count, 1, "span \(span)")
            XCTAssertEqual(phone.pressDrags[0].from.x, 0.5, accuracy: 1e-9)
            XCTAssertEqual(phone.pressDrags[0].from.y, 0.2, accuracy: 1e-9)
            XCTAssertEqual(phone.pressDrags[0].to.x, 0.5, accuracy: 1e-9)
            XCTAssertEqual(phone.pressDrags[0].to.y, Double(200 + span) / 1000, accuracy: 1e-9, "span \(span)")
            XCTAssertNil(agent.steps.last?["result"], "span \(span)")
        }
    }

    func testATapThatChangedNothingIsPressedOnceMoreWithThePointerChecked() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.landed = CGPoint(x: 0.56, y: 0.5)  // seen, off the target
        screen.frame = Self.jpeg()  // the same before and after
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: Send\nDO: tap 500 500" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(phone.aims, [false, true])
        XCTAssertEqual(phone.taps, [CGPoint(x: 0.5, y: 0.5), CGPoint(x: 0.5, y: 0.5)])
        XCTAssertEqual(phone.calls.filter { $0 == "tap" || $0 == "slide" }, ["tap", "tap", "slide"],
                       "still nothing after the aimed press: one press with a slide (iOS 16 alert buttons)")
        XCTAssertEqual(agent.steps.last?["again"], .bool(true))
        XCTAssertEqual(agent.steps.last?["changed"], .bool(false))
        XCTAssertNil(Actions.key(agent.steps.last!)["again"])
        XCTAssertNil(Actions.key(agent.steps.last!)["slide"])
    }

    /// 2026-11-23, iPhone X: no frame came after a tap (video stuck); the blind second press hit WeChat's 发送 key.
    func testNoSecondPressWhenNoFrameCameSinceTheTap() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = Self.jpeg()
        screen.updated = 1  // a real feed whose last frame is from before the tap
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: WeChat\nDO: tap 500 500" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(phone.taps.count, 1)
        XCTAssertNil(agent.steps.last?["again"])
    }

    /// On our test phone, the search bar's tap opened the search page, but the video showed it late and the pointer
    /// was not found; the press again hit the page's voice-search button and the field lost its focus. With no newer
    /// frame to tell: not pressed again, and the model reads the effect as unknown rather than "no change".
    func testNoSecondPressWhenThePointerWasNotSeenAfterTheTap() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.landed = nil  // the landing check did not find the pointer
        screen.frame = Self.jpeg()
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: search\nDO: tap 350 572" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(phone.taps.count, 1)
        XCTAssertNil(agent.steps.last?["again"])
        XCTAssertNil(agent.steps.last?["still"])
        XCTAssertEqual(agent.steps.last?["noframe"], .bool(true))
    }

    /// The pointer not seen, but a frame taken after the check shows the page changed (it was only late): it landed.
    func testThePointerNotSeenAndANewerFrameChangedReadsAsLanded() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        phone.landed = nil
        screen.frame = v.screen()
        screen.freshFrames = [v.screen(button: true)]
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: search\nDO: tap 350 572" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(phone.taps.count, 1)
        XCTAssertNil(agent.steps.last?["again"])
        XCTAssertEqual(agent.steps.last?["changed"], .bool(true))
    }

    /// Our iPhone X, Safari's location alert: the pointer on its button was not found, and a newer frame still showed
    /// the alert. The frames are current, so the press again goes ahead (an alert needs it).
    func testThePointerNotSeenAndANewerFrameUnchangedIsPressedAgain() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        phone.landed = nil
        screen.frame = v.screen()
        screen.freshFrames = [v.screen()]
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: Allow\nDO: tap 500 500" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(agent.steps.last?["again"], .bool(true))
    }

    func testASecondPressThatWorksReadsAsChanged() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        screen.frame = v.screen()
        var presses = 0
        phone.landed = CGPoint(x: 0.56, y: 0.5)
        phone.onTap = { presses += 1; if presses == 2 { screen.frame = v.screen(button: true) } }
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: Open\nDO: tap 500 500" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(presses, 2)
        XCTAssertEqual(agent.steps.last?["changed"], .bool(true))
    }

    /// iOS 16 (1.0.21 gate, iPhone X): an alert's button ignores a still click with the pointer right on it; a press
    /// that slides a hair takes. The pointer is not moved again, so only the slide follows.
    func testAMissWithThePointerOnTheTargetIsPressedOnceMoreWithASlide() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.landed = CGPoint(x: 0.505, y: 0.495)
        screen.frame = Self.jpeg()
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: label\nDO: tap 500 500" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(phone.aims, [false], "no second aimed tap: the pointer is on the target")
        XCTAssertEqual(phone.calls.filter { $0 == "tap" || $0 == "slide" }, ["tap", "slide"])
        XCTAssertEqual(agent.steps.last?["slide"], .bool(true))
        XCTAssertEqual(agent.steps.last?["changed"], .bool(false))
    }

    func testASlideThatWorksReadsAsChanged() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        phone.landed = CGPoint(x: 0.505, y: 0.495)
        screen.frame = v.screen()
        phone.onSlide = { screen.frame = v.screen(button: true) }  // the alert's button took the slide
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: OK\nDO: tap 500 500" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(phone.calls.filter { $0 == "slide" }.count, 1)
        XCTAssertEqual(agent.steps.last?["changed"], .bool(true))
    }

    func testTheSlideMovesDownAndBack() {
        XCTAssertEqual(Pointer.slideMoves(nil).0, "move 0 3")
        XCTAssertEqual(Pointer.slideMoves(nil).1, "move 0 -3")
        XCTAssertEqual(Pointer.slideMoves((100, 200)).0, "abs 100 \(200 + Pointer.absoluteStill)")
        XCTAssertEqual(Pointer.slideMoves((100, 200)).1, "abs 100 200")
        XCTAssertEqual(Pointer.slideMoves((5, Pointer.absoluteSpan.h)).0, "abs 5 \(Pointer.absoluteSpan.h)", "never past the edge")
    }

    func testAConfirmedTapIsNeverPressedTwice() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = Self.jpeg()  // the same before and after
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: Send\nDO: tap 500 500" },
                              planner: nil, trace: nil)
        agent.steps = [["action": .str("confirm"), "reason": .str("send the message")],
                       ["action": .str("confirmed"), "reason": .str("the user said yes, do it now: send the message")]]
        _ = try await agent.step()
        XCTAssertEqual(phone.aims, [false])
        XCTAssertEqual(agent.steps.last?["changed"], .bool(false))
        XCTAssertNil(agent.steps.last?["again"])
    }

    func testATargetThatMovedByItselfIsNotPressedAgain() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        let seen = v.screen(spinner: 230)
        screen.frame = seen
        var looked = false
        let model = FakeModel { _ in
            looked = true
            return "THINK: bar\nDO: tap 720 289"  // on the bar (x 300-420, y 300-324 of 498 x 1080)
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        agent.onDoing = { if case .acting = $0, looked { screen.frame = v.screen(spinner: 90) } }  // moved while the model looked
        phone.onTap = { screen.frame = v.screen(spinner: 160) }
        _ = try await agent.step()
        // the first tap's target changed while the model looked: one more look, nothing pressed (2026-11-27)
        XCTAssertEqual(phone.aims, [])
        XCTAssertEqual(agent.steps.last?["action"], .str("stale_look"))
        looked = false
        agent.onDoing = { if case .acting = $0, looked { screen.frame = v.screen(spinner: 230) } }  // still moving
        _ = try await agent.step()  // looked at once more, then tapped even though it moves by itself: never a loop
        XCTAssertEqual(phone.aims, [false])
        XCTAssertEqual(agent.steps.last?["changed"], .bool(false))
    }

    /// 12-04 (WePoker): a countdown ring around the target kept changing; the first tap was cancelled for a whole new
    /// look. A target that changes again a moment later is tapped as looked.
    func testATargetThatKeepsChangingByItselfIsTappedWithoutAnotherLook() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        screen.frame = v.screen(spinner: 230)
        var looks = 0
        let model = FakeModel { _ in looks += 1; return "THINK: bar\nDO: tap 720 289" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        agent.onDoing = {
            guard case .acting = $0, looks == 1, screen.updated == 0 else { return }
            screen.frame = v.screen(spinner: 90)
            Task { @MainActor in  // the next frames: still turning
                try? await Task.sleep(nanoseconds: 250_000_000)
                screen.frame = v.screen(spinner: 160)
                screen.updated = now()
            }
        }
        phone.onTap = { screen.frame = v.screen(spinner: 200) }
        _ = try await agent.step()
        XCTAssertEqual(looks, 1)
        XCTAssertEqual(phone.aims.count, 1, "tapped in the same round")
        XCTAssertNotEqual(agent.steps.last?["action"], .str("stale_look"))
    }

    /// 12-04 user runs: Notes' drawing strokes ran under the AssistiveTouch button, only taps moved it aside. A
    /// stroke through the button moves it first (one drag), then draws (another).
    func testAStrokeIsDrawnAtOnceWithTheSwitchOff() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = Self.jpeg(withAssistiveButtonAt: CGPoint(x: 0.89, y: 0.5))
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: draw\nDO: path 400 500 650 500 890 500" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(Array(phone.calls.prefix(1)), ["drag"], "\(phone.calls)")
        XCTAssertNotEqual(Array(phone.calls.prefix(2)), ["drag", "drag"], "off by default: no move-aside drag first")
    }

    func testAStrokeUnderTheAssistiveButtonMovesItFirst() async throws {
        UserDefaults.standard.set(true, forKey: "assistiveMoveAsideStrokes")
        defer { UserDefaults.standard.removeObject(forKey: "assistiveMoveAsideStrokes") }
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = Self.jpeg(withAssistiveButtonAt: CGPoint(x: 0.89, y: 0.5))
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "THINK: draw\nDO: path 400 500 650 500 890 500" },
                              planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(Array(phone.calls.prefix(2)), ["drag", "drag"], "\(phone.calls)")
        let away = FakeGestures()  // a stroke elsewhere: drawn at once
        let other = AgentLoop(phone: away, screen: screen, actor: FakeModel { _ in "THINK: draw\nDO: path 200 300 400 300 500 350" },
                              planner: nil, trace: nil)
        _ = try await other.step()
        XCTAssertEqual(away.calls.first, "drag")
        XCTAssertEqual(away.calls.filter { $0 == "drag" }.count, 1, "\(away.calls)")
    }

    static func jpeg(withAssistiveButtonAt at: CGPoint) -> Data {
        let w = 750, h = 1624, k = AssistiveButton.size, scale = 5
        let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.setFillColor(CGColor(gray: 0.95, alpha: 1)); ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        let raw = Data(base64Encoded: AssistiveButton.templateBase64)!
        for ty in 0..<k { for tx in 0..<k {
            ctx.setFillColor(CGColor(gray: Double(raw[ty * k + tx]) / 255, alpha: 1))
            let x = at.x * Double(w) + Double((tx - k / 2) * scale), y = (1 - at.y) * Double(h) - Double((ty - k / 2) * scale)
            ctx.fill(CGRect(x: x - 2.5, y: y - 2.5, width: Double(scale), height: Double(scale)))
        } }
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, [kCGImageDestinationLossyCompressionQuality: 0.95] as CFDictionary)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    /// Settings loaded its account row after the look and pushed the list down: the first tap is not sent onto
    /// the gap, the model looks again (2026-11-27).
    func testAFirstTapWhoseTargetMovedAfterTheLookIsNotSent() async throws {
        let v = VisionTests(), phone = FakeGestures(), screen = FakeScreen()
        screen.frame = v.screen()
        var looks = 0
        let model = FakeModel { _ in looks += 1; return "THINK: row\nDO: tap 500 463" }  // on the button (y 400-601 of 1080)
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        agent.onDoing = { if case .acting = $0, looks == 1 { screen.frame = v.screen(button: true) } }
        _ = try await agent.step()
        XCTAssertTrue(phone.taps.isEmpty)
        XCTAssertEqual(agent.steps.last?["action"], .str("stale_look"))
    }

    func testAMissedTapSaysWhereThePointerIs() async throws {
        let phone = FakeGestures()
        phone.landed = CGPoint(x: 0.5, y: 0.958)
        let screen = FakeScreen()
        screen.frame = Self.jpeg()  // a real picture, the same before and after the tap
        let model = FakeModel { _ in "THINK: Check\nDO: tap 500 921" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        _ = try await agent.step()  // the fake screen never changes
        XCTAssertEqual(agent.steps.last?["landed"], .arr([.int(500), .int(958)]))
        XCTAssertEqual(AgentLoop.effect(agent.steps.last!),
                       " -> screen did NOT change; the pointer is at 500 958 (37 below the target)")
        XCTAssertNil(Actions.key(agent.steps.last!)["landed"])
    }

    func testATapOnTheDynamicIslandIsMovedBelowItOrNotSent() async throws {
        let zone = IslandGuard.zone(top: 62, size: CGSize(width: 402, height: 874))!
        XCTAssertEqual(zone.minX, 180)
        XCTAssertEqual(zone.maxY, 75.5, accuracy: 0.1)
        var low: JObject = ["action": .str("tap"), "x": .int(400), "y": .int(70)]  // a search field right under the island
        XCTAssertNil(IslandGuard.apply(&low, zone: zone))
        XCTAssertEqual(low["y"], .int(84))
        XCTAssertNotNil(low["result"])
        var high: JObject = ["action": .str("tap"), "x": .int(500), "y": .int(30)]
        XCTAssertNotNil(IslandGuard.apply(&high, zone: zone))
        XCTAssertEqual(high["y"], .int(30))
        for (x, y) in [(100, 30), (900, 30), (500, 90)] {  // beside the island (the clock, battery), and below it
            var a: JObject = ["action": .str("tap"), "x": .int(x), "y": .int(y)]
            XCTAssertNil(IslandGuard.apply(&a, zone: zone))
            XCTAssertNil(a["result"])
        }
        var any: JObject = ["action": .str("tap"), "x": .int(500), "y": .int(30)]
        XCTAssertNil(IslandGuard.apply(&any, zone: nil), "no island on this iPhone")
        XCTAssertNil(IslandGuard.zone(top: 47, size: CGSize(width: 390, height: 844)), "a notch, not an island")
        XCTAssertNil(IslandGuard.zone(top: 20, size: CGSize(width: 375, height: 667)))
        XCTAssertNil(IslandGuard.zone(top: 0, size: CGSize(width: 874, height: 402)), "landscape")
    }

    func testTheLoopMovesOrHoldsTapsOnTheDynamicIsland() async throws {
        let phone = FakeGestures(), v = VisionTests(), screen = FakeScreen()
        screen.frame = v.screen()
        phone.onTap = { screen.frame = v.screen(button: true) }
        var reply = "THINK: field\nDO: tap 400 70"
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in reply }, planner: nil, trace: nil)
        agent.island = { IslandGuard.zone(top: 62, size: CGSize(width: 402, height: 874)) }
        _ = try await agent.step()
        XCTAssertEqual(phone.taps.first?.y ?? 0, 0.084, accuracy: 0.0001)
        reply = "THINK: island\nDO: tap 500 20"
        let sent = phone.taps.count
        _ = try await agent.step()
        XCTAssertEqual(phone.taps.count, sent, "not sent")
        XCTAssertTrue(agent.steps.last?["result"]?.str?.hasPrefix("not tapped") == true)
    }

    /// Pause holds at the gesture gate. Continue must not send a tap chosen for the screen from before the pause.
    func testPauseBeforeAChosenGestureDropsItAndLooksAgain() async throws {
        let phone = FakeGestures()
        let model = FakeModel { n in n == 1 ? "THINK: tap\nDO: tap 10 20\nDO: type hi" : "THINK: now\nDO: wait" }
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        var gestureGates = 0
        agent.gate = {
            guard agent.droppingChosenGesture else { return }  // a pause during the look does not drop the decision
            gestureGates += 1
            if gestureGates == 1 { agent.notePauseInterrupted() }
        }
        let dropped = try await agent.step()
        XCTAssertFalse(dropped)
        XCTAssertEqual(phone.calls, [])
        XCTAssertTrue(agent.steps.isEmpty)
        let looked = try await agent.step()
        XCTAssertFalse(looked)
        XCTAssertEqual(phone.calls, [])
        XCTAssertEqual(agent.steps.last?["action"]?.str, "wait")
    }

    /// The first gesture of a batch ran; a pause before the next one sends nothing further.
    func testPauseBetweenGesturesDropsTheRest() async throws {
        let phone = FakeGestures()
        let model = FakeModel { _ in "THINK: tap then type\nDO: tap 10 20\nDO: type hi" }
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: model, planner: nil, trace: nil)
        var gestureGates = 0
        agent.gate = {
            guard agent.droppingChosenGesture else { return }
            gestureGates += 1
            if gestureGates == 2 { agent.notePauseInterrupted() }
        }
        let dropped = try await agent.step()
        XCTAssertFalse(dropped)
        XCTAssertEqual(phone.calls, ["tap"])
        XCTAssertEqual(agent.steps.map { $0["action"]?.str }, ["tap"])
    }
}

// MARK: - fakes

/// A reply cut at its ceiling is asked once more with a larger one (2026-11-19: 1000 cut every README write).
@MainActor final class CutReplyTests: XCTestCase {
    func testACutReplyIsAskedOnceMoreWithMoreTokens() async {
        let model = FakeModel { n in n == 1 ? "1. go" : "THINK: x\nDO: done ok" }
        model.cutBelow = AgentLoop.cutRetryTokens
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: model, trace: nil)
        await agent.run()
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
        XCTAssertGreaterThanOrEqual(AgentLoop.maxTokens["actor"] ?? 0, 8000)
        XCTAssertEqual(model.budgets.filter { $0 == AgentLoop.cutRetryTokens }.count, model.budgets.count / 2)  // one retry per ask, no loop
    }
}

@MainActor final class FakeModel: ChatModel {
    let model = "fake"
    private(set) var prompts: [String] = []
    private(set) var images: [Data?] = []
    private let reply: (Int) -> String
    var tree: Data?  // the free line's handsy.tree on every reply
    var error: Error?  // thrown instead of a reply
    var cutBelow = 0  // replies asked with fewer max tokens end "length" (cut)
    private(set) var budgets: [Int] = []

    init(_ reply: @escaping (Int) -> String) { self.reply = reply }

    func chat(system: String, text: String, image: Data?, maxTokens: Int, temperature: Double) async throws -> ChatResult {
        prompts.append(text)
        images.append(image)
        budgets.append(maxTokens)
        if let error { throw error }
        var result = ChatResult(text: reply(prompts.count), firstToken: nil, total: 0)
        if maxTokens < cutBelow { result.finishReason = "length" }
        result.tree = tree
        return result
    }
}

@MainActor final class FakeScreen: ScreenSource {
    /// What the next reads of `live` return before it is `isLive` again (a picture that blinks between two checks).
    var liveReads: [Bool] = []
    private var isLive = true
    var live: Bool {
        get { liveReads.isEmpty ? isLive : liveReads.removeFirst() }
        set { isLive = newValue }
    }
    var frame: Data? = Data([0xff, 0xd8])
    var updated = 0.0
    var capturedAt = 0.0
    var aspect = 0.46
    var stale = false
    var geometry: ScreenGeometry?  // nil: an iPhone
    var behind = false
    /// Frames a fresh-frame fetch shows next, in order; none left: no newer frame (nil, as a source that can't tell).
    var freshFrames: [Data] = []
    /// Fresh-frame fetches asked (a snap on the real feed); `onFreshFrame` runs on each, before the frames above.
    var freshAsked = 0
    var onFreshFrame: (() -> Void)?
    func freshFrame() async -> Bool? {
        freshAsked += 1
        onFreshFrame?()
        guard !freshFrames.isEmpty else { return nil }
        frame = freshFrames.removeFirst()
        return true
    }
}

/// iPad: the model's frame coordinates become screen coordinates, a rotation drops a look, and an action whose frame
/// never came is "effect unknown". An iPhone (no geometry, never behind) is covered by every other AgentLoop test.
@MainActor final class IPadAgentTests: XCTestCase {
    override func setUp() { super.setUp(); WaitFor.plainMost = 0.6 }  // the fake screen never changes by itself
    override func tearDown() { WaitFor.plainMost = WaitFor.most; super.tearDown() }

    func testLandscapeLetterboxCoordinatesConvertBeforeTap() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.geometry = ScreenGeometry(screenAspect: 2, frameAspect: 0.5, orientation: 3)
        let actor = FakeModel { _ in "THINK: target\nDO: tap 500 450" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(phone.taps.first?.x ?? 0, 0.5, accuracy: 1e-9)
        XCTAssertEqual(phone.taps.first?.y ?? 0, 0.3, accuracy: 1e-9)
    }

    func testLetterboxPointIsRejectedInsteadOfClampedToTheScreenEdge() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.geometry = ScreenGeometry(screenAspect: 2, frameAspect: 0.5, orientation: 3)
        let actor = FakeModel { _ in "THINK: black bar\nDO: tap 500 10" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        do {
            _ = try await agent.step()
            XCTFail("a point on the black bar must be refused")
        } catch {}
        XCTAssertTrue(phone.taps.isEmpty)
    }

    func testGeometryChangeDuringTheModelReplyDiscardsItsCoordinates() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        let portrait = ScreenGeometry(screenAspect: 0.5, frameAspect: 0.5, orientation: 1)
        let landscape = ScreenGeometry(screenAspect: 2, frameAspect: 2, orientation: 3)
        screen.geometry = portrait
        let actor = FakeModel { call in
            if call == 1 {
                screen.geometry = landscape
                return "THINK: stale\nDO: tap 900 900"
            }
            return "THINK: fresh\nDO: tap 100 200"
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(actor.prompts.count, 2, "looked again after the rotation")
        XCTAssertEqual(phone.taps, [CGPoint(x: 0.1, y: 0.2)])
    }

    func testRotationAtTheActionGateCannotRunTheOldReply() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.geometry = ScreenGeometry(screenAspect: 0.5, frameAspect: 0.5, orientation: 1)
        let actor = FakeModel { _ in "THINK: stale\nDO: tap 500 500" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        var gates = 0
        agent.gate = {
            gates += 1
            if gates == 2 { screen.geometry = ScreenGeometry(screenAspect: 2, frameAspect: 2, orientation: 3) }
        }
        do {
            _ = try await agent.step()
            XCTFail("the old look must be invalidated")
        } catch {}
        XCTAssertTrue(phone.taps.isEmpty)
    }

    func testNoFrameAfterTheActionIsUnknownNotUnchanged() async throws {
        let screen = FakeScreen()
        screen.behind = true
        let model = FakeModel { n in n == 1 ? "THINK: open it\nDO: tap 500 500" : "THINK: wait\nDO: wait" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(agent.steps.last?["stale"], .bool(true))
        XCTAssertNil(agent.steps.last?["changed"])
        screen.behind = false
        _ = try await agent.step()
        let second = try XCTUnwrap(model.prompts.last)
        XCTAssertTrue(second.contains("-> no new screen image yet (effect unknown)"))
        XCTAssertFalse(second.contains("did NOT change"))
        XCTAssertTrue(second.contains(AgentLoop.staleNote) && second.hasSuffix(AgentLoop.replyFormat), "the note, then the reply format last")
        XCTAssertFalse(model.prompts[0].contains("Note: no new screen image"), "the first look follows no action")
        XCTAssertFalse(second.contains("\"stale\""), "the flag itself stays out of the history")
    }

    func testHomeAndBackMasksFollowTheLetterbox() {
        let geometry = ScreenGeometry(screenAspect: 2, frameAspect: 0.5, orientation: 3)
        let home = pointerPath(["action": .str("home")], geometry: geometry)
        XCTAssertEqual(home[0].y, geometry.contentRect.maxY - 0.005 * geometry.contentRect.height, accuracy: 1e-9)
        XCTAssertEqual(pointerPath(["action": .str("home")]), [CGPoint(x: 0.5, y: 0.995), CGPoint(x: 0.5, y: 0.6)])
        XCTAssertEqual(pointerPath(["action": .str("tap"), "x": .int(100), "y": .int(200)], geometry: geometry),
                       [CGPoint(x: 0.1, y: 0.2)], "model coordinates are frame coordinates already")
    }
}

@MainActor final class FakeDevice: HIDDevice {
    var links = 1
    var connected = true
    var sent: [String] = []
    var onSend: ((String) -> Void)?
    var reject: Set<String> = []  // commands answered like older firmware: "err unknown command"
    var refuse: ((String) -> Error?)?  // a board's own refusal, e.g. "err phone usb asleep (unlock the phone)"
    func send(_ command: String) async throws -> String {
        sent.append(command)
        onSend?(command)
        if let error = refuse?(command) { throw error }
        if reject.contains(command) || reject.contains(String(command.split(separator: " ").first ?? "")) {
            throw DeviceError(message: "err unknown command")
        }
        return ""
    }
    func waitConnected(_ timeout: TimeInterval) async -> Bool { connected }
}

@MainActor final class FakeGestures: Gestures {
    var device: HIDDevice = FakeDevice()
    var directTouch = false
    var calls: [String] = []
    var taps: [CGPoint] = []
    var aims: [Bool] = []
    var onTap: (() -> Void)?  // e.g. the screen shows the pointer where it landed
    var tapError: (() -> Error?)?  // the board refused the tap
    func tap(_ x: Double, _ y: Double, aim: Bool) async throws {
        calls.append("tap")
        if let error = tapError?() { throw error }
        aims.append(aim)
        taps.append(CGPoint(x: x, y: y))
        onTap?()
    }
    func clickAgain() async throws { calls.append("click") }
    var onSlide: (() -> Void)?
    func slideClick() async throws { calls.append("slide"); onSlide?() }
    func longPress(_ x: Double, _ y: Double) async throws { calls.append("longpress") }
    var pressDrags: [(from: CGPoint, to: CGPoint)] = []
    func pressDrag(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double) async throws {
        calls.append("pressdrag")
        pressDrags.append((CGPoint(x: x1, y: y1), CGPoint(x: x2, y: y2)))
    }
    func switchApp() async throws { calls.append("switch") }
    var swipes: [(from: CGPoint, to: CGPoint, hold: Bool)] = []
    func swipe(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double, hold: Bool) async throws {
        calls.append("swipe")
        swipes.append((CGPoint(x: x1, y: y1), CGPoint(x: x2, y: y2), hold))
    }
    var drags: [(points: [CGPoint], hold: Bool)] = []
    func drag(_ points: [CGPoint], hold: Bool) async throws {
        calls.append("drag")
        drags.append((points, hold))
    }
    var typeNote: String?
    func type(_ text: String) async throws -> String? { calls.append("type"); return typeNote }
    var typeRest: String?  // with typeNote: what the typer says may be pasted (HanTyper.Stop.rest)
    var onType: (() -> Void)?  // e.g. the screen changes once pinyin went out
    var typeUnsure = false  // the fast way typed it and could not read it back (HanTyper.Fast.trusted)
    var noPinyin = false  // with typeNote: no Pinyin keyboard reached (HanTyper.Stop.noPinyin)
    func typeStop(_ text: String) async throws -> HanTyper.Stop? {
        calls.append("type")
        onType?()
        if typeUnsure { return HanTyper.Stop(note: HanTyper.trustedNote, unsure: true) }
        return typeNote.map { HanTyper.Stop(note: $0, rest: typeRest, noPinyin: noPinyin) }
    }
    /// What `type` through the Manina keyboard gives (nil: not tried, as on a phone without it).
    var manina: ManinaTyper.Outcome?
    func typeThroughManina(_ text: String) async throws -> ManinaTyper.Outcome? {
        if manina != nil { calls.append("manina") }  // nil: no Manina keyboard, nothing touched
        return manina
    }
    var anyScript = false  // the Manina keyboard is ready (Pointer.typesAnyScript)
    var typesAnyScript: Bool { anyScript }
    var keys: [String] = []
    var onKey: ((String) -> Void)?  // e.g. the screen shows the pasted text after cmd+v
    func key(_ combo: String) async throws { calls.append("key"); keys.append(combo); onKey?(combo) }
    var homeAgain: [Bool] = []
    func goHome(again: Bool) async throws { calls.append("home"); homeAgain.append(again) }
    var homeMissed = false  // Pointer.checkedHome stayed in the app
    var openResult = OpenResult.opened
    var openResults: [OpenResult] = []  // one per open, then openResult
    func openApp(_ name: String) async throws -> OpenResult {
        calls.append("open \(name)")
        return openResults.isEmpty ? openResult : openResults.removeFirst()
    }
    func goBack() async throws { calls.append("back") }
    func reset() async throws { calls.append("reset") }
    var landed: CGPoint?
    func landing(_ x: Double, _ y: Double) async -> CGPoint? { landed }
    var pointerVisible: Bool?  // what a TouchCheck probe sees (nil = can't tell)
    var probes = 0
    func pointerSeen(near p: CGPoint) async -> Bool? { probes += 1; return pointerVisible }
}

@MainActor private final class ConnectionFailureModel: ChatModel {
    let model = "connection-failure-test"
    private(set) var calls = 0
    let onFirst: () -> Void
    init(_ onFirst: @escaping () -> Void) { self.onFirst = onFirst }
    func chat(system: String, text: String, image: Data?, maxTokens: Int, temperature: Double) async throws -> ChatResult {
        calls += 1
        if calls == 1 {
            onFirst()
            throw URLError(.networkConnectionLost)
        }
        return ChatResult(text: "THINK: new screen\nDO: wait", total: 0)
    }
}

@MainActor private final class TimeoutModel: ChatModel {
    let model = "timeout-test"
    let failures: Int
    var calls = 0
    init(failures: Int) { self.failures = failures }
    func chat(system: String, text: String, image: Data?, maxTokens: Int, temperature: Double) async throws -> ChatResult {
        calls += 1
        if calls <= failures { throw URLError(.timedOut) }
        return ChatResult(text: "THINK: look\nDO: wait", total: 0)
    }
}

@MainActor private final class ProgressModel: ChatModel, ModelProgressReporting {
    let model = "progress-test"
    var onProgress: ((ModelResponseProgress) -> Void)?
    func chat(system: String, text: String, image: Data?, maxTokens: Int, temperature: Double) async throws -> ChatResult {
        onProgress?(.waiting)
        onProgress?(.receiving)
        return ChatResult(text: "THINK: Wait for the screen\nDO: wait", total: 0)
    }
}
