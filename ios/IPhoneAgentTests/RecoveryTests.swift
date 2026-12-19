import UIKit
import XCTest
@testable import IPhoneAgent

@MainActor final class RecoveryTests: XCTestCase {
    private func link(_ connected: Bool = true, sta: Int? = 1, ap: String? = "streaming", net: String? = nil,
                      frameAt: Double = 0) -> Recovery.Link {
        Recovery.Link(connected: connected, sta: sta, ap: ap, net: net, frameAt: frameAt)
    }

    func testMirroringWithNoVideoIsCaughtOnlyWhenTheBoardHasNothing() {
        XCTAssertTrue(Recovery.noVideo(ap: "streaming", gop: 0, fps: 0, hasFrame: false))
        XCTAssertTrue(Recovery.noVideo(ap: "streaming", gop: 0, fps: nil, hasFrame: false))
        // a still screen: no new frames, but the board keeps the last picture
        XCTAssertFalse(Recovery.noVideo(ap: "streaming", gop: 48_000, fps: 0, hasFrame: false))
        XCTAssertFalse(Recovery.noVideo(ap: "streaming", gop: 0, fps: 0, hasFrame: true))
        XCTAssertFalse(Recovery.noVideo(ap: "connected", gop: 0, fps: 0, hasFrame: false))
        XCTAssertFalse(Recovery.noVideo(ap: "streaming", gop: nil, fps: 0, hasFrame: false))  // old firmware: unknown
        XCTAssertLessThanOrEqual(Recovery.noVideoAfter, 60)
        XCTAssertTrue(Recovery.noVideoReason.contains("Personal Hotspot"))
    }

    func testStagesAfterABoardReboot() {
        var r = Recovery(at: 100)
        XCTAssertEqual(r.next(link(false), at: 100), .wait(.init(part: .board, ask: false)))
        XCTAssertEqual(r.next(link(sta: 0, ap: "idle"), at: 107), .wait(.init(part: .hotspot, ask: false)))
        XCTAssertEqual(r.next(link(sta: 1, ap: "idle"), at: 133), .wait(.init(part: .mirroring, ask: false)))
        XCTAssertEqual(r.next(link(frameAt: 99), at: 140), .wait(.init(part: .frames, ask: false)),
                       "streaming, but no frame newer than the loss yet")
        XCTAssertEqual(r.next(link(frameAt: 141), at: 141), .live)
    }

    func testAUSBBoardUnpluggedFromThisIPhoneWaitsThenAsksToPlugItIn() {
        var usbOff = link(frameAt: 200)
        usbOff.usb = "off"  // powered elsewhere; mirroring still streams
        XCTAssertTrue(usbOff.inputGone)
        var r = Recovery(at: 100)
        XCTAssertEqual(r.next(usbOff, at: 100), .wait(.init(part: .cable, ask: false)))
        XCTAssertEqual(r.next(usbOff, at: 110), .wait(.init(part: .cable, ask: true)))
        XCTAssertEqual(Recovery.Stage(part: .cable, ask: true).status.minimal, "USB")
        var asleep = usbOff
        asleep.usb = "asleep"
        XCTAssertEqual(r.next(asleep, at: 111), .wait(.init(part: .locked, ask: false)), "asleep still means locked")
        usbOff.usb = "ok"
        XCTAssertEqual(r.next(usbOff, at: 112), .live)
        var wireless = link()
        wireless.usb = nil  // a wireless-HID board: its USB says nothing about this iPhone
        XCTAssertFalse(wireless.inputGone)
        XCTAssertTrue(Recovery.matches(Recovery.reason(.cable), .cable))
    }

    func testAsksOnlyAfterEachPartsQuietTime() {
        var r = Recovery(at: 0)
        XCTAssertEqual(r.next(link(sta: 0), at: 0), .wait(.init(part: .hotspot, ask: false)))
        XCTAssertEqual(r.next(link(sta: 0), at: 29), .wait(.init(part: .hotspot, ask: false)))
        XCTAssertEqual(r.next(link(sta: 0), at: 30), .wait(.init(part: .hotspot, ask: true)))
        XCTAssertEqual(r.next(link(ap: "idle"), at: 31), .wait(.init(part: .mirroring, ask: false)), "a new part starts quiet")
        XCTAssertEqual(r.next(link(ap: "idle"), at: 50), .wait(.init(part: .mirroring, ask: false)))
        XCTAssertEqual(r.next(link(ap: "idle"), at: 51), .wait(.init(part: .mirroring, ask: true)))
    }

    func testAsksAtOnceWhenTheBoardGetsNoAirPlayFrames() {
        var r = Recovery(at: 0)
        XCTAssertEqual(r.next(link(), at: 5), .wait(.init(part: .frames, ask: false)))
        var stalled = link()
        stalled.stalled = true
        XCTAssertEqual(r.next(stalled, at: 6), .wait(.init(part: .frames, ask: true)), "restarting mirroring is the only fix")
    }

    func testGivesUpAfterFiveMinutesNamingWhatIsMissing() {
        var r = Recovery(at: 0)
        XCTAssertEqual(r.next(link(ap: "idle"), at: 0), .wait(.init(part: .mirroring, ask: false)))
        XCTAssertEqual(r.next(link(ap: "idle"), at: 299), .wait(.init(part: .mirroring, ask: true)))
        guard case .giveUp(let reason) = r.next(link(ap: "idle"), at: 300) else { return XCTFail() }
        XCTAssertTrue(reason.contains("Screen Mirroring"))
    }

