import XCTest
@testable import IPhoneAgent

@MainActor final class RunVoiceTests: XCTestCase {
    func testMarksAndLinksAreNotReadOut() {
        XCTAssertEqual(RunVoice.spoken("**Done**: 3 orders, see https://example.com/a?b=1 `notes.md`"), "Done : 3 orders, see notes.md")
    }

    func testALongAnswerEndsAtASentence() {
        let long = String(repeating: "The order arrived on Monday. ", count: 40)
        let said = RunVoice.spoken(long, limit: 100)
        XCTAssertLessThanOrEqual(said.count, 100)
        XCTAssertTrue(said.hasSuffix("Monday"), said)
        XCTAssertEqual(RunVoice.spoken("Short."), "Short.")
    }

    func testTheVoiceFollowsTheTextsLanguage() {
        XCTAssertEqual(RunVoice.language(of: "需要你帮忙：请在手机上输入验证码，然后点继续。"), "zh-CN")
        XCTAssertTrue(RunVoice.language(of: "Done: the alarm is set for seven every morning.").hasPrefix("en"))
    }
}
