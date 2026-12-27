import XCTest
@testable import IPhoneAgent

/// The free line stays out of builds without IA_TRIAL_ORIGIN, and only adds headers to model requests.
@MainActor final class TrialTests: XCTestCase {
    private var keysOffered = Trial.keysOffered
    override func setUp() { super.setUp(); keysOffered = Trial.keysOffered; Trial.keysOffered = true }  // the store build's key path
    override func tearDown() { Trial.keysOffered = keysOffered; super.tearDown() }

    func testOnlyTheStoreBuildHasKeys() {
        Trial.keysOffered = false  // TestFlight and builds from this repository
        let trial = Trial.shared
        trial.setKey(Self.testKey)
        defer { trial.setKey("") }
        XCTAssertFalse(trial.hasKey)
        XCTAssertFalse(trial.keyed)  // a saved key never turns the free line off there
        XCTAssertTrue(HandsyKeyOffer.handle(URL(string: "iphoneagent://key?k=" + Self.testKey)!))  // the link is taken...
        XCTAssertNil(trial.offeredKey)  // ...and offers nothing
    }

    func testOpenSourceBuildHasNoFreeLine() throws {
        try XCTSkipIf(Trial.available, "this build has IA_TRIAL_ORIGIN (Config/Local.xcconfig): not the open-source build")
        XCTAssertFalse(Trial.available)
        XCTAssertFalse(Trial.isTrial("https://api.openai.com/v1"))
        XCTAssertNotEqual(ModelProvider.infer(baseURL: "", model: ""), .handsyTrial)
        let settings = Settings(defaults: UserDefaults(suiteName: UUID().uuidString)!, info: [:])
        XCTAssertFalse(settings.isConfigured(.handsyTrial))
    }

    func testModelRequestsNeedARun() {
        XCTAssertThrowsError(try Trial.shared.headers())  // tests and intent analysis never use the free line
    }

    // MARK: - Manina AI key (a plan's key instead of the free runs)

    static let testKey = "hsk_test_" + String(repeating: "a", count: 43)

    func testOnlyAWholeKeyCountsAsAKey() {
        XCTAssertTrue(Trial.looksLikeKey(Self.testKey))
        XCTAssertTrue(Trial.looksLikeKey("hsk_live_" + String(repeating: "Z9_-", count: 10) + "abc"))
        for bad in ["", "hsk_", "hsk_live_abc", "sk-" + String(repeating: "a", count: 48), "hsk_prod_" + String(repeating: "a", count: 43),
                    Self.testKey + "a", "hsk_test_" + String(repeating: "a", count: 42) + "!"] {
            XCTAssertFalse(Trial.looksLikeKey(bad), bad)
        }
        let trial = Trial.shared
        trial.setKey("hsk_live_abc")  // an old build saved such text: it is no key, the free line stays
        defer { trial.setKey("") }
        XCTAssertFalse(trial.hasKey)
        XCTAssertFalse(trial.keyed)
    }

    func testAKeyedRunSendsTheKeyAndNoLease() async throws {
        let trial = Trial.shared
        trial.setKey("  " + Self.testKey + " \n")
        defer { trial.setKey("") }
        XCTAssertEqual(trial.key, Self.testKey)
        XCTAssertThrowsError(try trial.headers())  // still runs only
        try await trial.precheck()
        try await trial.begin()  // no enrollment, no lease request
        let headers = try trial.headers()
        XCTAssertEqual(headers["Authorization"], "Bearer " + Self.testKey)
        XCTAssertNotNil(UUID(uuidString: headers["X-Run-ID"] ?? ""))
        XCTAssertNil(headers["X-Lease-ID"])
        XCTAssertNil(headers["X-Device-ID"])
        trial.end(nil)
        XCTAssertThrowsError(try trial.headers())
    }

    // MARK: - A lease left by a process killed mid-run (2026-11-20: an app install; the next start read "busy")

    func testALeaseLeftByThePreviousProcessIsReleasedAtLaunch() async {
        let trial = Trial.shared
        defer { Trial.leftover = nil }
        Trial.leftover = Trial.Leftover(lease: "7fa6045a-lease", leaseToken: "lt")
        var sent: [Trial.Leftover] = []
        await trial.releaseLeftover { sent.append($0); return URLError(.notConnectedToInternet) }
        XCTAssertEqual(sent.map(\.lease), ["7fa6045a-lease"])
        XCTAssertNotNil(Trial.leftover)  // never reached the gateway: kept for the next try
        await trial.releaseLeftover { sent.append($0); return nil }
        XCTAssertEqual(sent.count, 2)
        XCTAssertNil(Trial.leftover)
        await trial.releaseLeftover { sent.append($0); return nil }
        XCTAssertEqual(sent.count, 2)  // nothing left: nothing sent
        Trial.leftover = Trial.Leftover(lease: "x", leaseToken: "lt")
        await trial.releaseLeftover { _ in TrialError.refused(status: 404, reason: "lease_not_found") }
        XCTAssertNil(Trial.leftover)  // a refusal is final
        XCTAssertEqual(RunEnd(reason: .appRestart, stage: .running).json["reason"] as? String, "app_restart")
    }

    func testTheHeldRunIsOnRecordUntilItIsReleased() async throws {
        let trial = Trial.shared
        Trial.leftover = nil
        trial.setKey(Self.testKey)
        defer { trial.setKey(""); Trial.leftover = nil }
        try await trial.begin()
        XCTAssertNotNil(Trial.leftover?.keyRun)
        XCTAssertEqual(Trial.leftover?.keyRun, trial.runID)
        trial.end(RunEnd(reason: .userStop, stage: .running))
        XCTAssertNil(Trial.leftover)
    }

    func testASlowPhoneIsThreeLongStallsInTwoMinutes() {
        XCTAssertFalse(PhoneLoad.isSlow([0, 10], at: 20))
        XCTAssertTrue(PhoneLoad.isSlow([0, 10, 20], at: 30))
        XCTAssertFalse(PhoneLoad.isSlow([0, 10, 20], at: 125))  // the first one is out of the window
    }

    func testAnUpdateIsNamedForTwoDaysAndNotOnTheFirstLaunch() {
        let d = UserDefaults(suiteName: "os-update-test")!
        d.removePersistentDomain(forName: "os-update-test")
        OSUpdate.note("26.3", at: 0, defaults: d)
        XCTAssertNil(OSUpdate.recent(at: 1, defaults: d))  // first launch: no update seen
        OSUpdate.note("27.2.1", at: 100, defaults: d)
        XCTAssertEqual(OSUpdate.recent(at: 200, defaults: d), "27.2.1")
        XCTAssertNil(OSUpdate.recent(at: 100 + OSUpdate.recentFor + 1, defaults: d))
    }