    func testConnectedMirroringWaitsForFreshImageWithoutAskingToStartMirroring() {
        var r = Recovery(at: 100)
        XCTAssertEqual(r.next(link(frameAt: 100), at: 100), .wait(.init(part: .frames, ask: false)))
        XCTAssertEqual(r.next(link(frameAt: 99), at: 119), .wait(.init(part: .frames, ask: false)))
        XCTAssertEqual(r.next(link(frameAt: 99), at: 120), .wait(.init(part: .frames, ask: true)))
        XCTAssertEqual(r.next(link(frameAt: 121), at: 121), .live)
        let pending = Recovery.Stage(part: .frames, ask: false)
        XCTAssertEqual(pending.status.minimal, "Frame")
        XCTAssertTrue(pending.status.full.contains("Mirroring is connected"))
        XCTAssertFalse(pending.line.contains("Start Screen Mirroring"))
        let asked = Recovery.Stage(part: .frames, ask: true)
        XCTAssertTrue(asked.line.contains("restart Screen Mirroring"))
        XCTAssertEqual(asked.status.short, "Mirror Again", "the island says what to do, not only \"Frame\"")
        XCTAssertTrue(asked.status.full.contains("restart Screen Mirroring"))
    }

    func testFrameWaitingHasItsOwnQuietWindowAfterMirroringConnects() {
        var r = Recovery(at: 0)
        XCTAssertEqual(r.next(link(ap: "idle"), at: 0), .wait(.init(part: .mirroring, ask: false)))
        XCTAssertEqual(r.next(link(ap: "idle"), at: 20), .wait(.init(part: .mirroring, ask: true)))
        XCTAssertEqual(r.next(link(frameAt: 0), at: 21), .wait(.init(part: .frames, ask: false)))
        XCTAssertEqual(r.next(link(frameAt: 0), at: 40), .wait(.init(part: .frames, ask: false)))
        XCTAssertEqual(r.next(link(frameAt: 0), at: 41), .wait(.init(part: .frames, ask: true)))
    }

    func testLanModeHotspotPartMeansTheBoardLeftTheWiFi() {
        var r = Recovery(at: 0)
        // LAN mode: sta 0 = the board lost the router, not the phone leaving a hotspot.
        XCTAssertEqual(r.next(link(sta: 0, net: "none"), at: 0), .wait(.init(part: .hotspot, ask: false, lan: true)))
        XCTAssertEqual(r.next(link(sta: 0, net: "none"), at: 30), .wait(.init(part: .hotspot, ask: true, lan: true)))
        let stage = Recovery.Stage(part: .hotspot, ask: true, lan: true)
        XCTAssertTrue(stage.line.contains("ESP32 Agent › Settings › Board"))
        XCTAssertFalse(stage.line.contains("Join the board's Wi-Fi"))
        XCTAssertTrue(Recovery.reason(.hotspot, lan: true).contains("the board"))
        XCTAssertTrue(Recovery.reason(.hotspot).contains(UIDevice.current.userInterfaceIdiom == .pad ? "the iPad" : "the iPhone"))  // its string catalog variant
        // The same stage without lan keeps the hotspot wording.
        XCTAssertTrue(Recovery.Stage(part: .hotspot, ask: true).line.contains("Join the board's Wi-Fi"))
    }

    func testTheStatusLabelsSayWhatIsMissing() {
        XCTAssertEqual(Recovery.Stage(part: .board, ask: false).status, .waitingForBoard)
        XCTAssertEqual(Recovery.Stage(part: .board, ask: true).line, IslandStatus.waitingForBoard.full)
        XCTAssertEqual(Recovery.Stage(part: .board, ask: false).status.minimal, "Board")
        XCTAssertEqual(Recovery.Stage(part: .hotspot, ask: false).status.minimal, "Wi-Fi")
        XCTAssertEqual(Recovery.Stage(part: .mirroring, ask: false).status.minimal, "Mirror")
        XCTAssertEqual(Recovery.Stage(part: .mirroring, ask: false).status.full, "Waiting for mirroring…")
        XCTAssertEqual(Recovery.Stage(part: .mirroring, ask: true).status.full, "Tap Screen Mirroring → ESP32 Agent to continue")
        for part in [Recovery.Part.board, .hotspot, .mirroring, .frames] {
            for ask in [false, true] {
                XCTAssertLessThanOrEqual(Recovery.Stage(part: part, ask: ask).status.short.count, IslandStatus.compactLimit)
            }
        }
    }

