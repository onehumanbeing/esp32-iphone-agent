import XCTest
@testable import IPhoneAgent

/// Runs read back from trace folders (what the Runs list and the replay player show), and saved intents.
@MainActor final class StoreTests: XCTestCase {
    /// 2026-11-13: Home's intent list never shows a whole phone number; the intent keeps it.
    func testListSubtitlesMaskPhoneNumbers() {
        XCTAssertEqual(IntentStore.maskingNumbers("Call 12345678901 and book"), "Call 123••••••01 and book")
        XCTAssertEqual(IntentStore.maskingNumbers("Text +1 555-010-0199: hi"), "Text +155••••••99: hi")
        XCTAssertEqual(IntentStore.maskingNumbers("给 123 4567 8901 发消息"), "给 123••••••01 发消息")
        XCTAssertEqual(IntentStore.maskingNumbers("Set an alarm for 7:00, 3 times, room 12345"), "Set an alarm for 7:00, 3 times, room 12345")
    }

    func testEmptyActiveRunIsNotFailedButAbandonedRunIs() {
        let run = Run(id: "pending", folder: URL(fileURLWithPath: "/tmp/pending"),
                      task: "Open Notes", date: Date(), steps: [])
        XCTAssertEqual(run.outcome(isActive: true), .running)
        XCTAssertEqual(run.outcome(isActive: false), .failed)
    }

    func testRunIsReadBackWithFramesOutcomeAndDuration() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let traces = TraceStore(root: root)
        traces.start(task: "Open Settings")
        traces.write(Data([0xFF, 0xD8]), kind: "llm", ["role": .str("actor")])
        traces.write(kind: "step", ["action": .str("tap"), "x": .int(500), "y": .int(300), "changed": .bool(true)])
        traces.write(kind: "llm", ["role": .str("actor"), "usage": .obj(["prompt_tokens": .int(1200), "completion_tokens": .int(300)])])
        traces.write(kind: "step", ["action": .str("done"), "answer": .str("ok")])

