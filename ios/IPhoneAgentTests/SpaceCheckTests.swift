import UIKit
import XCTest
@testable import IPhoneAgent

/// Full Keyboard Access on: the board's letters land and every space is eaten (reproduced on our test iPhone X).
/// A Latin `type` is read back and typed once more; still eaten, the run asks the user to turn the setting off.
@MainActor final class SpaceCheckTests: XCTestCase {
    func testJoinedWordsWithoutTheirSpacesAreEaten() {
        let text = "i love you Michael Jackson"
        XCTAssertTrue(SpaceCheck.eaten(text, after: ["Notes", "iloveyouMichaelJackson"], before: ["Notes"]))
        XCTAssertFalse(SpaceCheck.eaten(text, after: ["i love you Michael Jackson"], before: []))
        XCTAssertFalse(SpaceCheck.eaten(text, after: ["iloveyouMichaelJackson"], before: ["iloveyouMichaelJackson"]),
                       "on screen before the type: not this type's doing")
        XCTAssertFalse(SpaceCheck.eaten(text, after: ["i loveyou Michael Jackson"], before: []),
                       "one gap read joined and the others with their space: an OCR slip, not the space key")
        XCTAssertTrue(SpaceCheck.eaten("Hi, Bob!", after: ["hibob"], before: []), "punctuation is not checked")
        XCTAssertFalse(SpaceCheck.eaten("hello", after: ["hello"], before: []), "one word has no space")
    }

    func testOnlyLatinTextWithSeveralWordsIsChecked() {
        XCTAssertTrue(SpaceCheck.applies("see you soon"))
        XCTAssertFalse(SpaceCheck.applies("hello"))
        XCTAssertFalse(SpaceCheck.applies("明天 见"))
        XCTAssertFalse(SpaceCheck.applies("こんにちは 世界"))
    }

    private func shows(_ text: String) -> Data? {
        UIImage(cgImage: ChineseOCRTests.screen([[text]], points: 28)).jpegData(compressionQuality: 1)
    }

    private let text = "i love you Michael Jackson"

    private func agent(_ phone: FakeGestures, _ screen: FakeScreen) -> AgentLoop {
        let agent = AgentLoop(phone: phone, screen: screen, actor: nil, planner: nil, trace: nil)
        agent.openedAtStart = "Notes"
        return agent
    }

    /// Eaten after the retype: the field is cleared and the run waits for the user to turn the setting off; Resume
    /// types it again. Never a paste.
    func testSpacesEatenTwiceAskTheUserAndResumeTypesAgain() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = shows("New Note")
        var fixed = false
        phone.onType = { screen.frame = self.shows(fixed ? self.text : "iloveyouMichaelJackson") }
        let agent = agent(phone, screen)
        var asked: [String] = []
        agent.onHelp = { reason in asked.append(reason); fixed = true; return .resume }
        let result = try await agent.perform(["action": .str("type"), "text": .str(text)])
        XCTAssertNil(result)
        XCTAssertEqual(phone.calls.filter { $0 == "type" }.count, 3, "typed, once more, then after Resume: \(phone.calls)")
        XCTAssertEqual(phone.keys.filter { $0 == "cmd+down" }.count, 2, "cleared before each typing again, not before asking")
        XCTAssertFalse(phone.keys.contains("cmd+v"))
        XCTAssertEqual(asked.count, 1)
        XCTAssertTrue(asked[0].contains("Full Keyboard Access"))
        XCTAssertEqual(agent.typeStats.spacesEaten, 1)
        XCTAssertEqual(agent.steps.first { $0["action"]?.str == "help" }?["reason"]?.str, SpaceCheck.reasonNote)

        // a fail after it says why, and run_end gets it as error
        agent.record(nil, ["action": .str("fail"), "reason": .str("the message is wrong")])
        XCTAssertEqual(agent.steps.last?["cause"]?.str, SpaceCheck.cause)
        XCTAssertTrue(agent.steps.last?["message"]?.str?.contains("Full Keyboard Access") == true)
        XCTAssertEqual(RunEnd(steps: agent.steps, moves: 2, calls: 2, firmware: nil).error, SpaceCheck.cause)
    }

    /// Stop on the help card (or no one to ask): the run ends with the reason, nothing pasted.
    func testSpacesEatenAndStoppedEndTheRun() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = shows("New Note")
        phone.onType = { screen.frame = self.shows("iloveyouMichaelJackson") }
        let agent = agent(phone, screen)
        agent.onHelp = { _ in .stop }
        do {
            _ = try await agent.perform(["action": .str("type"), "text": .str(text)])
            XCTFail("the run ends")
        } catch let e as BlindError {
            XCTAssertTrue(e.reason.contains("Full Keyboard Access"), e.reason)
        }
        XCTAssertEqual(phone.calls.filter { $0 == "type" }.count, 2)
        XCTAssertFalse(phone.keys.contains("cmd+v"))
        XCTAssertEqual(phone.keys.filter { $0 == "cmd+down" }.count, 1, "cleared only to type once more: the field keeps that typing")
        XCTAssertEqual(agent.steps.last?["action"]?.str, "stopped")
    }

    /// The user put the spaces in while taking over: Continue goes on without clearing or typing it again.
    func testSpacesTheUserPutInAreKept() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = shows("New Note")
        phone.onType = { screen.frame = self.shows("iloveyouMichaelJackson") }
        let agent = agent(phone, screen)
        agent.onHelp = { _ in screen.frame = self.shows(self.text); return .resume }
        let result = try await agent.perform(["action": .str("type"), "text": .str(text)])
        XCTAssertNil(result)
        XCTAssertEqual(phone.calls.filter { $0 == "type" }.count, 2)
        XCTAssertEqual(phone.keys.filter { $0 == "cmd+down" }.count, 1)
    }

    func testTheTextShownWithItsSpaces() {
        XCTAssertTrue(SpaceCheck.shown(text, in: ["Notes", "I love you, Michael Jackson"]))
        XCTAssertFalse(SpaceCheck.shown(text, in: ["iloveyouMichaelJackson"]))
        XCTAssertFalse(SpaceCheck.shown(text, in: ["i love you"]))
        XCTAssertTrue(SpaceCheck.shown(text, in: ["ilove", "you", "Michael", "Jackson"]), "words read apart, one gap slipped")
        XCTAssertFalse(SpaceCheck.shown(text, in: []), "an empty field")
    }

    func testARetypeThatBringsTheSpacesGoesOn() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = shows("New Note")
        var types = 0
        phone.onType = {
            types += 1
            screen.frame = self.shows(types == 1 ? "iloveyouMichaelJackson" : self.text)
        }
        let agent = agent(phone, screen)
        let result = try await agent.perform(["action": .str("type"), "text": .str(text)])
        XCTAssertNil(result)
        XCTAssertEqual(types, 2)
        XCTAssertEqual(agent.typeStats.spacesRetyped, 1)
        XCTAssertEqual(agent.typeStats.spacesEaten, 0)
    }

    func testSpacesThatLandAreTypedOnce() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        screen.frame = shows("New Note")
        phone.onType = { screen.frame = self.shows(self.text) }
        let agent = agent(phone, screen)
        _ = try await agent.perform(["action": .str("type"), "text": .str(text)])
        XCTAssertEqual(phone.calls, ["type"])
    }
}