    func testRunPausesForALostScreenAndGoesOnFromTheSameStep() async {
        let screen = FakeScreen()
        let model = FakeModel { n in n == 1 ? "1. go home" : n == 2 ? "THINK: home\nDO: home" : "THINK: there\nDO: done ok" }
        let phone = FakeGestures()
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil)
        var stages: [Recovery.Stage?] = []
        var restored = 0
        var state = Recovery.Link(connected: true, sta: 1, ap: "idle", frameAt: 0)
        agent.link = { state }
        agent.onRecover = { stage in
            stages.append(stage)
            // the screen comes back once the run has paused for it: on the event, not after a guessed delay
            // (CI 2026-11-19: settling after the move outlasted a fixed 0.8 s, the look never saw the loss)
            guard stage != nil else { return }
            state = Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: now())
            screen.live = true
        }
        agent.restore = { restored += 1 }
        agent.onStep = {  // the link drops right after the first move
            guard agent.steps.last?["action"] == .str("home") else { return }
            screen.live = false
        }
        await agent.run()
        XCTAssertEqual(agent.steps.map { $0["action"]?.str }, ["home", "reconnected", "done"])
        XCTAssertEqual(stages, [Recovery.Stage(part: .mirroring, ask: false), nil])
        XCTAssertEqual(restored, 1)
        XCTAssertTrue(model.prompts[2].contains("the connection was lost and restored; re-check the screen"))
        XCTAssertFalse(model.prompts[1].contains("connection was lost"))
    }

    /// The picture drops between waitForScreen and the look (a BLE blink right after a check or a restore): the run
    /// goes back into the Recovery wait and on from the same step. It ended at once with the bare BlindError before.
    func testABlinkRightAfterTheWaitGoesBackIntoRecoveryInsteadOfEndingTheRun() async {
        let screen = FakeScreen()
        let model = FakeModel { _ in "THINK: there\nDO: done ok" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: nil, trace: nil)
        var state = Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: now())
        agent.link = { state }
        var stages: [Recovery.Stage?] = []
        agent.onRecover = { stage in
            stages.append(stage)
            guard stage != nil else { return }
            state = Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: now())
            screen.live = true
        }
        var restored = 0
        agent.restore = { restored += 1 }
        // live for the ask's own check and waitForScreen's, gone at the guard before the look and the next two checks
        // (the loop's and the wait's), then live again once Recovery has shown its stage
        screen.liveReads = [true, true, false, false, false]
        await agent.run()
        XCTAssertEqual(agent.steps.map { $0["action"]?.str }, ["reconnected", "done"])
        XCTAssertEqual(restored, 1)
        XCTAssertNotNil(stages.first ?? nil, "Recovery showed a stage")
    }

    /// A bare BlindError names its code path in run_end, so the daily can tell them apart.
    func testABareBlindEndSaysWhichPath() async {
        let model = FakeModel { _ in "THINK: x\nDO: done ok" }
        let agent = AgentLoop(phone: FakeGestures(), screen: nil, actor: model, planner: nil, trace: nil)
        await agent.run()
        XCTAssertEqual(agent.steps.last?["cause"], .str(BlindError.noScreen))
        let end = RunEnd(steps: agent.steps, moves: 0, calls: 0, firmware: nil)
        XCTAssertEqual(end.reason, .blindMirroring)
        XCTAssertEqual(end.json["error"] as? String, "blind_no_screen")
    }

    func testAStaleFrameIsFetchedAgainBeforeTheModelSeesIt() async {
        let screen = FakeScreen()
        screen.stale = true  // the stream broke after the last action; the shown frame is minutes old
        let model = FakeModel { _ in "THINK: there\nDO: done ok" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: model, trace: nil)
        var restoredBeforeAsking: Bool?
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: now()) }
        agent.restore = { restoredBeforeAsking = model.prompts.isEmpty; screen.stale = false }
        await agent.run()
        XCTAssertEqual(restoredBeforeAsking, true)
        XCTAssertEqual(agent.steps.map { $0["action"]?.str }, ["reconnected", "done"])
    }

    func testTapsAfterTheFirstInARoundFindThePointerBeforePressing() async {
        let screen = FakeScreen()
        screen.frame = AgentTests.jpeg()
        screen.freshFrames = [AgentTests.jpeg()]  // a newer frame, still unchanged: the frames are current
        var round = 0
        let model = FakeModel { _ in
            round += 1
            return round == 1 ? "THINK: pairs\nDO: tap 189 705\nDO: tap 484 705\nDO: tap 499 921" : "THINK: there\nDO: done ok"
        }
        let phone = FakeGestures()
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil)
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: now()) }
        await agent.run()
        XCTAssertEqual(Array(phone.aims.prefix(3)), [false, true, true])  // the Duolingo round of 2026-11-06 drifted 13% unseen
        XCTAssertEqual(phone.aims.count, 4)  // the last tap changed nothing (a still fake screen): pressed once more
    }

    func testARoundOfSeveralTapsLeavesTheNextStepToTheModel() async {
        let screen = FakeScreen()
        screen.frame = AgentTests.jpeg()
        var round = 0, held: [Bool] = []
        let model = FakeModel { _ in
            round += 1
            held.append(JevGate.hold)
            switch round {
            case 1: return "THINK: words\nPLAN:\n1. Tap Rice\n2. Tap and\nDO: tap 821 655\nDO: tap 175 655"
            case 2: return "THINK: check\nDO: tap 500 915"
            default: return "THINK: there\nDO: done ok"
            }
        }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: model, trace: nil)
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: now()) }
        await agent.run()
        XCTAssertEqual(held, [false, true, false])  // after the two-tap round only (Duolingo, 2026-11-07)
    }

    func testATapWhereTheLastOneWentFindsThePointerFirst() {
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: FakeModel { _ in "" }, planner: nil, trace: nil)
        agent.steps = [["action": .str("tap"), "x": .int(789), "y": .int(705), "changed": .bool(true)], ["action": .str("plan")]]
        XCTAssertTrue(agent.retaps(["action": .str("tap"), "x": .int(790), "y": .int(704)]))  // a miss the mascot hid
        XCTAssertFalse(agent.retaps(["action": .str("tap"), "x": .int(499), "y": .int(921)]))
        agent.steps.append(["action": .str("type"), "text": .str("water")])
        XCTAssertFalse(agent.retaps(["action": .str("tap"), "x": .int(789), "y": .int(705)]))
    }

    /// Two taps in a row that opened something the model backed out of at once: the next tap finds the pointer first.
    func testTapsUndoneByBackTwiceFindThePointerFirst() {
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: FakeModel { _ in "" }, planner: nil, trace: nil)
        let tap: JObject = ["action": .str("tap"), "x": .int(500), "y": .int(300), "changed": .bool(true)]
        let back: JObject = ["action": .str("back"), "changed": .bool(true)]
        agent.steps = [tap, back, tap]
        XCTAssertFalse(agent.backedOut, "once is a normal detour")
        agent.steps = [tap, back, ["action": .str("plan")], tap, back]
        XCTAssertTrue(agent.backedOut)
        agent.steps = [tap, back, ["action": .str("swipe")], back]
        XCTAssertFalse(agent.backedOut)
        var unchanged = tap
        unchanged["changed"] = .bool(false)
        agent.steps = [unchanged, back, tap, back]
        XCTAssertFalse(agent.backedOut, "a tap that changed nothing is checked already (missed)")
    }

    func testARunFromRunsIsRestoredWithItsLastPlan() {
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: FakeModel { _ in "" }, planner: nil, trace: nil)
        agent.restore(task: "Duolingo lesson", steps: [["action": .str("plan"), "plan": .str("1. Open it")],
                                                       ["action": .str("tap"), "x": .int(500), "y": .int(255)],
                                                       ["action": .str("plan"), "plan": .str("1. Tap START")]])
        XCTAssertEqual(agent.task, "Duolingo lesson")
        XCTAssertEqual(agent.steps.count, 3)
        XCTAssertEqual(agent.plan, "1. Tap START")
    }

    func testAResumedRunKeepsItsPlanAndStepsAndSaysItGoesOn() async throws {
        let screen = FakeScreen()
        screen.frame = AgentTests.jpeg()
        let model = FakeModel { _ in "THINK: lesson\nPLAN:\n1. Answer each exercise\nDO: fail stopped here" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: model, trace: nil)
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: now()) }
        try agent.start("Duolingo lesson")
        while agent.running { try await Task.sleep(nanoseconds: 20_000_000) }
        let before = agent.steps.count
        XCTAssertEqual(agent.plan, "1. Answer each exercise")
        try agent.start("Duolingo lesson", resume: true)
        agent.stop()
        XCTAssertEqual(agent.plan, "1. Answer each exercise")
        XCTAssertEqual(agent.steps.count, before + 1)
        XCTAssertEqual(agent.steps.last?["action"], .str("resumed"))
        while agent.running { try await Task.sleep(nanoseconds: 20_000_000) }
        try agent.start("Another task", resume: true)  // not this run's task: a fresh start
        agent.stop()
        XCTAssertFalse(agent.steps.contains { $0["action"] == .str("resumed") })
    }

    func testStoppedRunKeepsItsPlanStepsAndNotebookThroughCleanupAndContinue() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let trace = TraceStore(root: root), screen = FakeScreen()
        screen.frame = AgentTests.jpeg()
        let model = FakeModel { call in
            switch call {
            case 1: return "PLAN: 1. Collect titles\nDO: read titles\nDO: note checked first page\nDO: progress page 1 of 2"
            case 2: return "Alpha\nBeta"
            default: return "DO: done collected titles"
            }
        }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: nil, trace: trace)
        agent.onStep = { [weak agent] in
            if agent?.steps.last?["action"] == .str("progress") { agent?.stop() }
        }
        let entered = expectation(description: "已停止操作，正在收尾")
        var unblock: CheckedContinuation<Void, Never>?
        var cleanups = 0
        agent.beforeFinish = {
            cleanups += 1
            XCTAssertFalse(Task.isCancelled)
            if cleanups == 1 {
                await withCheckedContinuation { unblock = $0; entered.fulfill() }
                XCTAssertFalse(Task.isCancelled, "重复停止不能取消正在执行的收尾")
            }
        }

        try agent.start("Collect titles")
        await fulfillment(of: [entered], timeout: 5)
        guard let unblock else { agent.stop(); return }
        XCTAssertTrue(agent.running)
        XCTAssertThrowsError(try agent.start("Another task"))
        agent.stop()
        unblock.resume()
        await agent.waitUntilStopped()

        XCTAssertEqual(cleanups, 1)
        let stopped = agent.steps
        XCTAssertEqual(stopped.compactMap { $0["action"]?.str }, ["plan", "read", "note", "progress", "stopped"])
        let stored = try XCTUnwrap(RunStore.load(try XCTUnwrap(trace.dir)))
        XCTAssertEqual(stored.outcome, .stopped)
        XCTAssertEqual(stored.steps.map(\.name), stopped.compactMap { $0["action"]?.str })
        XCTAssertEqual(agent.task, "Collect titles")
        XCTAssertEqual(agent.plan, "1. Collect titles")
        XCTAssertEqual(agent.notebook.items, ["Alpha", "Beta"])
        XCTAssertEqual(agent.notebook.notes, ["checked first page"])
        XCTAssertEqual(agent.notebook.progress, "page 1 of 2")

        try agent.start("Collect titles", resume: true)
        await agent.waitUntilStopped()
        XCTAssertEqual(cleanups, 2)
        XCTAssertEqual(Array(agent.steps.prefix(stopped.count)), stopped)
        XCTAssertEqual(agent.steps.suffix(2).compactMap { $0["action"]?.str }, ["resumed", "done"])
        XCTAssertEqual(agent.steps.last?["notebook"], .arr([.str("Alpha"), .str("Beta")]))
        let prompt = try XCTUnwrap(model.prompts.last)
        for text in ["1. Collect titles", "Alpha", "Beta", "checked first page", "page 1 of 2"] {
            XCTAssertTrue(prompt.contains(text), "恢复时模型应取得保存的进度：\(text)")
        }
    }

    func testFailedRunInvokesCleanupAndKeepsItsRecordedReason() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let trace = TraceStore(root: root)
        let model = FakeModel { _ in "DO: fail button is missing" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: nil, trace: trace)
        var cleanups = 0
        agent.beforeFinish = { cleanups += 1 }
        try agent.start("Find button")
        await agent.waitUntilStopped()
        XCTAssertEqual(cleanups, 1)
        let run = try XCTUnwrap(RunStore.load(try XCTUnwrap(trace.dir)))
        XCTAssertEqual(run.outcome, .failed)
        XCTAssertEqual(run.steps.last?.action["reason"], .str("button is missing"))
        XCTAssertEqual(agent.steps.last?["action"], .str("fail"))
    }

    func testRunEndsWithAClearReasonWhenTheScreenNeverComesBack() async {
        let screen = FakeScreen()
        screen.live = false
        let model = FakeModel { _ in "1. go home" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: model, trace: nil)
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "idle", frameAt: 0) }
        agent.recoveryLimit = 0.3
        await agent.run()
        XCTAssertEqual(agent.steps.last?["action"], .str("fail"))
        XCTAssertEqual(agent.steps.last?["reason"], .str(Recovery.reason(.mirroring)))
        XCTAssertTrue(model.prompts.isEmpty, "the model never saw a stale screen")
    }

    func testConnectedMirroringWithoutFramesNeverQueriesTheModel() async {
        let screen = FakeScreen()
        screen.live = false
        let model = FakeModel { _ in "1. go home" }
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: model, planner: model, trace: nil)
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: 0) }
        agent.recoveryLimit = 0.3
        await agent.run()
        XCTAssertEqual(agent.steps.last?["action"], .str("fail"))
        XCTAssertEqual(agent.steps.last?["reason"], .str(Recovery.reason(.frames)))
        XCTAssertTrue(model.prompts.isEmpty)
    }

    /// Texts that point at the board in Screen Mirroring or Bluetooth use its own name, without the suffix.
    func testBoardFamilyName() {
        XCTAssertEqual(BoardName.family("ESP32 Agent 7C3E"), "ESP32 Agent")
        XCTAssertEqual(BoardName.family("Pocket 0a1F"), "Pocket")
        XCTAssertEqual(BoardName.family("ESP32 Agent"), "ESP32 Agent", "no suffix: kept whole")
        XCTAssertEqual(BoardName.family("Board Name"), "Board Name", "Name is not four hex digits")
        XCTAssertNil(BoardName.family(""))
    }

    func testDeletionMailCarriesTheInstallationID() {
        let url = TrialRecordsSection.mail("0a1b2c3d-0000-4000-8000-000000000001")
        XCTAssertEqual(url?.scheme, "mailto")
        XCTAssertTrue(url?.absoluteString.contains("0a1b2c3d-0000-4000-8000-000000000001") == true)
    }

    func testMirrorHintShowsInBluetoothModeAfterALongSessionUntilDismissed() {
        let long = MirrorHint.longSession
        var h = MirrorHint()
        h.status(streaming: true, frozen: false, at: 100)
        XCTAssertNil(h.trigger(ble: true, never: false, at: 100 + long - 1), "not long enough yet")
        XCTAssertEqual(h.trigger(ble: true, never: false, at: 100 + long), .long)
        XCTAssertNil(h.trigger(ble: false, never: false, at: 100 + long), "USB mode: no tip")
        XCTAssertNil(h.trigger(ble: true, never: true, at: 100 + long), "don't show again")
        h.status(streaming: true, frozen: false, at: 100 + long)  // later heartbeats keep the session's start
        h.dismiss()
        XCTAssertNil(h.trigger(ble: true, never: false, at: 100 + 2 * long), "× hides it for this session")
        h.status(streaming: false, frozen: false, at: 100 + 2 * long)  // mirroring restarted
        h.status(streaming: true, frozen: false, at: 100 + 2 * long + 5)
        XCTAssertNil(h.trigger(ble: true, never: false, at: 100 + 2 * long + 10), "a fresh session starts over")
        XCTAssertEqual(h.trigger(ble: true, never: false, at: 100 + 3 * long + 5), .long)
    }

    func testMirrorHintShowsAtOnceAfterFrozenVideo() {
        var h = MirrorHint()
        XCTAssertNil(h.trigger(ble: true, never: false, at: 0), "no mirroring, no tip")
        h.status(streaming: true, frozen: false, at: 10)
        h.status(streaming: true, frozen: true, at: 11)  // the board's GOP filled up
        XCTAssertEqual(h.trigger(ble: true, never: false, at: 12), .stale)
        h.status(streaming: true, frozen: false, at: 13)
        XCTAssertEqual(h.trigger(ble: true, never: false, at: 14), .stale, "stays until mirroring restarts")
        var r = MirrorHint()
        r.status(streaming: true, frozen: false, at: 10)
        r.stale()  // a run's recovery asked to reconnect mirroring
        XCTAssertEqual(r.trigger(ble: true, never: false, at: 11), .stale)
        XCTAssertNil(r.trigger(ble: false, never: false, at: 11))
        r.status(streaming: false, frozen: false, at: 12)
        XCTAssertNil(r.trigger(ble: true, never: false, at: 12))
    }

    // MARK: usage stats on run events (counts and fixed kinds only)

    func testRunAnalyticsNameTheBoardsInputAndFirmware() {
        XCTAssertEqual(BoardStatus.analytics(nil)["hid"] as? String, "none")
        var s = BoardStatus()
        s.usb = "ok"
        XCTAssertEqual(BoardStatus.analytics(s)["hid"] as? String, "usb")
        XCTAssertEqual(BoardStatus.analytics(s)["board"] as? String, "stock")
        XCTAssertEqual(BoardStatus.analytics(s)["fw"] as? String, "unknown")
        s.hid = "ok"; s.board = "note4"; s.fw = FirmwareVersion("0.2.6")
        XCTAssertEqual(BoardStatus.analytics(s)["hid"] as? String, "ble")
        XCTAssertEqual(BoardStatus.analytics(s)["fw"] as? String, "0.2.6")
        XCTAssertEqual(BoardStatus.analytics(s)["dual_hid"] as? Bool, false)
        var dual = BoardStatus()
        dual.hidm = "usb"
        XCTAssertFalse(dual.bleInput)
        dual.hidm = "ble"
        XCTAssertTrue(dual.bleInput)
        XCTAssertEqual(BoardStatus.analytics(dual)["dual_hid"] as? Bool, true)
        XCTAssertTrue(JSONSerialization.isValidJSONObject(BoardStatus.analytics(s)))
    }

    func testTypeStatsCountOnlySpaces() {
        var t = TypeStats()
        t.spacesRetyped = 1
        t.spacesEaten = 2
        XCTAssertEqual(t.props["spaces_retyped"] as? Int, 1)
        XCTAssertEqual(t.props["spaces_eaten"] as? Int, 2)
        XCTAssertTrue(JSONSerialization.isValidJSONObject(t.props))
    }

    func testVideoHealthCountsSinceTheRunStarted() {
        let metrics = Metrics()
        metrics.decodeError(background: false)
        var v = VideoHealth(metrics)
        metrics.decodeError(background: true)
        metrics.decodeError(background: false)
        v.frozen += 1
        v.mirrorAsked += 1
        let p = v.props(decodeErrors: metrics.decodeErrors, backgroundDecodeErrors: metrics.backgroundDecodeErrors)
        XCTAssertEqual(p["decode_errors"] as? Int, 2)
        XCTAssertEqual(p["decode_errors_bg"] as? Int, 1)
        XCTAssertEqual(p["video_frozen"] as? Int, 1)
        XCTAssertEqual(p["mirror_reconnect_asked"] as? Int, 1)
    }
}