        let store = RunStore(traces: traces)
        store.reload()
        let run = try XCTUnwrap(store.runs.first)
        XCTAssertEqual(run.task, "Open Settings")
        XCTAssertEqual(run.steps.count, 2)
        XCTAssertEqual(run.moves.count, 1)
        XCTAssertEqual(run.outcome, .done)
        XCTAssertNotNil(run.steps[0].frame)
        XCTAssertNotNil(run.duration)
        XCTAssertEqual(run.modelCalls, 2)
        XCTAssertEqual(run.tokens, 1500)
        XCTAssertTrue(run.stats.hasSuffix("2 AI calls · 2k tokens"))
        XCTAssertEqual(StepText.title(run.steps[0].action), "Tap at 500, 300")
        try? FileManager.default.removeItem(at: root)
    }

    func testIntentsAreSavedAndDeleted() {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let store = IntentStore(defaults: defaults)
        XCTAssertFalse(store.items.isEmpty)  // seeded with the examples
        store.add(name: "", prompt: "Open Notes and write hello")
        XCTAssertEqual(store.items.first?.name, "Open Notes and write hello")
        XCTAssertEqual(IntentStore(defaults: defaults).items.count, store.items.count)
        store.delete(at: IndexSet(integer: 0))
        XCTAssertEqual(IntentStore(defaults: defaults).items.first?.name, IntentStore.text.name)  // the templates lead
    }

    /// Text and call come first, as templates that do not run until their blanks are filled in; an install that
    /// already has intents gets them once at the top, and deleting them sticks.
    func testTextAndCallTemplatesLeadAndNeedEditing() {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let fresh = IntentStore(defaults: defaults)
        XCTAssertEqual(fresh.items.prefix(2).map(\.name), [IntentStore.text.name, IntentStore.call.name])
        XCTAssertTrue(fresh.items[0].unfilled && fresh.items[1].unfilled)
        XCTAssertFalse(IntentStore.note.unfilled)
        XCTAssertFalse(IntentStore.unfilled("Call Mom and talk about dinner"))

        let old = UserDefaults(suiteName: UUID().uuidString)!
        old.set(try? JSONEncoder().encode([IntentStore.note]), forKey: "savedTasks")
        old.set(true, forKey: "seededDiagnosticsIntent")
        let store = IntentStore(defaults: old)
        XCTAssertEqual(store.items.map(\.name), [IntentStore.text.name, IntentStore.call.name, IntentStore.note.name])
        store.delete(at: IndexSet(integer: 0))
        XCTAssertEqual(IntentStore(defaults: old).items.count, 2)
    }

    func testCallGuideOnlyForCallTasks() {
        XCTAssertTrue(Calls.isCall("Call Mom and talk about dinner"))
        XCTAssertTrue(Calls.isCall("打电话给妈妈，聊晚饭"))
        XCTAssertFalse(Calls.isCall("在淘宝把耳机加到购物车"))
        XCTAssertFalse(Calls.isCall("Open Settings on this iPhone and recall the last note"))
        XCTAssertEqual(Calls.prompt("Open Notes"), "")
        XCTAssertEqual(try Actions.parseCommand("say \"你好，我是助手\""), ["action": .str("say"), "text": .str("你好，我是助手")])
    }

    /// A call asked for while the app was in the background (Siri, Shortcuts, a widget): the guide waits and goes up
    /// only once the app is active. Our test iPhone X: the sheet presented from the background crashed UIKit.
    func testTheCallGuideWaitsForTheAppToBeActive() {
        let seen = CallGuide.seen
        defer { CallGuide.seen = seen }
        CallGuide.seen = false
        let guide = CallGuide()
        XCTAssertTrue(guide.holds("打电话给妈妈", intent: nil))
        XCTAssertNotNil(guide.pending)
        XCTAssertNil(guide.shown, "nothing is presented while it only waits")
        guide.show(active: false)
        XCTAssertNil(guide.shown, "not from the background")
        guide.show(active: true)
        XCTAssertEqual(guide.shown?.task, "打电话给妈妈")
        guide.closed()
        XCTAssertNil(guide.shown)
        XCTAssertNil(guide.pending, "dismissed: nothing waits any more")
        guide.show(active: true)
        XCTAssertNil(guide.shown)
    }

    func testDeletingRunRemovesRecordingAndPersistsAfterReload() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let traces = TraceStore(root: root)
        traces.start(task: "Open Notes")
        traces.write(Data([0xFF, 0xD8]), kind: "step", ["action": .str("done")])
        let store = RunStore(traces: traces)
        store.reload()
        let run = try XCTUnwrap(store.runs.first)

        try store.delete(run)

        XCTAssertFalse(FileManager.default.fileExists(atPath: run.folder.path))
        XCTAssertTrue(store.runs.isEmpty)
        store.reload()
        XCTAssertTrue(store.runs.isEmpty)
    }

    /// Runs tab › Delete All Runs: every run but the one in progress goes; Delete Failed Runs keeps the done ones too.
    func testBulkDeleteRemovesAllButTheActiveRun() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let lasts = ["20261120-100000": "done", "20261120-100100": "error", "20261120-100200": "stopped", "20261120-100300": "error"]
        for (name, last) in lasts {
            let folder = root.appendingPathComponent(name)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data("{\"kind\":\"task\",\"task\":\"t\"}\n{\"kind\":\"step\",\"action\":\"\(last)\"}\n".utf8)
                .write(to: folder.appendingPathComponent("steps.jsonl"))
        }
        let store = RunStore(traces: TraceStore(root: root))
        store.reload()
        let active = "20261120-100300"  // in progress: its swipe is disabled, so bulk delete skips it too

        let failed = AppModel.bulkDeletable(store.runs, failedOnly: true) { $0.id != active }
        XCTAssertEqual(failed.map(\.id), ["20261120-100100"])

        for run in AppModel.bulkDeletable(store.runs, failedOnly: false, canDelete: { $0.id != active }) { try store.delete(run) }
        store.reload()
        XCTAssertEqual(store.runs.map(\.id), [active])
    }

    func testFailedDiskRemovalKeepsRunVisibleAndReportsError() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let traces = TraceStore(root: root)
        traces.start(task: "Open Notes")
        let store = RunStore(traces: traces)
        store.reload()
        let run = try XCTUnwrap(store.runs.first)
        try FileManager.default.removeItem(at: run.folder)

        XCTAssertThrowsError(try store.delete(run))
        XCTAssertEqual(store.runs.map(\.id), [run.id])
    }

    func testFailedStartupCardAndDeleteTargetUseStoredRunInsteadOfPreviousAgentCache() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let traces = TraceStore(root: root)
        traces.start(task: "New task that could not start")
        traces.write(Data([0xFF, 0xD8]), kind: "step", ["action": .str("error"), "reason": .str("Could not leave app")])
        let store = RunStore(traces: traces)
        store.reload()
        let stored = try XCTUnwrap(store.run(try XCTUnwrap(traces.dir).lastPathComponent))
        let oldSteps: [JObject] = [["action": .str("tap")], ["action": .str("done")]]

        let card = try XCTUnwrap(RunCardSnapshot.select(running: false, liveTask: "Previous completed task",
                                                       liveSteps: oldSteps, liveFrame: Data([1]), storedRun: stored))

        XCTAssertEqual(card.task, stored.task)
        XCTAssertEqual(card.lastStep?["action"]?.str, "error")
        XCTAssertEqual(card.moveCount, 0)
        XCTAssertNil(card.frame)
        XCTAssertEqual(card.cover, stored.cover)
        XCTAssertEqual(card.storedRun?.id, stored.id)
        XCTAssertNil(RunCardSnapshot.select(running: false, liveTask: "Deleted task", liveSteps: oldSteps,
                                           liveFrame: Data([1]), storedRun: nil))
    }

    func testDeletingLastRunCardsRunHidesTheCard() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let traces = TraceStore(root: root)
        for (folder, task) in [("20260101-090000", "Older run"), ("20260101-100000", "Last run")] {
            traces.open(root.appendingPathComponent(folder))
            traces.write(kind: "task", ["task": .str(task)])
        }
        let id = "20260101-100000"
        let store = RunStore(traces: traces)
        store.reload()
        let card = try XCTUnwrap(RunCardSnapshot.select(running: false, liveTask: "", liveSteps: [], liveFrame: nil,
                                                       storedRun: store.run(id)))
        let target = try XCTUnwrap(card.storedRun)
        XCTAssertEqual(target.id, id)

        try store.delete(target)

        XCTAssertNil(store.run(id))
        XCTAssertEqual(store.runs.map(\.task), ["Older run"])
        XCTAssertNil(RunCardSnapshot.select(running: false, liveTask: "", liveSteps: [], liveFrame: nil,
                                           storedRun: store.run(id)))
    }

    func testActiveRunCardUsesLiveProgressAndOffersNoStoredDeleteTarget() throws {
        let old = Run(id: "old", folder: URL(fileURLWithPath: "/tmp/old"), task: "Old task", date: Date(), steps: [])
        let frame = Data([1, 2, 3])
        let card = try XCTUnwrap(RunCardSnapshot.select(running: true, liveTask: "Current task",
                                                       liveSteps: [["action": .str("tap")]], liveFrame: frame,
                                                       storedRun: old))
        XCTAssertEqual(card.task, "Current task")
        XCTAssertEqual(card.moveCount, 1)
        XCTAssertEqual(card.frame, frame)
        XCTAssertNil(card.cover)
        XCTAssertNil(card.storedRun)
    }

    func testToolsReadSearchAnswersAndRefuseBadFiles() throws {
        let exa = #"{"results":[{"title":"清闲智能","url":"https://qingxian.com/","text":"动态人机工学椅 OC1"}]}"#
        XCTAssertEqual(ToolRunner.text(Data(exa.utf8)), "- 清闲智能: 动态人机工学椅 OC1 (https://qingxian.com/)")
        XCTAssertEqual(ToolRunner.text(Data(#"{"result":"42"}"#.utf8)), "42")
        XCTAssertEqual(ToolRunner.text(Data("plain".utf8)), "plain")

        let store = ToolStore(defaults: UserDefaults(suiteName: "tools-" + UUID().uuidString)!)
        XCTAssertNotNil(store.add(json: Data("nope".utf8)))
        XCTAssertNotNil(store.add(json: Data(#"{"id":"web","title":"t","about":"a","url":"https://x.y"}"#.utf8)), "a built-in's id")
        XCTAssertNotNil(store.add(json: Data(#"{"id":"docs","title":"t","about":"a","url":"http://x.y"}"#.utf8)), "https only")
        XCTAssertNil(store.add(json: Data(#"{"id":"docs","title":"Docs","about":"Search our docs.","url":"https://x.y/s"}"#.utf8)))
        XCTAssertEqual(store.imported.map(\.id), ["docs"])
        XCTAssertTrue(ToolStore.prompt([]).isEmpty, "no tool on: the prompt says nothing")

        let tool = try XCTUnwrap(store.imported.first)
        let request = try XCTUnwrap(ToolRunner.request(tool, query: "q", key: "k", run: "r1"))
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer k")
        XCTAssertEqual(request.value(forHTTPHeaderField: "X-Run-ID"), "r1")
        let sent = try XCTUnwrap(JSONSerialization.jsonObject(with: request.httpBody ?? Data()) as? [String: Any])
        XCTAssertEqual(sent["query"] as? String, "q")
        // export → import on another iPhone: the same tools, a keyless one stays keyless
        XCTAssertNil(store.add(json: Data(#"{"id":"wiki","title":"Wiki","about":"a","url":"https://w.k/s","key_header":null}"#.utf8)))
        let other = ToolStore(defaults: UserDefaults(suiteName: "tools-" + UUID().uuidString)!)
        XCTAssertNil(other.add(json: store.export()))
        XCTAssertEqual(other.imported, store.imported)
        XCTAssertNil(other.imported.last?.key_header)
        XCTAssertNotNil(other.add(json: Data(#"[{"id":"ok_one","title":"t","about":"a","url":"https://x.y"},{"id":"bad","title":"t","about":"a","url":"http://x.y"}]"#.utf8)))
        XCTAssertFalse(other.imported.contains { $0.id == "ok_one" }, "a list is added whole or not at all")
        store.remove("docs")
        store.remove("wiki")
        XCTAssertTrue(store.imported.isEmpty)
    }

    /// Manina AI Search without a key: the switch stays as the user left it, but the tool is not in use.
    func testManinaSearchNeedsAKey() {
        let store = ToolStore(defaults: UserDefaults(suiteName: "tools-" + UUID().uuidString)!)
        XCTAssertTrue(store.enabled.contains(ToolStore.handsy.id), "on by default")
        XCTAssertFalse(store.usable(ToolStore.handsy, keyed: false))
        XCTAssertTrue(store.usable(ToolStore.handsy, keyed: true))
    }

    func testPruneKeepsNewestAndReferencedRunsAndFitsTheBudget() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("prune-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let names = ["20261101-100000", "20261102-100000", "20261103-100000", "20261104-100000"]
        for name in names {
            let d = root.appendingPathComponent(name)
            try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
            try Data(count: 100_000).write(to: d.appendingPathComponent("001.jpg"))
        }
        // Under the budget: nothing goes.
        XCTAssertEqual(TraceStore.prune(root, keep: [], budget: 10_000_000), [])
        // Over it: the oldest unreferenced runs go; the newest and the intent's run stay.
        let removed = TraceStore.prune(root, keep: ["20261101-100000"], budget: 1)
        XCTAssertEqual(removed, ["20261102-100000", "20261103-100000"])
        let left = try FileManager.default.contentsOfDirectory(atPath: root.path).sorted()
        XCTAssertEqual(left, ["20261101-100000", "20261104-100000"])
    }

    /// Debug builds keep every trace, video too (2026-11-27: the 300 MB budget deleted a night of test runs before
    /// they were copied off); Release still drops old runs' video.
    func testDebugBuildsKeepEveryTrace() throws {
        XCTAssertTrue(TraceStore.keepsAll, "tests run a Debug build")
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("keep-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root); TraceStore.keepsAll = true }
        let video = root.appendingPathComponent("20261101-100000/video")
        try FileManager.default.createDirectory(at: video, withIntermediateDirectories: true)
        try Data(count: 10).write(to: video.appendingPathComponent("0001.jpg"))
        let store = TraceStore(root: root), later = Date().addingTimeInterval(30 * 86_400)
        store.pruneVideo(now: later)
        XCTAssertTrue(FileManager.default.fileExists(atPath: video.path))
        TraceStore.keepsAll = false  // as in Release
        store.pruneVideo(now: later)
        XCTAssertFalse(FileManager.default.fileExists(atPath: video.path))
    }

    func testPruneKeepsEachIntentsNewestRun() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("prune-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let runs = [("20261101-100000", "A"), ("20261102-100000", "A"), ("20261103-100000", nil), ("20261104-100000", "B")]
        for (name, intent) in runs {
            let d = root.appendingPathComponent(name)
            try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
            let head = intent.map { #"{"n": 1, "kind": "task", "intent": "\#($0)"}"# } ?? #"{"n": 1, "kind": "task"}"#
            try Data((head + "\n").utf8).write(to: d.appendingPathComponent("steps.jsonl"))
            try Data(count: 100_000).write(to: d.appendingPathComponent("001.jpg"))
        }
        let removed = TraceStore.prune(root, keep: [], budget: 1)
        XCTAssertEqual(removed, ["20261101-100000", "20261103-100000"], "A's older run and the run of no intent go")
    }

    /// Home's drag (2026-12-07): the new order is the list's, and it is kept.
    func testIntentsKeepTheOrderTheyAreDraggedInto() {
        let defaults = UserDefaults(suiteName: "intent-order-\(UUID())")!
        let store = IntentStore(defaults: defaults)
        let names = store.items.map(\.name)
        store.move(from: [0], to: names.count)  // the first to the end
        XCTAssertEqual(store.items.map(\.name), Array(names.dropFirst()) + [names[0]])
        XCTAssertEqual(IntentStore(defaults: defaults).items.map(\.name), store.items.map(\.name))
        store.move(from: [store.items.count - 1], to: 0)  // and back
        XCTAssertEqual(IntentStore(defaults: defaults).items.map(\.name), names)
    }

    /// A template's blanks are filled for one run (FillBlanksSheet, 2026-12-07): each blank once, in order.
    func testATemplatesBlanksAreFilledForOneRun() {
        let text = "给[联系人]发短信：[内容]"
        XCTAssertEqual(FillBlanksSheet.blanks(in: text), ["[联系人]", "[内容]"])
        XCTAssertEqual(FillBlanksSheet.filled(text, blanks: ["[联系人]", "[内容]"], values: [" 张三 ", "晚点到"]), "给张三发短信：晚点到")
        let twice = "Call [who] and tell [who] about [topic]"
        XCTAssertEqual(FillBlanksSheet.blanks(in: twice), ["[who]", "[topic]"])
        XCTAssertEqual(FillBlanksSheet.filled(twice, blanks: ["[who]", "[topic]"], values: ["Mom", "dinner"]),
                       "Call Mom and tell Mom about dinner")
        XCTAssertEqual(FillBlanksSheet.blanks(in: "打开备忘录写 hello"), [])
        XCTAssertFalse(IntentStore.unfilled(FillBlanksSheet.filled(text, blanks: ["[联系人]", "[内容]"], values: ["a", "b"])))
    }

    /// An intent's learned steps name their run by its time, not its folder name (2026-12-07).
    func testALearnedRunIsNamedByItsTime() {
        let date = DateComponents(calendar: .current, year: 2026, month: 12, day: 7, hour: 1, minute: 26).date!
        let shown = IntentDetailView.runTime("20261207-012600")
        XCTAssertEqual(shown, date.formatted(.dateTime.month(.abbreviated).day().hour().minute()))
        XCTAssertFalse(shown.contains("2026"))
        XCTAssertEqual(IntentDetailView.runTime("20261207-012600", date: date), shown)
        XCTAssertEqual(IntentDetailView.runTime("rec-odd"), "rec-odd")  // not a time: as it is
    }

    /// Any [words] is a blank (2026-12-07), 【】 and ［］ too; not an empty or overlong pair, not across lines.
    func testAnyBracketedWordsAreABlank() {
        let text = "提醒我 [时间] 去【地点】，带上［东西］，[时间] 前出发"
        XCTAssertEqual(IntentStore.blanks(in: text), ["[时间]", "【地点】", "［东西］"])
        XCTAssertEqual(IntentStore.blanks(in: text).map(FillBlanksSheet.label), ["时间", "地点", "东西"])
        XCTAssertEqual(FillBlanksSheet.filled(text, blanks: IntentStore.blanks(in: text), values: ["8点", "公司", "电脑"]),
                       "提醒我 8点 去公司，带上电脑，8点 前出发")
        XCTAssertTrue(IntentStore.unfilled("Remind me at [time]"))
        for plain in ["打开设置", "选第 [ ] 项", "[]", "[" + String(repeating: "长", count: 21) + "]", "[a\nb]"] {
            XCTAssertFalse(IntentStore.unfilled(plain), plain)
        }
        XCTAssertEqual(IntentStore.blankName("[ 联系人 ]"), "联系人")
        XCTAssertEqual(ShortcutRun.fill("提醒我 [时间] 去【地点】", input: "8点\n公司"), "提醒我 8点 去公司")
    }

    /// An intent with recorded or learned steps keeps its brackets as text (2026-12-07): it was saved from what was
    /// done, so it replays as before; only the six template blanks still count there. A typed one: any [words].
    func testBracketsInARecordedIntentAreText() {
        var typed = SavedTask(name: "t", prompt: "Search [iPhone 17] and text [who]")
        XCTAssertEqual(typed.blanks, ["[who]"], "an intent from before the rule: only the six template blanks")
        typed.typedBlanks = true
        XCTAssertEqual(typed.blanks, ["[iPhone 17]", "[who]"])
        typed.steps = [RecordedStep(action: ["action": .str("tap")], sure: true, frame: nil)]
        XCTAssertEqual(typed.blanks, ["[who]"], "recorded steps: its words describe what was done")
        var saved = SavedTask(name: "s", prompt: "打开【微信】看看消息")
        saved.typedBlanks = true
        saved.refRun = "20261201-101010"
        XCTAssertFalse(saved.unfilled)
        XCTAssertEqual(ShortcutRun.fill(saved.prompt, input: "", any: saved.anyBlanks), saved.prompt)
        let store = IntentStore(defaults: UserDefaults(suiteName: "blanks-\(UUID())")!)
        store.add(name: "r", prompt: "Remind me at 【time】")
        XCTAssertEqual(store.items[0].blanks, ["【time】"], "a new intent: any [words]")
    }
}
