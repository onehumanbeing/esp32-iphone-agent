import XCTest
@testable import IPhoneAgent

final class IntentChatTests: XCTestCase {
    func testParsesAnIntent() {
        let reply = IntentChat.parse("""
        Sure. {"say":"Here is the plan.","intent":{"name":"7 AM alarm","prompt":"Set an alarm for 7:00 AM every day","steps":["1. Open Clock","2) Tap +","Save"],"minutes":1,"read_only":false,"icon":"alarm.fill","color":"blue"}} done
        """)
        XCTAssertEqual(reply.say, "Here is the plan.")
        XCTAssertEqual(reply.intent?.name, "7 AM alarm")
        XCTAssertEqual(reply.intent?.steps, ["Open Clock", "Tap +", "Save"])  // the card numbers them itself
        XCTAssertEqual(reply.intent?.minutes, 1)
        XCTAssertEqual(reply.intent?.readOnly, false)
        XCTAssertEqual(reply.intent?.icon, "alarm.fill")
        XCTAssertEqual(reply.intent?.plan, "1. Open Clock\n2. Tap +\n3. Save")
    }

    func testParsesAQuestionWithAnswers() {
        let reply = IntentChat.parse(#"{"say":"Which dates?","options":["This month"," All of them "]}"#)
        XCTAssertEqual(reply.say, "Which dates?")
        XCTAssertEqual(reply.options, ["This month", "All of them"])
        XCTAssertNil(reply.intent)
    }

    func testPlainWordsAreAnAnswer() {
        XCTAssertEqual(IntentChat.parse(" Hello there. "), IntentChat.Reply(say: "Hello there."))
        XCTAssertEqual(IntentChat.parse("{broken").say, "{broken")
    }

    func testAnUnknownIconOrColorIsDropped() {
        let reply = IntentChat.parse(#"{"intent":{"prompt":"Open Maps","steps":[],"icon":"not.a.symbol","color":"mauve"}}"#)
        XCTAssertNil(reply.intent?.icon)
        XCTAssertNil(reply.intent?.color)
        XCTAssertEqual(reply.intent?.name, "Open Maps")  // no name: the prompt's first words
    }

    func testAnIntentWithoutAPromptIsNotOne() {
        XCTAssertNil(IntentChat.parse(#"{"say":"hm","intent":{"name":"x","prompt":" "}}"#).intent)
    }

    func testAPlanSkipsEmptySteps() {
        let draft = IntentDraft(name: "n", prompt: "p", steps: ["Open Notes", " ", "Write hello"])
        XCTAssertEqual(draft.plan, "1. Open Notes\n2. Write hello")
    }

    func testStartersShowTheLastUsedThenTheMostUsed() {
        func task(_ name: String, runs: [TimeInterval]) -> SavedTask {
            var t = SavedTask(name: name, prompt: name)
            t.history = runs.map { RunStat(run: "\(name)-\($0)", ok: true, seconds: 1, date: Date(timeIntervalSince1970: $0)) }
            return t
        }
        let often = task("often", runs: [1, 2, 3]), recent = task("recent", runs: [9]), never = task("never", runs: [])
        XCTAssertEqual(ChatStarters.quick([never, often, recent]).map(\.name), ["recent", "often"])
        XCTAssertEqual(ChatStarters.quick([never, often]).map(\.name), ["often", "never"])  // one used: the next in the list
        XCTAssertEqual(ChatStarters.quick([never]).map(\.name), ["never"])
        let template = SavedTask(name: "text", prompt: "Send a text message to [who]: [message]")
        XCTAssertEqual(ChatStarters.quick([template]).map(\.name), [])  // a template with blanks does not run as it is
    }

    func testThreadsFromBeforeTheChatStillLoad() throws {
        let old = #"{"id":"00000000-0000-4000-8000-000000000001","turns":[]}"#
        let thread = try JSONDecoder().decode(ChatThread.self, from: Data(old.utf8))
        XCTAssertNil(thread.notes)
        XCTAssertTrue(thread.entries.isEmpty)
    }

    func testEntriesAreInTimeOrder() {
        var thread = ChatThread()
        thread.notes = [ChatNote(date: Date(timeIntervalSince1970: 1), role: .user, text: "a"),
                        ChatNote(date: Date(timeIntervalSince1970: 3), role: .assistant, text: "c")]
        thread.turns = [ChatTurn(date: Date(timeIntervalSince1970: 2), ask: "b", run: "r", outcome: "done", answer: "")]
        XCTAssertEqual(thread.entries.map(\.date.timeIntervalSince1970), [1, 2, 3])
    }

    func testASavedIntentIsPickedByItsNumber() {
        let run = IntentChat.parse(#"{"say":"Running it.","use":2}"#)
        XCTAssertEqual(run.use, 2)
        XCTAssertNil(run.intent)
        let change = IntentChat.parse(#"{"use":1,"intent":{"name":"8 AM alarm","prompt":"Set an alarm for 8:00","steps":["Open Clock"]}}"#)
        XCTAssertEqual(change.use, 1)
        XCTAssertEqual(change.intent?.prompt, "Set an alarm for 8:00")
    }

    func testThePromptListsOnlyIntentsThatCanRun() {
        let alarm = SavedTask(name: "Morning alarm", prompt: "Set an alarm for 7:00")
        let template = SavedTask(name: "Message", prompt: "Message [who] that I'm late")
        let choices = IntentChat.choices([alarm, template])
        XCTAssertEqual(choices.map(\.name), ["Morning alarm"])
        let prompt = IntentChat.system(name: "Bo", saved: choices)
        XCTAssertTrue(prompt.contains("Saved intents:\n1. Morning alarm: Set an alarm for 7:00"))
        XCTAssertFalse(IntentChat.system(name: "Bo").contains("Saved intents:"))
    }

    /// An older intent keeps its brackets as text, but the chat never offers it as it is: the bracket text was
    /// typed into the app.
    func testTheChatSkipsIntentsWithBracketText() {
        let old = SavedTask(name: "备忘录", prompt: "打开备忘录记下：【日期】买【东西】")
        XCTAssertFalse(old.unfilled)  // runs from the list as before
        XCTAssertTrue(IntentChat.choices([old]).isEmpty)
        let english = SavedTask(name: "Plan", prompt: "Write [time] at [place] in Notes")
        XCTAssertTrue(IntentChat.choices([english]).isEmpty)
    }

    /// A saved intent shows its card and waits for Run; it never runs at once.
    func testAPickedIntentIsNotRunAtOnce() {
        let prompt = IntentChat.system(name: "Bo", saved: [SavedTask(name: "Alarm", prompt: "Set an alarm for 7:00")])
        XCTAssertFalse(prompt.contains("at once"))
        XCTAssertTrue(prompt.contains("the user taps Run"))
        XCTAssertFalse(IntentChat.Answer().saved)
    }

    /// Words naming another app are not the saved intent: "打开设置，查一下存储空间" is not the Notes one.
    func testAnotherAppIsNotTheSavedIntent() {
        let notes = SavedTask(name: "备忘录", prompt: "打开备忘录写一条购物清单")
        XCTAssertTrue(IntentChat.differs("打开设置，查一下还剩多少存储空间。", from: notes))
        XCTAssertTrue(IntentChat.differs("open Settings and check the iOS version", from: notes))
        XCTAssertFalse(IntentChat.differs("在备忘录里写购物清单", from: notes))
        XCTAssertFalse(IntentChat.differs("open Notes and write the shopping list", from: notes))  // the same app, in English
        XCTAssertFalse(IntentChat.differs("写一条购物清单", from: notes))  // no app named: the model decides
        XCTAssertTrue(AppNames.same("备忘录", "Notes"))
        XCTAssertFalse(AppNames.same("设置", "备忘录"))
        XCTAssertEqual(AppNames.only(in: "打开设置，查一下存储空间", opened: true), "设置")  // opened: Settings
        XCTAssertNotEqual(AppNames.only(in: "设置一个明早7点的闹钟", opened: true), "设置")  // "set up", not the app
        XCTAssertNil(AppNames.only(in: "打开设置，查一下存储空间"))  // the run's opener is as before
    }

    @MainActor func testChatsAreKeptAndReopened() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = ThreadStore(folder: folder)
        let none = store.history()
        XCTAssertTrue(none.isEmpty)
        store.note(ChatNote(role: .user, text: "Order a coffee"))
        let first = store.current.id
        store.newChat()
        let one = store.history().map(\.title)
        XCTAssertEqual(one, ["Order a coffee"], "an empty new chat is not history")
        store.note(ChatNote(role: .user, text: "Set an alarm"))
        let two = store.history().map(\.title)
        XCTAssertEqual(two, ["Set an alarm", "Order a coffee"])
        let opened = store.open(first)
        XCTAssertTrue(opened)
        let reopened = store.current.notes?.first?.text
        XCTAssertEqual(reopened, "Order a coffee")
        store.delete(first)
        let after = store.history().map(\.title)
        XCTAssertEqual(after, ["Set an alarm"])
        let left = store.current.entries.count
        XCTAssertEqual(left, 0)
    }
}