/// A screen the app in front hides from Screen Mirroring comes back pure black: the user is asked with what it is,
/// once, instead of the model waiting on a "stalled" video.
@MainActor final class ProtectedScreenTests: XCTestCase {
    override func setUp() { super.setUp(); ProtectedScreen.wait = 0.3; WaitFor.plainMost = 0.6 }
    override func tearDown() { ProtectedScreen.wait = 8; WaitFor.plainMost = WaitFor.most; super.tearDown() }

    /// A 60 x 130 frame of one gray; `dot`: a small gray disc (the pointer); `band`: a white row of text from 40-48%.
    static func jpeg(gray: CGFloat, dot: Bool = false, band: Bool = false) -> Data {
        let ctx = CGContext(data: nil, width: 60, height: 130, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.setFillColor(CGColor(gray: gray, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: 60, height: 130))
        if dot { ctx.setFillColor(CGColor(gray: 0.15, alpha: 1)); ctx.fillEllipse(in: CGRect(x: 28, y: 60, width: 4, height: 4)) }
        if band { ctx.setFillColor(CGColor(gray: 1, alpha: 1)); ctx.fill(CGRect(x: 4, y: 68, width: 52, height: 10)) }
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    func testOnlyAnAllBlackScreenCounts() {
        XCTAssertTrue(Vision.black(Self.jpeg(gray: 0)))
        XCTAssertTrue(Vision.black(Self.jpeg(gray: 0, dot: true)), "the pointer's disc may stay on it")
        XCTAssertFalse(Vision.black(Self.jpeg(gray: 0, band: true)), "a dark page with something on it")
        XCTAssertFalse(Vision.black(Self.jpeg(gray: 0.5)))
        XCTAssertFalse(Vision.black(nil))
        XCTAssertFalse(Vision.black(Data([0xff, 0xd8])), "no picture: can't tell")
    }

    func testABlackScreenAsksTheUserOnceWithWhatItIs() async {
        let screen = FakeScreen(), phone = FakeGestures()
        screen.frame = Self.jpeg(gray: 0)
        let model = FakeModel { _ in "THINK: try\nDO: tap 500 500" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil, maxStalls: 4)
        var asked: [String] = []
        agent.onHelp = { reason in asked.append(reason); return asked.count == 1 ? .resume : .stop }
        await agent.run()
        let fails = agent.steps.filter { $0["action"]?.str == "fail" }
        XCTAssertEqual(fails.first?["reason"]?.str, ProtectedScreen.reason)
        XCTAssertEqual(fails.first?["message"]?.str, ProtectedScreen.message)
        XCTAssertEqual(fails.filter { $0["reason"]?.str == ProtectedScreen.reason }.count, 1, "asked once while it stays black")
        XCTAssertEqual(phone.taps.count > 1, true, "Continue lets the model go on")
        let after = model.prompts.dropFirst().last ?? ""
        XCTAssertTrue(after.contains(ProtectedScreen.note), "the model is told why it is black")
        XCTAssertFalse(after.contains(AgentLoop.staleNote), "and not to wait for the video")
        let trace = Array(agent.steps.prefix { $0["reason"]?.str != ProtectedScreen.reason }) + [fails[0]]
        let end = RunEnd(steps: trace, moves: 1, calls: 1, firmware: nil)
        XCTAssertEqual(end.reason, .blindMirroring)
        XCTAssertEqual(end.error, ProtectedScreen.cause)
    }

    func testAScreenThatTurnsFromBlackIsNotAsked() async {
        let screen = FakeScreen()
        screen.frame = Self.jpeg(gray: 0)
        var taps = 0
        let phone = FakeGestures()
        phone.onTap = { taps += 1 }
        let model = FakeModel { n in n >= 3 ? "THINK: there\nDO: done ok" : "THINK: open\nDO: tap 500 500" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        agent.onHelp = { _ in .stop }
        Task { try? await Task.sleep(nanoseconds: 100_000_000); screen.frame = Self.jpeg(gray: 0.5) }  // an app opening
        await agent.run()
        XCTAssertFalse(agent.steps.contains { $0["reason"]?.str == ProtectedScreen.reason })
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
    }

    // MARK: a black screen whose frames stopped (BlackStall)

    func testBlackStallIsDueOnlyWhileWaitingForAFrameAfterTheWait() {
        XCTAssertFalse(BlackStall.due(part: .frames, blackSince: nil, at: 100))
        XCTAssertFalse(BlackStall.due(part: .frames, blackSince: 100, at: 100.2))
        XCTAssertTrue(BlackStall.due(part: .frames, blackSince: 100, at: 100.4))
        XCTAssertFalse(BlackStall.due(part: .mirroring, blackSince: 100, at: 200), "mirroring down is its own part")
        XCTAssertFalse(BlackStall.due(part: .locked, blackSince: 100, at: 200), "a locked iPhone is asked to unlock")
        XCTAssertFalse(BlackStall.due(part: nil, blackSince: 100, at: 200))
    }

    /// The board streams, but no frame newer than the wait ever comes (`.frames`).
    private func waitingForAFrame(_ screen: FakeScreen) -> AgentLoop {
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: nil, planner: nil, trace: nil)
        agent.link = { Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: 0) }
        return agent
    }

    func testABlackScreenWithNoNewFrameEndsNamedAfterTheShortWait() async {
        let screen = FakeScreen()
        screen.frame = Self.jpeg(gray: 0)
        let agent = waitingForAFrame(screen)
        let started = now()
        do {
            _ = try await agent.waitForScreen(poll: 0.02, awaitFrame: true, deadline: now() + 5)
            XCTFail("a black stall ends the wait")
        } catch let e as BlindError {
            XCTAssertEqual(e.cause, BlackStall.cause)
            XCTAssertEqual(e.reason, BlackStall.reason)
            XCTAssertLessThan(now() - started, 2, "not the whole limit")
            let end = RunEnd(steps: [["action": .str("fail"), "reason": .str(e.reason), "cause": .str(BlackStall.cause)]],
                             moves: 1, calls: 1, firmware: nil)
            XCTAssertEqual(end.reason, .blindMirroring)
            XCTAssertEqual(end.error, BlackStall.cause)
        } catch { XCTFail("\(error)") }
    }

    func testAPictureThatIsNotBlackKeepsTheFramesWaitAndItsWord() async {
        let screen = FakeScreen()
        screen.frame = Self.jpeg(gray: 0.5)
        let agent = waitingForAFrame(screen)
        do {
            _ = try await agent.waitForScreen(poll: 0.02, awaitFrame: true, deadline: now() + 0.8)
            XCTFail("no frame came: the limit ends it")
        } catch let e as BlindError {
            XCTAssertNil(e.cause)
            XCTAssertTrue(Recovery.matches(e.reason, .frames))
        } catch { XCTFail("\(error)") }
    }
}

/// A forced restore (a stale frame, or snap-per-step) that the board answers "video frozen" waits in Recovery for a
/// frame: the frozen ask, then the limit. Before, the error came back as a hiccup that did not count (the link was
/// down), and the next look forced the same restore at once: a loop of hundreds of hiccups with no ask.
@MainActor final class FrozenRestoreTests: XCTestCase {
    static let frozen = DeviceError(message: "err video frozen (restart screen mirroring)")

