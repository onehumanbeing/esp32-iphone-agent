import XCTest
@testable import IPhoneAgent

/// Chats: earlier turns as prompt text, "continue", and the summary a stopped run leaves.
@MainActor final class ChatTests: XCTestCase {
    /// The words are heard in the iPhone's first language, and the planner is told that language.
    func testTheUsersLanguageIsTheIPhonesFirstOne() {
        XCTAssertEqual(Dictation.locale("en-US"), "en-US")
        XCTAssertEqual(Dictation.locale("zh-Hans-CN"), "zh-CN")
        XCTAssertEqual(Dictation.locale("zh-Hant-TW"), "zh-Hant-TW")
        XCTAssertEqual(Dictation.locale(nil), "en-US")
        // an English iPhone with Chinese second in the list is English
        XCTAssertEqual(Dictation.recognizer(languages: ["en-US", "zh-Hans-CN"])?.locale.identifier.prefix(2), "en")
        XCTAssertTrue(IntentChat.system(name: "Manina", phone: "en-US").contains("iPhone's language (en-US)"))
    }

    /// The planner is told the language of the newest words, so Chinese saved intents do not turn an English chat Chinese.
    func testThePlannerIsToldTheLanguageOfTheNewestWords() {
        XCTAssertEqual(IntentChat.language("Check the weather in Tokyo and save it to a new note"), "English")
        XCTAssertEqual(IntentChat.language("打开计算器算一下七乘以八"), "Chinese")
        XCTAssertNil(IntentChat.language("ok"))
        XCTAssertTrue(IntentChat.system(name: "Manina", writes: "English").contains("newest message is in English"))
    }

    /// A saved intent is not reused for words with a number it does not have.
    func testASavedIntentWithOtherNumbersIsAnotherTask() {
        let saved = SavedTask(name: "计算器算 12×3", prompt: "打开计算器，输入 12 乘以 3，读出结果")
        XCTAssertTrue(IntentChat.differs("打开计算器算一下 7 乘以 8", from: saved))
        XCTAssertFalse(IntentChat.differs("再算一次 12 乘 3", from: saved))
        XCTAssertFalse(IntentChat.differs("run the calculator one", from: saved))
    }

    func testEarlierTurnsBecomePromptText() {
        let turns = [ChatTurn(ask: "Read my Bilibili favorites", run: "r1", outcome: "done", answer: "3 titles",
                              items: ["A", "B", "C"])]
        XCTAssertEqual(ChatContext.render(turns), "User: Read my Bilibili favorites\nResult (done): 3 titles\nCollected 3 items: A; B; C")
    }

    func testRenderKeepsTheNewestTurnsWithinTheLimit() {
        let turns = (1...10).map { ChatTurn(ask: "task \($0) " + String(repeating: "x", count: 900), run: "", outcome: "done", answer: "ok") }
        let text = ChatContext.render(turns)
        XCTAssertLessThanOrEqual(text.count, ChatContext.maxChars + 1)
        XCTAssertTrue(text.contains("task 10"))
        XCTAssertFalse(text.contains("task 6 "))
    }

    func testContinueWords() {
        XCTAssertTrue(ChatContext.isContinue("继续"))
        XCTAssertTrue(ChatContext.isContinue(" Continue. "))
        XCTAssertFalse(ChatContext.isContinue("continue reading the second folder"))
    }

    func testStopSummarySaysWhatWasDoneAndWhatIsLeft() {
        var book = Notebook()
        book.add(["A", "B"])
        book.setProgress("folder 1 of 3")
        let steps: [JObject] = [["action": .str("plan"), "plan": .str("1. x")],
                                ["action": .str("swipe"), "x1": .int(1), "y1": .int(2), "x2": .int(3), "y2": .int(4)],
                                ["action": .str("stopped")]]
        let s = ChatContext.stopSummary(steps: steps, plan: "1. x", notebook: book)
        XCTAssertTrue(s.hasPrefix("Stopped after 1 step (stopped). Last action: {\"action\": \"swipe\""))
        XCTAssertTrue(s.contains("Progress: folder 1 of 3. 2 items collected."))
    }

    func testThreadsAreSavedAndTheLatestReopens() {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let store = ThreadStore(folder: folder)
        store.append(ChatTurn(ask: "a", run: "r", outcome: "done", answer: "ok"))
        XCTAssertEqual(ThreadStore(folder: folder).current.turns.map(\.ask), ["a"])
        store.newChat()
        XCTAssertTrue(store.current.turns.isEmpty)
    }

    @MainActor func testALongAskGetsANameAndAShortOneKeepsItsWords() async {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let store = ThreadStore(folder: folder)
        var asked: [String] = []
        store.namer = { _, kind in asked.append(kind); return kind == "chat" ? "Lunch prices" : "Compare lunch" }
        let long = "open the food app and compare the price of three lunches near me"
        store.append(ChatTurn(ask: long, run: "r1", outcome: "done", answer: "ok"))
        store.append(ChatTurn(ask: "again", run: "r2", outcome: "done", answer: "ok"))
        for _ in 0..<20 where store.current.turns.first?.title == nil || store.current.title == nil { await Task.yield() }
        XCTAssertEqual(asked.sorted(), ["chat", "run"])  // "again" is a title already
        XCTAssertEqual(store.current.turns.map(\.title), ["Compare lunch", nil])
        XCTAssertEqual(ThreadStore.title(ThreadStore(folder: folder).current), "Lunch prices")
        // no name (no line, offline): the first words, as before
        let plain = ThreadStore(folder: folder.appendingPathComponent("b"))
        plain.namer = { _, _ in nil }
        plain.append(ChatTurn(ask: long, run: "r", outcome: "done", answer: "ok"))
        await Task.yield()
        XCTAssertEqual(ThreadStore.title(plain.current), long)
    }

    func testWhatARunSaysBack() {
        var turn = ChatTurn(ask: "find it", run: "r", outcome: "done", answer: "Done: find it")
        XCTAssertNil(turn.said)  // only repeats the task
        XCTAssertEqual(RunReply.text(turn), "")
        turn.answer = "It is 12 yuan"
        turn.items = ["a", "b"]
        XCTAssertEqual(RunReply.text(turn), "It is 12 yuan\n1. a\n2. b")
    }

    func testTheChatGoesIntoBothPrompts() async {
        let model = FakeModel { n in n == 1 ? "1. go" : "THINK: ok\nDO: done ok" }
        let agent = AgentLoop(phone: FakeGestures(), screen: FakeScreen(), actor: model, planner: model, trace: nil)
        agent.chatContext = "User: earlier\nResult (done): fine"
        XCTAssertTrue(agent.actorPrompt.hasSuffix("progress of this run):\nUser: earlier\nResult (done): fine"))
    }
}
