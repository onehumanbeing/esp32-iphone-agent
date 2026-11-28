import XCTest
@testable import IPhoneAgent

@MainActor final class ShortcutRunTests: XCTestCase {
    func testInputIsAddedAsALineWhenThePromptHasNoBlanks() {
        XCTAssertEqual(ShortcutRun.fill("Find the cheapest coffee in Meituan", input: nil), "Find the cheapest coffee in Meituan")
        XCTAssertEqual(ShortcutRun.fill("Search Xiaohongshu", input: "  Kyoto cafés \n"), "Search Xiaohongshu\nKyoto cafés")
    }

    func testBlanksTakeOneLineEachAndTheLastTakesTheRest() {
        XCTAssertEqual(ShortcutRun.fill("Text [who] in WeChat: [message]", input: "Mom\nOn my way\nSee you at 7"),
                       "Text Mom in WeChat: On my way\nSee you at 7")
        XCTAssertEqual(ShortcutRun.fill("给[联系人]发微信：[内容]", input: "妈妈\n到了"), "给妈妈发微信：到了")
    }

    func testBlanksLeftWithoutInputAreRefused() {
        XCTAssertNil(ShortcutRun.fill("Text [who] in WeChat: [message]", input: "Mom"))
        XCTAssertNil(ShortcutRun.fill("Call [who]", input: "  "))
    }

    func testBlankWordsInsideTheInputDoNotLoop() {
        XCTAssertNil(ShortcutRun.fill("Text [who]: [message]", input: "[who]"))
    }

    private func run(_ steps: [JObject]) -> Run {
        Run(id: "20261128-120000", folder: URL(fileURLWithPath: NSTemporaryDirectory()), task: "t", date: Date(),
            steps: steps.enumerated().map { Run.Step(id: $0.offset, action: $0.element, frame: nil, t: nil) })
    }

    func testOutcomeCarriesTheAnswerOrTheReason() {
        let done = ShortcutRun.outcome(of: run([["action": .str("tap")], ["action": .str("done"), "answer": .str("¥18")]]),
                                       running: false, help: nil)
        XCTAssertEqual(done.status, .done)
        XCTAssertEqual(done.answer, "¥18")
        XCTAssertEqual(done.steps, 1)
        let failed = ShortcutRun.outcome(of: run([["action": .str("fail"), "reason": .str("Not logged in")]]), running: false, help: nil)
        XCTAssertEqual(failed.status, .failed)
        XCTAssertEqual(failed.answer, "Not logged in")
        XCTAssertEqual(ShortcutRun.outcome(of: run([["action": .str("stopped")]]), running: false, help: nil).status, .stopped)
    }

    func testARunningRunIsRunningOrNeedsYou() {
        let r = run([["action": .str("tap")]])
        XCTAssertEqual(ShortcutRun.outcome(of: r, running: true, help: nil).status, .running)
        let asks = ShortcutRun.outcome(of: r, running: true, help: "OK to agree to the terms?")
        XCTAssertEqual(asks.status, .needsYou)
        XCTAssertEqual(asks.answer, "OK to agree to the terms?")
    }
}