    func testTheBoardsFrozenAnswerIsKnownByItsWords() {
        XCTAssertTrue(Recovery.videoFrozen(Self.frozen))
        XCTAssertFalse(Recovery.videoFrozen(DeviceError(message: "err unknown command")))
    }

    /// The app's link: in snap mode a frame counts as now, unless the feed is frozen (then none, and stalled).
    func frozenAgent(_ screen: FakeScreen, frozenFor seconds: Double) -> (AgentLoop, () -> Int) {
        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: nil, planner: nil, trace: nil)
        var frozenUntil: Double?, restores = 0
        agent.link = {
            let frozen = frozenUntil.map { now() < $0 } ?? false
            return Recovery.Link(connected: true, sta: 1, ap: "streaming", frameAt: frozen ? 0 : now(), stalled: frozen)
        }
        agent.restore = {
            restores += 1
            if frozenUntil == nil { frozenUntil = now() + seconds }
            if now() < frozenUntil! { throw Self.frozen }
            screen.stale = false
        }
        return (agent, { restores })
    }

    func testAFrozenAnswerWaitsWithTheFrozenAskAndEndsAtTheLimitNamingFrames() async {
        let screen = FakeScreen()
        screen.stale = true
        let (agent, restores) = frozenAgent(screen, frozenFor: 60)
        var stages: [Recovery.Stage] = []
        agent.onRecover = { if let s = $0 { stages.append(s) } }
        do {
            _ = try await agent.waitForScreen(poll: 0.02, forceRestore: true, deadline: now() + 0.5)
            XCTFail("no frame came: the limit ends it")
        } catch let e as BlindError {
            XCTAssertTrue(Recovery.matches(e.reason, .frames))
        } catch { XCTFail("the frozen answer must not come back as an error to retry: \(error)") }
        XCTAssertEqual(stages.first?.part, .frames)
        XCTAssertEqual(stages.first?.ask, true, "a stalled feed asks at once (restart Screen Mirroring)")
        XCTAssertEqual(restores(), 1, "no restore again while the feed stays frozen")
    }

