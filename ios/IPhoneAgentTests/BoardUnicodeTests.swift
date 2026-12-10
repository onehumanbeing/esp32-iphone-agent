import XCTest
@testable import IPhoneAgent

/// `type` through the board's Unicode report (BoardUnicode, firmware `utype`, #279).
@MainActor final class BoardUnicodeTests: XCTestCase {
    override func setUp() {
        super.setUp()
        UserDefaults.standard.set(true, forKey: BoardUnicode.enabledKey)
    }

    override func tearDown() {
        UserDefaults.standard.removeObject(forKey: BoardUnicode.enabledKey)
        super.tearDown()
    }

    private func makeAgent(_ phone: FakeGestures, unicode: Bool = true) -> (AgentLoop, Box) {
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        agent.boardUnicode = { unicode }
        let written = Box()
        agent.onWrite = { written.items.append($0); return true }
        return (agent, written)
    }

    /// What went on the clipboard (the usual way for kana).
    private final class Box { var items: [String] = [] }

    func testCommandsSplitLongText() {
        XCTAssertEqual(BoardUnicode.commands("こんにちは"), ["utype こんにちは"])
        XCTAssertEqual(BoardUnicode.commands("東京 "), ["utype 東京 "], "a space at the end stays")
        XCTAssertEqual(BoardUnicode.commands("\u{7}x\u{85}"), ["utype x"], "control characters are dropped")
        let long = BoardUnicode.commands(String(repeating: "あ", count: 150) + "🐰")
        XCTAssertEqual(long.count, 2)
        XCTAssertEqual(long[0].dropFirst(6).utf16.count, BoardUnicode.chunk)
        XCTAssertTrue(long[1].hasSuffix("🐰"), "a surrogate pair is never split")
        XCTAssertLessThanOrEqual(long[1].dropFirst(6).utf16.count, BoardUnicode.chunk)
        let family = "👨‍👩‍👧"  // one grapheme, 8 UTF-16 units
        let joined = BoardUnicode.commands(String(repeating: "a", count: 95) + family)
        XCTAssertEqual(joined, ["utype " + String(repeating: "a", count: 95), "utype " + family], "nor a grapheme")
    }

    func testNonASCIIGoesThroughTheBoardWithoutTheClipboard() async throws {
        let phone = FakeGestures()
        let device = try XCTUnwrap(phone.device as? FakeDevice)
        let (agent, written) = makeAgent(phone)
        let note = try await agent.perform(["action": .str("type"), "text": .str("明日は東京で会議")])
        XCTAssertEqual(device.sent, ["utype 明日は東京で会議"])
        XCTAssertEqual(note?.value, AgentLoop.typedUnsure, "not read back: the model looks at the field")
        XCTAssertTrue(written.items.isEmpty, "no clipboard")
        _ = try await agent.perform(["action": .str("type"), "text": .str("hello")])
        XCTAssertEqual(phone.calls, ["type"], "ASCII is typed by the board's keys as before")
    }

    func testOnlyWithTheSwitchOnAndABoardThatHasIt() async throws {
        for (on, uni) in [(false, true), (true, false)] {
            UserDefaults.standard.set(on, forKey: BoardUnicode.enabledKey)
            let phone = FakeGestures()
            let device = try XCTUnwrap(phone.device as? FakeDevice)
            let (agent, written) = makeAgent(phone, unicode: uni)
            _ = try await agent.perform(["action": .str("type"), "text": .str("こんにちは")])
            XCTAssertFalse(device.sent.contains { $0.hasPrefix("utype") }, "switch \(on), uni \(uni)")
            XCTAssertEqual(written.items, ["こんにちは"], "the usual way: switch \(on), uni \(uni)")
        }
        UserDefaults.standard.removeObject(forKey: BoardUnicode.enabledKey)
        XCTAssertFalse(BoardUnicode.enabled, "off by default")
    }

    /// A line break or a tab would be a key (Enter may send): such a text keeps the usual way.
    func testMoreThanOneLineKeepsTheUsualWay() async throws {
        for text in ["こんにちは\nよろしく", "なまえ\tたなか"] {
            let phone = FakeGestures()
            let device = try XCTUnwrap(phone.device as? FakeDevice)
            let (agent, written) = makeAgent(phone)
            _ = try await agent.perform(["action": .str("type"), "text": .str(text)])
            XCTAssertFalse(device.sent.contains { $0.hasPrefix("utype") || $0.hasPrefix("key") }, "\(device.sent)")
            XCTAssertEqual(written.items, [text], "the usual way")
        }
    }

    func testAPartlyTypedTextIsNotTypedAgain() async throws {
        let phone = FakeGestures()
        let device = try XCTUnwrap(phone.device as? FakeDevice)
        var utypes = 0
        device.fail = { command in  // the first piece went in, the second failed
            guard command.hasPrefix("utype") else { return nil }
            utypes += 1
            return utypes == 2 ? DeviceError(message: "err typed 3 of 20: asleep") : nil
        }
        let (agent, written) = makeAgent(phone)
        let text = String(repeating: "あ", count: 120)
        let note = try await agent.perform(["action": .str("type"), "text": .str(text)])
        XCTAssertEqual(note?.value, BoardUnicode.stoppedNote("err typed 3 of 20: asleep"))
        XCTAssertTrue(written.items.isEmpty, "part of it is in: never typed again another way")
        XCTAssertEqual(agent.sendGuard.missing, text, "all of it unsure: the next Enter is held once")
    }

    /// A first `utype` that may have typed is not typed again another way (it would double); only one the board
    /// refused before sending a report (no Unicode report, a bad character, never written) falls to the usual way.
    func testAFirstUtypeThatMayHaveTypedIsNotTypedAgain() async throws {
        let cases: [(Error, Bool, String)] = [
            (DeviceError(message: "err typed 3 of 9: budget"), false, "stopped part way"),
            (BoardTimeout(command: "utype", seconds: 5), false, "no reply"),
            (DeviceError(message: "board link lost during 'utype': x"), false, "link lost"),
            (DeviceError(message: "err typed 0 of 9: asleep"), false, "stopped while sending"),
            (DeviceError(message: "err no unicode HID: USB input only"), true, "refused by the board"),
            (DeviceError(message: "err control character at byte 3"), true, "refused before typing"),
            (DeviceError(message: "board not connected"), true, "never written"),
        ]
        for (error, fallsBack, why) in cases {
            let phone = FakeGestures()
            let device = try XCTUnwrap(phone.device as? FakeDevice)
            device.fail = { $0.hasPrefix("utype") ? error : nil }
            let (agent, written) = makeAgent(phone)
            let note = try await agent.perform(["action": .str("type"), "text": .str("明日は東京で会議")])
            if fallsBack {
                XCTAssertEqual(written.items, ["明日は東京で会議"], "\(why): nothing typed, the usual way may type it")
            } else {
                XCTAssertEqual(note?.value, BoardUnicode.stoppedNote(error.localizedDescription), why)
                XCTAssertTrue(written.items.isEmpty, "\(why): not typed again")
            }
        }
    }
}
