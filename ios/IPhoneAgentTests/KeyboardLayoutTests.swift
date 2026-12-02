import XCTest
@testable import IPhoneAgent

/// The pinyin keyboard's space bar marks it with a small light-grey 拼 that a read of the whole bottom rows missed
/// (2026-12-02: English typed into pinyin, 40 steps of clear and retype in Notes).
final class KeyboardLayoutTests: XCTestCase {
    private func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("Fixtures/\(name)"))
    }

    func testAFaintSpaceBarMarkReadsAsPinyin() async throws {
        let layout = await KeyboardLayout.read(try fixture("keyboard-pinyin-faint-space.jpg"))
        XCTAssertEqual(layout, .pinyin)
    }

    func testASecondFaintSpaceBarMarkReadsAsPinyin() async throws {
        let layout = await KeyboardLayout.read(try fixture("keyboard-pinyin-faint-space-2.jpg"))
        XCTAssertEqual(layout, .pinyin)
    }

    func testTheSameKeyboardWithoutTheMarkIsEnglish() async throws {
        let layout = await KeyboardLayout.read(try fixture("keyboard-no-pinyin-mark.jpg"))
        XCTAssertEqual(layout, .english)
    }
}