    func testAFeedThatUnfreezesGoesOn() async throws {
        let screen = FakeScreen()
        screen.stale = true
        let (agent, restores) = frozenAgent(screen, frozenFor: 0.2)
        let lost = try await agent.waitForScreen(poll: 0.02, forceRestore: true, deadline: now() + 5)
        XCTAssertNotNil(lost)
        XCTAssertEqual(restores(), 2)
        XCTAssertFalse(screen.stale)
    }

    func testARunOverAFrozenFeedEndsBlindWithoutHiccups() async {
        let screen = FakeScreen()
        screen.stale = true
        let model = FakeModel { _ in "THINK: there\nDO: done ok" }
        let (agent, _) = frozenAgent(screen, frozenFor: 60)
        agent.actor = model
        agent.recoveryLimit = 0.4
        await agent.run()
        XCTAssertEqual(agent.steps.filter { $0["action"] == .str("hiccup") }.count, 0)
        XCTAssertEqual(agent.steps.last?["action"], .str("fail"))
        XCTAssertTrue(Recovery.matches(agent.steps.last?["reason"]?.str ?? "", .frames))
        XCTAssertTrue(model.prompts.isEmpty, "the model never saw the stale frame")
    }
}

/// The board refuses gestures while the iPhone's USB is asleep: the run waits for it (unlock the iPhone) instead of
/// counting AI errors.
@MainActor final class UsbAsleepTests: XCTestCase {
    override func setUp() { super.setUp(); WaitFor.plainMost = 0.6 }
    override func tearDown() { WaitFor.plainMost = WaitFor.most; super.tearDown() }