    func testAPlayTapThatEndsAPullDoesNotRun() {
        let now = Date()
        XCTAssertTrue(IntentsView.pullTapped(pulling: true, ended: .distantPast, now: now))
        XCTAssertTrue(IntentsView.pullTapped(pulling: false, ended: now.addingTimeInterval(-0.3), now: now))
        XCTAssertFalse(IntentsView.pullTapped(pulling: false, ended: now.addingTimeInterval(-2), now: now))
        XCTAssertFalse(IntentsView.pullTapped(pulling: false, ended: .distantPast, now: now))
    }

    func testAStoppedRunSaysWhoStoppedIt() {
        var end = RunEnd(reason: .userStop, stage: .running)
        XCTAssertNil(end.json["by"])
        end.by = "live_activity"
        XCTAssertEqual(end.json["by"] as? String, "live_activity")
    }

    func testARefusedKeyKeepsItsOwnTextAndIsFinal() {
        let invalid = LLMClient.freeLineError(status: 401, errorText: #"{"status": "refused", "reason": "key_invalid"}"#)
        XCTAssertEqual(invalid?.message, TrialError.keyRefused.localizedDescription)
        XCTAssertEqual(invalid?.kind, "handsy_key")
        let empty = LLMClient.freeLineError(status: 402, errorText: #"{"status": "refused", "reason": "key_balance"}"#)
        XCTAssertEqual(empty?.message, TrialError.keyEmpty.localizedDescription)
        XCTAssertNil(LLMClient.keyError(#"{"status": "busy", "reason": "quota"}"#))
        XCTAssertTrue(TrialError.keyEmpty.ownText)
        // the key's own spending limit (the plan may still have money): its own text, final, not "no balance left"
        let capped = LLMClient.freeLineError(status: 402, errorText: #"{"status": "refused", "reason": "key_limit"}"#)
        XCTAssertEqual(capped?.message, TrialError.keyLimit.localizedDescription)
        XCTAssertNotEqual(capped?.message, empty?.message)
        XCTAssertEqual(capped?.kind, "handsy_key")
        XCTAssertEqual(capped?.reason, "key_limit")
        XCTAssertTrue(capped?.message.contains("spending limit") == true)
        XCTAssertTrue(TrialError.keyLimit.ownText)
        XCTAssertTrue(AgentLoop.finalErrors.contains(capped?.kind ?? ""), "ends the run with its message")
    }

    /// The line's helpers (intent chat, voice, title, optimize) under a key: a refused key says so, not "busy".
    func testAKeyRefusalOnTheLinesHelpersKeepsItsOwnText() {
        func body(_ json: String) -> Data { Data(json.utf8) }
        XCTAssertEqual(Trial.refusal(code: 402, data: body(#"{"status": "refused", "reason": "key_limit"}"#), token: true)
            .localizedDescription, TrialError.keyLimit.localizedDescription)
        XCTAssertEqual(Trial.refusal(code: 402, data: body(#"{"status": "refused", "reason": "key_balance"}"#), token: true)
            .localizedDescription, TrialError.keyEmpty.localizedDescription)
        XCTAssertEqual(Trial.refusal(code: 401, data: body(#"{"status": "refused", "reason": "key_invalid"}"#), token: true)
            .localizedDescription, TrialError.keyRefused.localizedDescription)
        // everything else as before
        guard case .unenrolled = Trial.refusal(code: 401, data: Data(), token: true) else { return XCTFail("401 with a token") }
        guard case .unavailable = Trial.refusal(code: 401, data: Data(), token: false) else { return XCTFail("401 without one") }
        guard case .waiting(2000) = Trial.refusal(code: 503, data: Data(), token: true) else { return XCTFail("503 waiting") }
        guard case .busy = Trial.refusal(code: 503, data: body(#"{"status": "busy", "reason": "all_slots_in_use"}"#), token: true)
        else { return XCTFail("503 busy") }
        guard case .usedUp = Trial.refusal(code: 503, data: body(#"{"status": "busy", "reason": "quota"}"#), token: true)
        else { return XCTFail("quota") }
    }

    /// A key run the gateway closed (a long wait, its time, a restart) is told as a key run's pause, never as a free
    /// run's time limit or a busy line; Continue goes on under a new run.
    func testAnEndedKeyRunIsToldAsAKeyRunsPause() {
        for reason in ["lease_ended", "lease_expired", "lease_idle"] {
            let e = LLMClient.freeLineError(status: 503, errorText: #"{"status": "busy", "reason": "\#(reason)"}"#, keyed: true)
            XCTAssertEqual(e?.message, LLMError.keyRunPaused.message, reason)
            XCTAssertEqual(e?.kind, LLMError.trialRunEnded.kind, reason)
            XCTAssertEqual(e?.reason, reason)
            XCTAssertFalse(e?.message.lowercased().contains("free") ?? true, reason)
        }
        XCTAssertEqual(LLMClient.freeLineError(status: 503, errorText: #"{"status": "busy", "reason": "lease_time_exhausted"}"#,
                                               keyed: true)?.message, LLMError.keyRunTimeUp.message)
        XCTAssertEqual(LLMClient.freeLineError(status: 503, errorText: #"{"status": "busy", "reason": "lease_interrupted"}"#,
                                               keyed: true)?.message, LLMError.keyRunInterrupted.message)
        XCTAssertEqual(LLMError.leaseEnded("lease_ended", keyed: true).message, LLMError.keyRunPaused.message, "keep-alive path")
        // the free line keeps its own words
        XCTAssertEqual(LLMError.leaseEnded("lease_ended").message, LLMError.trialTimeUp.message)
        XCTAssertEqual(LLMError.leaseEnded("lease_idle").message, LLMError.trialRunEnded.message)
    }

    func testRequestHeadersAreAddedAndAFailureSendsNothing() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [StubProtocol.self]
        StubProtocol.seen = []
        StubProtocol.headers = []
        StubProtocol.respond = { _ in (200, "application/json", "{\"choices\": [{\"message\": {\"content\": \"DO: wait\"}}]}") }
        let llm = LLMClient(baseURL: "http://test/v1", model: "m", session: URLSession(configuration: config),
                            headers: { ["X-Run-ID": "run-1"] })
        _ = try await llm.chat(system: "s", text: "t")
        XCTAssertEqual(StubProtocol.headers.last?["X-Run-ID"], "run-1")

        let refused = LLMClient(baseURL: "http://test/v1", model: "m", session: URLSession(configuration: config),
                                headers: { throw TrialError.runsOnly })
        do { _ = try await refused.chat(system: "s", text: "t"); XCTFail("sent without a run") } catch {}
        XCTAssertEqual(StubProtocol.seen.count, 1)
    }

    // MARK: - run_end on release (why a free-line run ended; enum and counts only)

    private func end(_ trace: [JObject]) -> RunEnd { RunEnd(steps: trace, moves: 3, calls: 4, firmware: "0.2.4") }

    /// A lease the server ended says why: a free run at its time limit is not a lost connection.
    func testALostLeaseCarriesTheServersReason() {
        var end = RunEnd(reason: .modelFail, stage: .running)
        end.error = "frame_lag"
        end.lost("lease_time_exhausted")
        XCTAssertEqual(end.reason, .leaseLost)
        XCTAssertEqual(end.json["error"] as? String, "lease_time_exhausted")
        end.lost(nil)
        XCTAssertEqual(end.error, "unknown")
        end.lost("HTTP 503")
        XCTAssertEqual(end.error, "http_503")
        end.lost("connection lost: -1005")
        XCTAssertEqual(end.error, "unknown", "only a word the gateway keeps")
        end.lost("token_refused")
        XCTAssertEqual(end.error, "token_refused")
    }

    func testRunEndReasonComesFromTheLastRecord() {
        XCTAssertEqual(end([["action": .str("tap")], ["action": .str("done")]]).reason, .done)
        XCTAssertEqual(end([["action": .str("done")]]).outcome, "done")
        XCTAssertEqual(end([["action": .str("stopped")]]).reason, .userStop)
        XCTAssertEqual(end([["action": .str("help"), "reason": .str("x")], ["action": .str("stopped")]]).reason, .helpStop)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str("3 errors in a row")]]).reason, .failErrors)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(AgentLoop.stallReason + " in 12 steps")]]).reason, .stall)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(StuckGuard.reason)]]).reason, .stall, "held moves, not the model")
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(PingPongGuard.stuck)]]).reason, .stall)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(AgentLoop.stepLimitReason)]]).reason, .stepLimit)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(Recovery.reason(.board))]]).reason, .boardLost)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(Recovery.reason(.mirroring))]]).reason, .blindMirroring)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(Recovery.reason(.mirroring, after: 7200))]]).reason, .blindMirroring)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(Recovery.reason(.locked))]]).reason, .blindMirroring)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(BlindError().reason)]]).reason, .blindMirroring)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str("the alarm app is not installed")]]).reason, .modelFail)
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str("x")]]).outcome, "failed")
        XCTAssertEqual(end([["action": .str("error"), "reason": .str("HTTP 503")]]).reason, .modelError)
        XCTAssertEqual(end([]).reason, .other)
    }

    /// A blind or board end names the part that went (the daily split one bucket into locked, mirroring, frames ...),
    /// and no new image after the action (FrameLag) is blind too, not the model's fail.
    func testABlindEndNamesWhatWasLost() {
        func error(_ why: String) -> String? { end([["action": .str("fail"), "reason": .str(why)]]).json["error"] as? String }
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(FrameLag.reason)]]).reason, .blindMirroring)
        XCTAssertEqual(error(FrameLag.reason), "frame_lag")
        XCTAssertEqual(error(Recovery.reason(.locked)), "locked")
        XCTAssertEqual(error(Recovery.reason(.mirroring, after: 7200)), "mirroring")
        XCTAssertEqual(error(Recovery.reason(.frames)), "frames")
        XCTAssertEqual(error(Recovery.reason(.hotspot)), "hotspot")
        XCTAssertEqual(error(Recovery.reason(.hotspot, lan: true)), "lan_wifi", "the board left the router, not the iPhone")
        XCTAssertEqual(error(Recovery.reason(.hotspot, after: 7200, lan: true)), "lan_wifi")
        XCTAssertEqual(error(Recovery.reason(.board)), "board")
        XCTAssertEqual(error(LinkCheck.reason), "link_check")
        XCTAssertEqual(error(BlindError().reason), "blind")
        XCTAssertEqual(error(FrameTurn.reason), "frame_rotated")
        XCTAssertEqual(end([["action": .str("fail"), "reason": .str(FrameTurn.reason)]]).reason, .blindMirroring)
        XCTAssertEqual(error(AppModel.rotatedReason), "rotated")
        XCTAssertNil(error("the alarm app is not installed"), "the model's own fail names nothing")
        XCTAssertNil(end([["action": .str("done")]]).json["error"])
    }

    /// Blind and board ends carry the board's network as `step`; the board on this iPhone's Personal Hotspot is its own
    /// part, never `hotspot`. Other ends and failed starts keep their step.
    func testABlindEndSaysWhichNetworkTheBoardWasOn() {
        func ended(_ why: String, _ mode: String) -> [String: Any] {
            var e = end([["action": .str("fail"), "reason": .str(why)]])
            e.note(network: mode)
            return e.json
        }
        XCTAssertEqual(ended(Recovery.reason(.hotspot), "ap")["error"] as? String, "hotspot")
        XCTAssertEqual(ended(Recovery.reason(.hotspot), "ap")["step"] as? String, "ap")
        XCTAssertEqual(ended(Recovery.reason(.hotspot, lan: true), "lan")["error"] as? String, "lan_wifi")
        XCTAssertEqual(ended(Recovery.reason(.hotspot, lan: true), "lan")["step"] as? String, "lan")
        XCTAssertEqual(ended(Recovery.reason(.hotspot, lan: true), "phone_hotspot")["error"] as? String, "phone_hotspot")
        XCTAssertEqual(ended(Recovery.reason(.mirroring), "phone_hotspot")["error"] as? String, "mirroring")
        XCTAssertEqual(ended(Recovery.reason(.board), "lan")["step"] as? String, "lan", "board_lost too")
        XCTAssertNil(ended("the alarm app is not installed", "ap")["step"], "the model's fail: no network")
        var start = RunEnd(reason: .blindMirroring, stage: .startup)
        start.step = "screen"
        start.note(network: "ap")
        XCTAssertEqual(start.step, "screen", "a failed start keeps its step")
    }

    /// app_restart says how the last process ended: iOS said it was quitting (a swipe away), ended in the background
    /// while still running there or after iOS had suspended it, or in front (a crash); plus the least memory left.
    func testARestartSaysHowTheProcessEnded() {
        let defaults = UserDefaults(suiteName: "run-beat-\(UUID())")!
        RunBeat.beat(background: true, defaults)
        var last = RunBeat.last(defaults)
        XCTAssertEqual(RunEnd.restart(last).json["error"] as? String, "bg_suspended", "no beat after going to the background")
        XCTAssertNotNil(RunEnd.restart(last).json["step"] as? String)
        RunBeat.quitting(defaults)
        last = RunBeat.last(defaults)
        XCTAssertEqual(RunEnd.restart(last).json["error"] as? String, "user_quit")
        XCTAssertEqual(RunEnd.restart(last).json["reason"] as? String, "app_restart")
        RunBeat.clear(defaults)
        XCTAssertNil(RunEnd.restart(RunBeat.last(defaults)).json["error"], "no beat: ended within 10 s, not known")
        let front = RunBeat.Beat(at: 0, background: false, freeMB: 180)
        XCTAssertEqual(RunBeat.kind(front, quit: false), "fg_exit")
        XCTAssertEqual(RunBeat.memory(front), "mem_lt250")
        XCTAssertEqual(RunBeat.memory(.init(at: 0, background: true, freeMB: 1500)), "mem_1000plus")
    }

    /// Beats that kept coming in the background: the app was running there when it ended (bg_killed), not suspended.
    /// The memory bucket is the run's least memory left, not the last beat's: a peak 20 s before the end still shows.
    func testABackgroundEndSaysWhetherTheAppWasStillRunning() {
        let defaults = UserDefaults(suiteName: "run-beat-\(UUID())")!
        RunBeat.beat(background: false, defaults, at: 100, freeMB: 900)
        RunBeat.beat(background: false, defaults, at: 110, freeMB: 180)  // the peak, in front
        RunBeat.beat(background: true, defaults, at: 115, freeMB: 1200)  // went to the background
        XCTAssertEqual(RunEnd.restart(RunBeat.last(defaults)).json["error"] as? String, "bg_suspended")
        RunBeat.beat(background: true, defaults, at: 125, freeMB: 1100)  // a tick: still running in the background
        let last = RunBeat.last(defaults)
        XCTAssertEqual(last.beat?.bgSince, 115, "the time it went to the background stays")
        XCTAssertEqual(RunEnd.restart(last).json["error"] as? String, "bg_killed")
        XCTAssertEqual(RunEnd.restart(last).json["step"] as? String, "mem_lt250", "the run's peak, not the last beat")
        RunBeat.beat(background: false, defaults, at: 130, freeMB: 1100)  // back in front
        XCTAssertNil(RunBeat.last(defaults).beat?.bgSince)
        XCTAssertEqual(RunEnd.restart(RunBeat.last(defaults)).json["error"] as? String, "fg_exit")
        RunBeat.clear(defaults)
        RunBeat.beat(background: true, defaults, at: 200, freeMB: 1500)
        XCTAssertEqual(RunEnd.restart(RunBeat.last(defaults)).json["step"] as? String, "mem_1000plus", "a new run starts its own low")
    }

    func testRunEndBodyIsSmallAndHasNoContent() throws {
        let body = RunEnd(steps: [["action": .str("fail"), "reason": .str("secret task text")]], moves: 3, calls: 4,
                          firmware: "0.2.4").json
        XCTAssertEqual(Set(body.keys), ["outcome", "reason", "stage", "steps", "calls", "app_version", "channel", "fw", "unchanged_max"])
        XCTAssertEqual(body["reason"] as? String, "model_fail")
        XCTAssertEqual(body["stage"] as? String, "running")
        XCTAssertEqual(body["steps"] as? Int, 3)
        XCTAssertEqual(body["calls"] as? Int, 4)
        XCTAssertEqual(body["channel"] as? String, "dev")  // a test build; App Store "appstore", TestFlight "testflight"
        let text = String(data: try JSONSerialization.data(withJSONObject: body), encoding: .utf8) ?? ""
        XCTAssertFalse(text.contains("secret"))  // the model's reason text never leaves the phone
        XCTAssertNil(RunEnd(reason: .startFailed, stage: .startup).json["fw"])
        // 1.0.10: the input link and the longest run of gestures that changed nothing (counts and an enum only)
        func g(_ changed: Bool) -> JObject { ["action": .str("tap"), "changed": .bool(changed)] }
        let hold: JObject = ["action": .str(RepeatGuard.action)]
        XCTAssertEqual(RunEnd.longestUnchanged([g(false), g(false), hold, g(false), g(true), g(false)]), 3, "a hold doesn't break the run")
        var linked = RunEnd(steps: [g(false), ["action": .str("done")]], moves: 1, calls: 1, firmware: nil)
        linked.transport = "ble"
        XCTAssertEqual(linked.json["transport"] as? String, "ble")
        XCTAssertEqual(linked.json["unchanged_max"] as? Int, 1)
        // the gateway reads "0.2.5"; the app shows v0.2.5 (2026-11-13)
        let board = try XCTUnwrap(FirmwareVersion("v0.2.5"))
        XCTAssertEqual(RunEnd(reason: .userStop, stage: .running, firmware: board.plain).json["fw"] as? String, "0.2.5")
        XCTAssertEqual(board.description, "v0.2.5")
        var start = RunEnd(reason: .startFailed, stage: .startup)
        start.step = StartupFailure.Step.firstFrame.rawValue
        XCTAssertEqual(start.json["step"] as? String, "first_frame")
        XCTAssertNil(RunEnd(reason: .done, stage: .running).json["step"])
        start.error = "no_frame"
        XCTAssertEqual(start.json["error"] as? String, "no_frame")
        XCTAssertNil(RunEnd(reason: .done, stage: .running).json["error"])
        XCTAssertEqual(StartupFailure.kind(DeviceError(message: StartupFailure.inputElsewhere), cancelled: false,
                                           step: .leaveApp, boardConnected: true, status: nil, mirroring: true,
                                           inFront: true), "input_elsewhere")
    }

    /// 2026-11-13: a failed start says where and why in fixed words, never the error's own text.
    func testStartupFailureKinds() {
        func kind(_ error: Error, cancelled: Bool = false, step: StartupFailure.Step = .stream, board: Bool = true,
                  status: BoardStatus = BoardStatus(usb: "ok"), mirroring: Bool = true, inFront: Bool = false) -> String {
            StartupFailure.kind(error, cancelled: cancelled, step: step, boardConnected: board, status: status,
                                mirroring: mirroring, inFront: inFront)
        }
        let secret = DeviceError(message: "secret task text")
        XCTAssertEqual(kind(secret, cancelled: true), "cancelled")
        XCTAssertEqual(kind(CancellationError()), "cancelled")
        XCTAssertEqual(kind(TrialError.busy, step: .trialClaim), "busy")
        XCTAssertEqual(kind(TrialError.usedUp, step: .trialClaim), "trial_refused")
        XCTAssertEqual(kind(secret, board: false), "board_lost")
        XCTAssertEqual(kind(secret, status: BoardStatus(usb: "off")), "usb_off")
        XCTAssertEqual(kind(secret, status: BoardStatus(usb: "off", hid: "ok"), mirroring: false), "mirroring_off")
        XCTAssertEqual(kind(secret, mirroring: false), "mirroring_off")
        XCTAssertEqual(kind(secret, step: .leaveApp, inFront: true), "on_screen")
        XCTAssertEqual(kind(DeviceError(message: "timeout")), "timeout")
        XCTAssertEqual(kind(URLError(.timedOut)), "timeout")
        XCTAssertEqual(kind(secret, step: .firstFrame), "no_frame")
        XCTAssertEqual(kind(secret), "other")
        XCTAssertEqual(StartupFailure.Step.allCases.map(\.rawValue),
                       ["stream", "home_bar", "leave_app", "first_frame", "trial_claim", "agent_start"])
        XCTAssertEqual(RunEnd(reason: .startFailed, stage: .startup).outcome, "failed")
        XCTAssertEqual(RunEnd(reason: .userStop, stage: .startup).outcome, "stopped")
        XCTAssertEqual(RunEnd(reason: .stall, stage: .running, steps: 99_999).json["steps"] as? Int, 10_000)
    }

    func testRefusalsThatEndTheRun() {
        for reason in ["lease_ended", "lease_idle", "lease_time_exhausted", "lease_invalid", "admin_paused",
                       "task_call_limit"] {
            XCTAssertTrue(LLMClient.trialRunEnded(#"{"status": "busy", "reason": "\#(reason)"}"#), reason)
        }
        for body in [#"{"status": "busy", "reason": "queue_full"}"#, #"{"status": "waiting", "reason": "lease_idle"}"#,
                     "upstream error", ""] {
            XCTAssertFalse(LLMClient.trialRunEnded(body), body)  // full or waiting: worth asking again
        }
    }

    // MARK: - free-line requests

    private func stubbed(headers: (() throws -> [String: String])? = nil) -> LLMClient {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [StubProtocol.self]
        StubProtocol.seen = []
        StubProtocol.headers = []
        return LLMClient(baseURL: "http://test/v1", model: "m", session: URLSession(configuration: config), headers: headers)
    }

    private func delta(_ text: String, finish: String? = nil) -> String {
        let end = finish.map { ", \"finish_reason\": \"\($0)\"" } ?? ""
        return "data: {\"choices\": [{\"delta\": {\"content\": \"\(text)\"}\(end)}]}\n\n"
    }

    func testStreamCutBeforeItsEndIsAnError() async throws {
        let llm = stubbed()
        let cut = delta("DO: ta"), finished = delta("DO: wait", finish: "stop")
        StubProtocol.respond = { _ in (200, "text/event-stream", cut) }  // no [DONE], no finish_reason
        do { _ = try await llm.chat(system: "s", text: "t"); XCTFail("a cut stream passed as a reply") } catch {
            XCTAssertTrue(error is LLMError)
        }
        XCTAssertEqual(StubProtocol.seen.count, 1)

        StubProtocol.respond = { _ in (200, "text/event-stream", finished) }
        let reply = try await llm.chat(system: "s", text: "t")  // ended by its finish_reason
        XCTAssertEqual(reply.text, "DO: wait")

        StubProtocol.respond = { _ in
            (200, "text/event-stream", #"data: {"error": {"code": "busy", "message": "Manina AI Free is busy"}}"# + "\n\n")
        }
        do { _ = try await llm.chat(system: "s", text: "t"); XCTFail("expected the gateway's error") } catch {
            XCTAssertEqual(error.localizedDescription, "Manina AI Free is busy")  // its own error, not the cut stream
        }
    }

    func testRetriesOfOneCallKeepTheirRequestID() async throws {
        let llm = stubbed(headers: { ["X-Run-ID": "run-1"] })
        StubProtocol.respond = { body in
            body["temperature"] == nil
                ? (200, "application/json", #"{"choices": [{"message": {"content": "DO: wait"}}]}"#)
                : (400, "application/json", #"{"error": {"message": "Unsupported value: 'temperature'."}}"#)
        }
        _ = try await llm.chat(system: "s", text: "t")
        _ = try await llm.chat(system: "s", text: "next step")
        let ids = StubProtocol.headers.map { $0["X-Request-ID"] }
        XCTAssertEqual(ids.count, 3)
        XCTAssertNotNil(ids[0])
        XCTAssertEqual(ids[0], ids[1])  // the retry without temperature: the same call
        XCTAssertNotEqual(ids[1], ids[2])  // a new call

        let own = stubbed()
        _ = try await own.chat(system: "s", text: "t")
        XCTAssertNil(StubProtocol.headers.last?["X-Request-ID"])  // own endpoints get no free-line headers
    }

    func testFreeLineWaitsLongerThanItsWorstCase() {
        let url = URL(string: "https://free.example/v1")!
        XCTAssertGreaterThanOrEqual(LLMClient.timeouts(baseURL: url, freeLine: true).request, 75)
        XCTAssertEqual(LLMClient.timeouts(baseURL: url, freeLine: false).request, 30)
        XCTAssertEqual(LLMClient.timeouts(baseURL: URL(string: "https://openrouter.ai/api/v1")!, freeLine: false).request, 60)
    }

    func testFreeLineIgnoresAdvancedOverrides() async throws {
        let settings = Settings(defaults: UserDefaults(suiteName: UUID().uuidString)!, info: [:])
        settings.selectProvider(.handsyTrial)
        settings.plannerModel = "my-model"
        settings.actorModel = "my-model"
        settings.tokenParam = "max_completion_tokens"
        settings.extraBody = #"{"max_tokens": 8192, "temperature": 1, "top_p": 0.5}"#
        for role in ["planner", "actor"] {
            let client = try await settings.client(role)
            XCTAssertEqual(client.model, Trial.model)
            XCTAssertTrue(client.extra.isEmpty)
            XCTAssertEqual(client.tokenParam, "max_tokens")
        }
        settings.selectProvider(.openAI)  // an own endpoint keeps them
        settings.actorModel = "my-model"
        settings.extraBody = #"{"top_p": 0.5}"#
        let own = try await settings.client("actor")
        XCTAssertEqual(own.model, "my-model")
        XCTAssertEqual(own.extra["top_p"] as? Double, 0.5)
    }

    func testFinalRefusalsAreNeverAskedAgain() async {
        let llm = stubbed()
        for (status, body) in [(503, #"{"status": "busy", "reason": "quota"}"#),
                               (429, #"{"status": "busy", "reason": "rate_limit_day"}"#),
                               (503, #"{"status": "busy", "reason": "lease_idle"}"#),
                               (503, #"{"status": "busy", "reason": "task_call_limit"}"#),
                               (401, #"{"detail": "unknown device"}"#)] {
            StubProtocol.seen = []
            StubProtocol.respond = { _ in (status, "application/json", body) }
            do { _ = try await llm.chat(system: "s", text: "t"); XCTFail(body) } catch {}
            XCTAssertEqual(StubProtocol.seen.count, 1, body)
        }
        XCTAssertTrue(LLMClient.trialUsedUp(#"{"status": "busy", "reason": "quota"}"#))
        XCTAssertFalse(LLMClient.trialUsedUp(#"{"status": "busy", "reason": "queue_full"}"#))
        XCTAssertFalse(LLMClient.trialUsedUp("daily quota"))
    }

    func testAContentFilterRefusalSaysWhyOnEveryLine() {
        for body in [#"{"error": {"code": "sensitive_words_detected", "message": "..."}}"#,
                     #"{"error": {"code": "data_inspection_failed"}}"#, "finish_reason content_filter"] {
            XCTAssertTrue(LLMError.contentFiltered(body), body)
        }
        XCTAssertFalse(LLMError.contentFiltered(#"{"status": "busy", "reason": "all_slots_in_use"}"#))
        let free = LLMClient.freeLineError(status: 503, errorText: #"{"status": "busy", "reason": "content_filtered"}"#)
        XCTAssertEqual(free?.message, LLMError.contentRefused, "not read as busy: Continue on the same page would fail again")
        XCTAssertEqual(free?.kind, "content_filter")
        XCTAssertTrue(LLMError.serverFailed("api.example.com", 500, "boom").contains("api.example.com"))
    }

    func testLineSideFailuresReadAsBusy() {
        let busy = LLMError.lineBusy
        for (status, body) in [(503, #"{"status": "busy", "reason": "spark_overheat"}"#),
                               (503, #"{"status": "busy", "reason": "all_slots_in_use"}"#),
                               (503, #"{"status": "busy", "reason": "global_cooldown"}"#),
                               (502, "bad gateway"), (500, ""),
                               (503, #"{"status": "busy", "reason": "lease_idle"}"#),
                               (503, #"{"status": "busy", "reason": "admin_paused"}"#), (401, "")] {
            let e = LLMClient.freeLineError(status: status, errorText: body)
            XCTAssertEqual(e?.message, busy, body)
            XCTAssertNotNil(e?.reason, body)  // the exact cause stays for logs and usage stats
        }
        XCTAssertEqual(LLMClient.freeLineError(status: 503, errorText: #"{"status": "busy", "reason": "lease_idle"}"#)?.reason,
                       "lease_idle")
        XCTAssertEqual(LLMClient.freeLineError(status: 503, errorText: #"{"reason": "lease_idle", "status": "busy"}"#)?.kind,
                       LLMError.trialRunEnded.kind)  // ends the run
        let timeUp = LLMClient.freeLineError(status: 503, errorText: #"{"status": "busy", "reason": "lease_ended"}"#)
        XCTAssertEqual(timeUp?.message, LLMError.trialTimeUp.message, "time up is said as it is")
        XCTAssertEqual(timeUp?.kind, LLMError.trialRunEnded.kind)
        // the gateway's own restart or stop (PR #126): said as that; old gateways still send lease_ended (time up)
        let restarted = LLMClient.freeLineError(status: 503, errorText: #"{"status": "busy", "reason": "lease_interrupted"}"#)
        XCTAssertEqual(restarted?.message, LLMError.trialInterrupted.message)
        XCTAssertEqual(restarted?.kind, LLMError.trialRunEnded.kind, "ends the run; Continue goes on")
        XCTAssertEqual(restarted?.reason, "lease_interrupted")
        XCTAssertEqual(LLMError.leaseEnded("lease_interrupted").message, LLMError.trialInterrupted.message, "keep-alive path")
        XCTAssertEqual(LLMError.leaseEnded(nil).message, LLMError.trialRunEnded.message)
        XCTAssertEqual(LLMClient.freeLineError(status: 503, errorText: #"{"status": "busy", "reason": "quota"}"#)?.message,
                       TrialError.usedUp.localizedDescription)
        XCTAssertEqual(LLMClient.freeLineError(status: 429, errorText: #"{"status": "busy", "reason": "rate_limit_day"}"#)?.message,
                       TrialError.usedUpToday.localizedDescription)
        XCTAssertNil(LLMClient.freeLineError(status: 400, errorText: #"{"error": {"message": "bad max_tokens"}}"#))

        let timeout = LLMClient.freeLineError(URLError(.timedOut))
        XCTAssertEqual(timeout.localizedDescription, busy)
        XCTAssertTrue(ModelRequestFailure.isTimeout(timeout))  // the agent still retries it once
        XCTAssertEqual(ModelRequestFailure.message(timeout), busy)
        XCTAssertEqual(LLMClient.freeLineError(URLError(.networkConnectionLost)).localizedDescription, busy)
        XCTAssertTrue(LLMClient.freeLineError(URLError(.cancelled)) is URLError)
        let event = LLMError(message: "Manina AI Free is busy", reason: "busy"), consent = LLMError(message: "Allow first")
        XCTAssertEqual(LLMClient.freeLineError(event).localizedDescription, busy)
        XCTAssertEqual(LLMClient.freeLineError(consent).localizedDescription, "Allow first")  // the user's own step
        XCTAssertEqual(LLMError.trialRunEnded.message, busy)
    }

    func testClaimRefusalsReadAsBusyExceptTheirOwn() {
        for reason in ["all_slots_in_use", "queue_full", "spark_hot", "gpu_budget_hour", "telemetry_stale",
                       "global_cooldown", "recording_fault", "overflow_full", nil] {
            XCTAssertEqual(TrialError.refused(status: 503, reason: reason).localizedDescription,
                           TrialError.busy.localizedDescription, reason ?? "-")
        }
        XCTAssertEqual(TrialError.refused(status: 503, reason: "quota").localizedDescription, TrialError.usedUp.localizedDescription)
        XCTAssertEqual(TrialError.refused(status: 429, reason: "rate_limit_day").localizedDescription,
                       TrialError.usedUpToday.localizedDescription)
        XCTAssertEqual(TrialError.refused(status: 429, reason: nil).localizedDescription, TrialError.cooldown.localizedDescription)
        XCTAssertTrue(TrialError.cooldown.ownText)
        XCTAssertFalse(TrialError.busy.ownText)
        for text in [TrialError.busy, .waiting(0)].compactMap(\.errorDescription) + [LLMError.lineBusy] {
            for word in ["idle", "time", "error", "GPU", "temperature", "server", "slow"] {
                XCTAssertFalse(text.localizedCaseInsensitiveContains(word), "\(text): \(word)")
            }
        }
    }

    func testStepHeaderIsShortNumericAndCapped() {
        var step = Metrics.Step(frameMs: 1140, llmMs: 2310, hidMs: 420)
        step.settleMs = 3940
        XCTAssertEqual(step.header(gap: 6.08), "llm=2.3,frame=1.1,hid=0.4,settle=3.9,mode=stream,gap=6.1")
        step.snap = true
        step.frameMs = 1e9
        XCTAssertEqual(step.header(gap: -1), "llm=2.3,frame=999.9,hid=0.4,settle=3.9,mode=snap,gap=0.0")
        XCTAssertLessThanOrEqual(step.header(gap: 1e12).count, 80)
    }

    func testStepReportIsSentOnceAfterAReply() {
        let report = StepReport()
        report.finished(Metrics.Step())
        XCTAssertEqual(report.take(), [:])  // no reply to count the gap from
        report.replied(at: 100)
        report.finished(Metrics.Step(frameMs: 500, llmMs: 2000, hidMs: 100))
        XCTAssertEqual(report.take(at: 104),
                       [StepReport.header: "llm=2.0,frame=0.5,hid=0.1,settle=0.0,mode=stream,gap=4.0"])
        XCTAssertEqual(report.take(at: 105), [:])  // a retry of the same request does not send it again
        report.finished(Metrics.Step())
        report.clear()  // a new run
        XCTAssertEqual(report.take(), [:])
    }

    /// The run's far landings and recalibrations ride along, counts only; none: the header is as before.
    /// Where llm and gap went (first token, the time after the gesture, …), within the gateway's 12 pairs and 160
    /// characters, the pointer counts kept; the run's first request says how long the start took.
    func testStepReportSplitsTheStepAndTheStart() {
        let report = StepReport()
        report.runStarted(at: 10)
        report.opened(seconds: 6.25)
        XCTAssertEqual(report.take(at: 31)[StepReport.header], "start=21.0,open=6.2")
        XCTAssertNil(report.take(at: 32)[StepReport.header], "the start is sent once")
        report.farLanding()
        report.replied(at: 100)
        var step = Metrics.Step(frameMs: 500, llmMs: 6000, hidMs: 100)
        (step.firstTokenMs, step.afterMs, step.verdictMs, step.landingMs, step.imageMs, step.treeMs) = (2600, 3100, 400, 900, 120, 30)
        report.finished(step)
        let value = report.take(at: 105)[StepReport.header] ?? ""
        XCTAssertTrue(value.hasPrefix("llm=6.0,frame=0.5,hid=0.1,settle=0.0,mode=stream,gap=5.0,far=1,recal=0,ttft=2.6,after=3.1"), value)
        XCTAssertFalse(value.contains("treems"), "under 50 ms: not sent")
        XCTAssertLessThanOrEqual(value.split(separator: ",").count, StepReport.maxPairs, value)
        XCTAssertLessThanOrEqual(value.count, StepReport.maxLength, value)
    }

    /// The start's phases ride after start and open on the run's first request only, the first of each key, within
    /// the old gateway's 12 pairs and 160 characters; a new run starts without the last one's.
    func testStepReportSendsTheStartPhasesOnce() {
        let report = StepReport()
        report.runStarted(at: 10)
        report.phase("prep", seconds: 3.04)
        report.phase("cal", seconds: 0)
        report.phase("screen", seconds: 2.1)
        report.phase("screen", seconds: 9)  // not twice
        report.phase("leave", seconds: 4.26)
        report.phase("first", seconds: -1)
        report.phase("lease", seconds: 1e9)
        report.phase("go", seconds: 0.3)
        report.opened(seconds: 1)
        let value = report.take(at: 22)[StepReport.header] ?? ""
        XCTAssertEqual(value, "start=12.0,open=1.0,prep=3.0,cal=0.0,screen=2.1,leave=4.3,first=0.0,lease=999.9,go=0.3")
        XCTAssertLessThanOrEqual(value.split(separator: ",").count, StepReport.maxPairs, value)
        XCTAssertLessThanOrEqual(value.count, StepReport.maxLength, value)
        report.runStarted(at: 30)
        XCTAssertEqual(report.take(at: 31)[StepReport.header], "start=1.0", "the last run's phases are gone")
        report.runStarted(at: 40)
        for i in 0..<30 { report.phase("phase\(i)", seconds: 1) }
        let full = report.take(at: 41)[StepReport.header] ?? ""
        XCTAssertEqual(full.split(separator: ",").count, StepReport.maxPairs, full)
        XCTAssertLessThanOrEqual(full.count, StepReport.maxLength, full)
    }

    /// The last call's upload and new-connection seconds ride with the next step after ttft and after, once; a reused
    /// connection sends no conn; none recorded: the header is as before.
    func testStepReportCarriesTheNetworkSide() {
        let report = StepReport()
        report.replied(at: 100)
        var step = Metrics.Step(frameMs: 500, llmMs: 6000, hidMs: 100)
        (step.firstTokenMs, step.afterMs, step.verdictMs) = (2600, 3100, 400)
        report.network(upload: 1.26, connect: 0.84)
        report.finished(step)
        XCTAssertEqual(report.take(at: 105)[StepReport.header],
                       "llm=6.0,frame=0.5,hid=0.1,settle=0.0,mode=stream,gap=5.0,ttft=2.6,after=3.1,up=1.3,conn=0.8,verdict=0.4")
        report.replied(at: 200)
        report.network(upload: 0.2, connect: nil)
        report.finished(Metrics.Step(frameMs: 500, llmMs: 2000, hidMs: 100))
        XCTAssertEqual(report.take(at: 204)[StepReport.header], "llm=2.0,frame=0.5,hid=0.1,settle=0.0,mode=stream,gap=4.0,up=0.2")
        report.replied(at: 300)
        report.finished(Metrics.Step(frameMs: 500, llmMs: 2000, hidMs: 100))
        XCTAssertEqual(report.take(at: 304)[StepReport.header], "llm=2.0,frame=0.5,hid=0.1,settle=0.0,mode=stream,gap=4.0",
                       "sent once")
        report.network(upload: 1, connect: 1)
        report.clear()  // a new run
        report.replied(at: 400)
        report.finished(Metrics.Step(frameMs: 500, llmMs: 2000, hidMs: 100))
        XCTAssertFalse((report.take(at: 404)[StepReport.header] ?? "").contains("up="), "not the last run's")
    }

    /// Henry 2026-11-27: the lease is claimed at once, beside the rest of the start, not after the first frame.
    @MainActor func testStartupLeaseClaimsBesideTheStart() async throws {
        var events: [String] = []
        let lease = StartupLease(claim: { _ in events.append("claim asked"); try await Task.sleep(nanoseconds: 50_000_000); events.append("claimed") })
        await Task.yield()
        events.append("first frame")  // the start goes on while the claim is on its way
        try await lease.value()
        events.append("first call")
        XCTAssertEqual(events, ["claim asked", "first frame", "claimed", "first call"])
        try await StartupLease(claim: nil).value()  // one's own model: nothing to wait for
    }

    /// A start that fails waits for a claim on its way, so the release that follows gives that lease back now.
    @MainActor func testFailedStartReleasesALeaseOnItsWay() async {
        var events: [String] = []
        let lease = StartupLease(claim: { _ in try await Task.sleep(nanoseconds: 50_000_000); events.append("claimed") })
        await Task.yield()
        events.append("first frame failed")
        await lease.settle()
        events.append("released")  // Trial.shared.end(end) in prepareAgent's catch
        XCTAssertEqual(events, ["first frame failed", "claimed", "released"])
    }

    /// A claim waiting in line is called off when the start fails or is stopped: no lease comes after the release.
    @MainActor func testFailedStartCallsOffAClaimWaitingInLine() async {
        var claimed = false
        let lease = StartupLease(claim: { onWait in
            onWait()
            try await Task.sleep(nanoseconds: 30_000_000_000)  // the line's next poll
            claimed = true
        })
        await Task.yield()
        XCTAssertTrue(lease.queued)
        let began = Date()
        await lease.settle()
        XCTAssertFalse(claimed)
        XCTAssertLessThan(Date().timeIntervalSince(began), 5)
    }

    /// Stop while the run waits for its lease: the claim is cancelled with it.
    @MainActor func testStopCancelsTheLeaseWait() async {
        let lease = StartupLease(claim: { onWait in onWait(); try await Task.sleep(nanoseconds: 30_000_000_000) })
        let waiting = Task { @MainActor in try await lease.value() }
        await Task.yield()
        waiting.cancel()
        do { try await waiting.value; XCTFail("not cancelled") } catch { XCTAssertTrue(error is CancellationError, "\(error)") }
    }

    /// Every model client with the same limits shares one session (warm connections across a run's clients and runs).
    func testModelClientsShareOneSessionPerLimits() {
        XCTAssertTrue(NetPool.session(request: 75, resource: 180) === NetPool.session(request: 75, resource: 180))
        XCTAssertFalse(NetPool.session(request: 75, resource: 180) === NetPool.session(request: 30, resource: 90))
        XCTAssertFalse(NetPool.session(request: 2.5, resource: 2.5) === NetPool.session(request: 2.5, resource: 2.5, ephemeral: true))
        // a call that timed out: the next one gets a new session (a new connection), the other pools stay
        let dead = NetPool.session(request: 75, resource: 180), other = NetPool.session(request: 30, resource: 90)
        NetPool.renew(dead)
        XCTAssertFalse(NetPool.session(request: 75, resource: 180) === dead)
        XCTAssertTrue(NetPool.session(request: 30, resource: 90) === other)
        let session = NetPool.session(request: 30, resource: 90)
        XCTAssertEqual(session.configuration.timeoutIntervalForRequest, 30)
        XCTAssertEqual(session.configuration.timeoutIntervalForResource, 90)
    }

    func testStepReportCarriesThePointersTrouble() {
        let report = StepReport()
        report.farLanding(); report.farLanding(); report.recalibrated()
        report.replied(at: 100)
        report.finished(Metrics.Step(frameMs: 500, llmMs: 2000, hidMs: 100))
        let value = report.take(at: 104)[StepReport.header] ?? ""
        XCTAssertEqual(value, "llm=2.0,frame=0.5,hid=0.1,settle=0.0,mode=stream,gap=4.0,far=2,recal=1")
        XCTAssertLessThanOrEqual(value.count, 160, "the gateway drops a longer value")
        report.clear()
        report.replied(at: 200)
        report.finished(Metrics.Step())
        XCTAssertFalse((report.take(at: 201)[StepReport.header] ?? "").contains("far="), "a new run starts at 0")
    }

    /// With pointer trouble the step also says the span the pointer moved by and how many mid-run calibrations
    /// were undone; without trouble neither is sent.
    func testStepReportCarriesTheSpanAndUndoneCalibrationsWithTrouble() {
        let report = StepReport()
        report.pointerSpan(w: 510, h: 1085)
        report.replied(at: 100)
        report.finished(Metrics.Step(frameMs: 500, llmMs: 2000, hidMs: 100))
        XCTAssertFalse((report.take(at: 104)[StepReport.header] ?? "").contains("spw="), "no trouble: no span")
        report.farLanding(); report.recalibrated(); report.calibrationUndone()
        report.replied(at: 110)
        report.finished(Metrics.Step(frameMs: 500, llmMs: 2000, hidMs: 100))
        let value = report.take(at: 114)[StepReport.header] ?? ""
        XCTAssertTrue(value.contains(",far=1,recal=1,back=1,spw=510,sph=1085"), value)
        XCTAssertLessThanOrEqual(value.count, 160)
    }

    /// #1395: a confirm waiting on the free line is asked again, and 10 minutes before the 90-minute end.
    func testWaitingAskIsRemindedAndWarnsBeforeTheFreeRunEnds() {
        let now = Date()
        let own = AppModel.reminders(title: "t", body: "b", leaseEnds: nil, now: now)
        XCTAssertEqual(own.map(\.after), [120, 600, 1800])
        let free = AppModel.reminders(title: "t", body: "b", leaseEnds: now.addingTimeInterval(Trial.runLimit - 60), now: now)
        XCTAssertEqual(free.map(\.after), [120, 600, 1800, Trial.runLimit - 660])
        XCTAssertEqual(free.last?.title, String(localized: "Free run ends in 10 minutes"))
        let late = AppModel.reminders(title: "t", body: "b", leaseEnds: now.addingTimeInterval(900), now: now)
        XCTAssertEqual(late.map(\.after), [120, 300, 600])  // nothing past the end
        XCTAssertTrue(AppModel.reminders(title: "t", body: "b", leaseEnds: now.addingTimeInterval(30), now: now).isEmpty)
    }

    /// A key run closes after 60 minutes with no model call: the 2, 10 and 30 minute reminders stay, the waiting ask
    /// warns about 58 minutes in, and reminds nothing after the run is closed.
    func testAWaitingKeyRunWarnsBeforeItIsPaused() {
        let keyRun = AppModel.reminders(title: "t", body: "b", leaseEnds: nil, keyIdle: Trial.keyIdle, now: Date())
        XCTAssertEqual(keyRun.map(\.after), [120, 600, 1800, Trial.keyIdle - 120])
        XCTAssertEqual(Trial.keyIdle - 120, 3480)
        XCTAssertEqual(keyRun.last?.title, String(localized: "Run pauses in 2 minutes"))
        XCTAssertTrue(keyRun.last?.body.contains("b") == true, "the ask itself stays in the warning")
        XCTAssertTrue(keyRun.last?.body.contains("60 minutes") == true, "the warning names the gateway's idle limit")
    }
}