    static let refusal = DeviceError(message: "err phone usb asleep (unlock the phone)")

    func testTheRefusalIsKnownByItsWords() {
        XCTAssertTrue(UsbAsleep.matches(Self.refusal))
        XCTAssertFalse(UsbAsleep.matches(DeviceError(message: "err unknown command")))
        XCTAssertFalse(UsbAsleep.matches(LLMError(message: "usb asleep")), "only the board says it")
    }

    func testARunWaitsForTheUSBInsteadOfCountingAIErrors() async {
        var asleep = true
        let phone = FakeGestures(), screen = FakeScreen()
        phone.tapError = { asleep ? Self.refusal : nil }
        (phone.device as! FakeDevice).refuse = { $0 == UsbAsleep.probe && asleep ? Self.refusal : nil }
        let model = FakeModel { n in n >= 3 ? "THINK: there\nDO: done ok" : "THINK: open\nDO: tap 500 500" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        agent.recoveryLimit = 10
        var stages: [Recovery.Part?] = []
        agent.onRecover = { stage in
            stages.append(stage?.part)
            if stage != nil { asleep = false }  // the user unlocks the iPhone
        }
        var helps: [String] = []
        agent.onHelp = { helps.append($0); return .stop }
        await agent.run()
        XCTAssertTrue(helps.isEmpty, "no 'AI service' ask: \(helps)")
        XCTAssertFalse(agent.steps.contains { ($0["reason"]?.str ?? "").hasSuffix(AgentLoop.errorsReason) })
        XCTAssertEqual(agent.steps.first { $0["action"]?.str == "hiccup" }?["kind"]?.str, UsbAsleep.cause)
        XCTAssertEqual(stages.first, .locked, "the user is asked to unlock the iPhone")
        XCTAssertTrue(agent.steps.contains { $0["action"]?.str == "reconnected" })
        XCTAssertEqual(agent.steps.last?["action"]?.str, "done")
    }

    func testAUSBThatStaysAsleepEndsTheRunAsSuch() async {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.tapError = { Self.refusal }
        (phone.device as! FakeDevice).refuse = { $0 == UsbAsleep.probe ? Self.refusal : nil }
        let model = FakeModel { _ in "THINK: open\nDO: tap 500 500" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: nil, trace: nil)
        agent.recoveryLimit = 0.5
        agent.onHelp = { _ in .stop }
        await agent.run()
        let last = agent.steps.last
        XCTAssertTrue(Recovery.matches(last?["reason"]?.str ?? "", .locked), last?["reason"]?.str ?? "")
        let end = RunEnd(steps: agent.steps, moves: 1, calls: 1, firmware: nil)
        XCTAssertEqual(end.reason, .blindMirroring)
        XCTAssertEqual(end.error, UsbAsleep.cause, "not user_stop:locked: the USB slept")
    }
}
