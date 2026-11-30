import XCTest
import UIKit
@testable import IPhoneAgent

/// A phone whose keyboards ctrl+space steps through, each doing its own thing with the board's keys (Chinese typing
/// failed on a keyboard that is not system Pinyin).
@MainActor private final class FakeKeyboards {
    /// `nineKey`: system Pinyin's 9-key layout. iOS composes the board's (hardware) letters as full pinyin there too,
    /// not as key digits (a user's iOS 27 phone, "beiwang lu" in Spotlight); its on-screen keys may still be read.
    enum Method { case pinyin, nineKey, letters, zhuyin, digits, wubi }
    var cycle: [Method]
    var at = 0
    var field = "", composing = ""
    var sent: [String] = []
    var looks = 0
    /// The pinyin keyboard's first candidate for each pinyin.
    var words: [String: String] = [:]
    /// Pinyin shows the association bar after a commit (several new Han words low on the screen).
    var association = false
    var fieldHidden = false
    var method: Method { cycle[at] }

    static let zhuyin: [Character: Character] = ["n": "ㄙ", "i": "ㄛ", "h": "ㄘ", "a": "ㄇ", "o": "ㄟ", "m": "ㄩ",
                                                  "g": "ㄕ", "t": "ㄔ", "j": "ㄨ", "e": "ㄍ", "s": "ㄋ", "d": "ㄎ"]
    static let pad: [Character: Character] = ["a": "2", "d": "3", "e": "3", "g": "4", "h": "4", "i": "4", "j": "5",
                                              "m": "6", "n": "6", "o": "6", "s": "7", "t": "8"]
    static let shapes = Array("工了以在有地一上不")

    init(_ cycle: [Method], knowing text: String) {
        self.cycle = cycle
        let chars = Array(text)
        for i in chars.indices {
            for n in 1...8 where i + n <= chars.count { words[Pointer.typeable(String(chars[i..<i + n]))] = String(chars[i..<i + n]) }
        }
    }

    func send(_ s: String) {
        sent.append("type \(s)")
        for ch in s {
            switch method {
            case .pinyin, .nineKey: if ch.isLetter || ch == "'" { composing.append(ch) } else { field.append(ch) }
            case .letters: field.append(ch)
            case .zhuyin: field.append(Self.zhuyin[ch] ?? ch)
            case .digits: field.append(Self.pad[ch] ?? ch)
            case .wubi:  // four keys make a character
                composing.append(ch)
                if composing.count == 4 { field.append(Self.shapes[composing.count % 9]); composing = "" }
            }
        }
    }

    func key(_ k: String) {
        sent.append("key \(k)")
        switch (k, method) {
        case ("space", .pinyin), ("space", .nineKey): field += composing.isEmpty ? " " : words[composing] ?? "阿"; composing = ""
        case ("space", .wubi): if !composing.isEmpty { field.append("了"); composing = "" }
        case ("space", .letters), ("space", .digits): field += " "
        case ("backspace", _): if composing.isEmpty { _ = field.popLast() } else { _ = composing.popLast() }
        default: break
        }
    }

    var seen: HanTyper.Seen {
        var words: [(text: String, box: [Int])] = [("聊天", [300, 60, 420, 100])]
        if !fieldHidden { words.append((field + composing, [20, 1300, 700, 1340])) }
        if method == .nineKey {  // its on-screen keys, when iOS shows them
            for (i, k) in ["123", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ"].enumerated() {
                words.append((k, [20 + 160 * (i % 3), 1380 + 50 * (i / 3), 120 + 160 * (i % 3), 1420 + 50 * (i / 3)]))
            }
        }
        if association, method == .pinyin, HanTyper.isHan(field) {
            for (i, w) in ["的", "了", "是", "吗"].enumerated() { words.append((w, [20 + 80 * i, 1420, 80 + 80 * i, 1460])) }
        }
        return HanTyper.Seen(words: words, height: 1554)
    }

    func typer(_ source: InputSource) -> HanTyper {
        var typer = HanTyper(send: { self.send($0) }, key: { self.key($0) },
                             toggle: { self.sent.append("toggle"); self.at = (self.at + 1) % self.cycle.count },
                             look: { self.looks += 1; return self.seen })
        typer.source = source
        return typer
    }
}

@MainActor final class InputSourceTests: XCTestCase {
    /// System Pinyin: the 1.0.10.1 fast way as it was, no extra keys and no extra reads; Pinyin kept for the run.
    func testSystemPinyinTypesInOneGoWithNothingExtra() async throws {
        let ime = FakeKeyboards([.pinyin, .letters], knowing: "好的明天见")
        let source = InputSource()
        let stop = try await ime.typer(source).attempt("好的，明天见")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "好的,明天见")
        XCTAssertEqual(ime.sent, ["type haode", "key space", "type ,", "type mingtianjian", "key space"])
        XCTAssertEqual(ime.looks, 2)
        XCTAssertEqual(source.state, .pinyin)
    }

    /// Pinyin whose field OCR missed while the association bar came up: not taken for a shape method.
    func testTheAssociationBarIsNotAnotherInputMethod() async throws {
        let ime = FakeKeyboards([.pinyin, .letters], knowing: "你好")
        (ime.association, ime.fieldHidden) = (true, true)
        let stop = try await ime.typer(InputSource()).attempt("你好")
        XCTAssertEqual(stop?.noPinyin ?? false, false)
        XCTAssertFalse(ime.sent.contains("toggle"), "\(ime.sent)")
        XCTAssertEqual(ime.field, "你好")
    }

    func testZhuyinIsSwitchedAndTheTextTypedAgain() async throws {
        let ime = FakeKeyboards([.zhuyin, .pinyin], knowing: "你好")
        let source = InputSource()
        let stop = try await ime.typer(source).attempt("你好")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "你好", "\(ime.sent)")
        XCTAssertEqual(ime.sent.filter { $0 == "toggle" }.count, 1)
        XCTAssertEqual(source.state, .pinyin)
    }

    /// A third-party keyboard (iOS gives it no hardware keys): the letters stay letters.
    func testLettersLeftUncomposedAreSwitched() async throws {
        let ime = FakeKeyboards([.letters, .pinyin], knowing: "明天见")
        let stop = try await ime.typer(InputSource()).attempt("明天见")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "明天见")
    }

    /// The 9-key Pinyin layout is system Pinyin for the board's keys: typed in one go, no ctrl+space, Pinyin kept.
    func testNineKeyPinyinTakesTheBoardsLettersAsPinyin() async throws {
        let ime = FakeKeyboards([.nineKey, .letters], knowing: "备忘录")
        let source = InputSource()
        let stop = try await ime.typer(source).attempt("备忘录")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "备忘录", "\(ime.sent)")
        XCTAssertFalse(ime.sent.contains("toggle"), "\(ime.sent)")
        XCTAssertEqual(source.state, .pinyin)
    }

    /// A layout that turns the keys into digits (not 9-key Pinyin: see FakeKeyboards.Method) and Wubi.
    func testDigitsAndWubiCharactersAreSwitched() async throws {
        for method in [FakeKeyboards.Method.digits, .wubi] {
            let ime = FakeKeyboards([method, .pinyin], knowing: "你好明天")
            let stop = try await ime.typer(InputSource()).attempt("你好明天")
            XCTAssertNil(stop, "\(method)")
            XCTAssertEqual(ime.field, "你好明天", "\(method): \(ime.sent)")
            XCTAssertEqual(ime.sent.filter { $0 == "toggle" }.count, 1, "\(method)")
        }
    }

    /// Wubi and Zhuyin make fewer characters than keys: clearing them leaves the field's own text as it was.
    func testClearingAnotherMethodKeepsWhatTheFieldHeldBefore() async throws {
        for method in [FakeKeyboards.Method.wubi, .zhuyin, .digits] {
            let ime = FakeKeyboards([method, .pinyin], knowing: "你好明天")
            ime.field = "早上好"
            let stop = try await ime.typer(InputSource()).attempt("你好明天")
            XCTAssertNil(stop, "\(method)")
            XCTAssertEqual(ime.field, "早上好你好明天", "\(method): \(ime.sent)")
        }
    }

    /// Two keyboards and neither is Pinyin: ctrl+space goes round once, everything typed is cleared, the stop says
    /// so, the send guard holds Enter, and the next Chinese type tries again (2026-11-25: one misread used to block
    /// Chinese for the whole run).
    func testNoPinyinReachedClearsStopsAndTheNextTypeTriesAgain() async throws {
        let ime = FakeKeyboards([.zhuyin, .letters], knowing: "你好")
        let source = InputSource()
        let first = try await ime.typer(source).attempt("你好")
        let stop = try XCTUnwrap(first)
        XCTAssertTrue(stop.noPinyin)
        XCTAssertNil(stop.rest, "nothing to paste")
        XCTAssertEqual(ime.field, "", "\(ime.sent)")
        XCTAssertEqual(ime.sent.filter { $0 == "toggle" }.count, 2)
        XCTAssertEqual(source.state, .unreachable(.zhuyin))
        var guardian = SendGuard()
        guardian.typed("你好", missing: SendGuard.missing(stop.note), at: 1)
        XCTAssertEqual(SendGuard.missing(stop.note), "你好")
        XCTAssertNotNil(guardian.enter(step: 2), "Enter held")
        XCTAssertNotEqual(guardian.send(step: 3, lines: [], again: "tap it again"), .go, "a send held or asked, never sent")

        ime.sent = []
        let second = try await ime.typer(source).attempt("明天")
        let again = try XCTUnwrap(second)
        XCTAssertTrue(again.noPinyin)
        XCTAssertFalse(ime.sent.isEmpty, "typed again, not refused for the rest of the run")
        XCTAssertEqual(ime.sent.filter { $0 == "toggle" }.count, 2, "one round of ctrl+space, no loop")
        XCTAssertEqual(ime.field, "")
    }

    /// 2026-11-30, 13 Pro: Chinese with Latin in it typed on the English keyboard. The pinyin glued to the Latin next
    /// to it still shows; a field holding the Chinese, or one scrolled to the Latin end, does not.
    func testPinyinGluedToLatinShows() {
        let text = "iOS 版本号 27.0.1；世界时钟城市：New York、Shanghai"
        XCTAssertTrue(HanTyper.pinyinVisible(text, in: "iOSbanbenhao27.0.1;shijieshizhongchengshi:NewYork\\Shanghai"))
        XCTAssertFalse(HanTyper.pinyinVisible(text, in: "iOS版本号27.0.1;世界时钟城市:NewYork、Shanghai"))
        XCTAssertFalse(HanTyper.pinyinVisible(text, in: "NewYork、Shanghai"))
        XCTAssertFalse(HanTyper.pinyinVisible(text, in: "shijieshizhong", was: "shijieshizhong"), "there before")
    }

    /// 2026-11-30, 13 Pro on English (US): the changed area's reads of a date typed as pinyin letters. Digits split the
    /// pinyin and OCR misread it (q→a, 0→o), so its start never showed; a new run holding a piece of it does. The key
    /// rows there before do not count, nor does a field that holds the Chinese.
    func testAPieceOfThePinyinInNewLettersIsThePinyin() {
        let rows = "wetuipasdgnkzxcvnmx123"
        XCTAssertTrue(HanTyper.pinyinRun("11月30日 星期一", in: "yue3orixingaiyiaa9wetuipasdgnkzxcvnmx123", was: rows))
        XCTAssertTrue(HanTyper.pinyinRun("今天是11月30日 星期一", in: "lue30rixingaiyiaa9wetyuipasdgnzxcvbnm123", was: rows))
        XCTAssertFalse(HanTyper.pinyinRun("11月30日 星期一", in: "11月30日星期一" + rows, was: rows))
        XCTAssertFalse(HanTyper.pinyinRun("今天是11月30日 星期一", in: "今天是11月30日星期一wetyuipasdgnzxcvbnm123", was: rows),
                       "the key rows read a little otherwise")
        XCTAssertFalse(HanTyper.pinyinRun("11月30日 星期一", in: rows, was: rows))
        // a stray 一 in the key rows is not the Pinyin keyboard; 星 or 期 is
        XCTAssertFalse(HanTyper.hanCame("11月30日 星期一", in: "yue3orixingaiyiaa9wetyu一pasdgnkzxcvnm123", was: rows))
        XCTAssertTrue(HanTyper.hanCame("11月30日 星期一", in: "11月30日星期yi" + rows, was: rows))
        XCTAssertFalse(HanTyper.showsPinyin("11月30日 星期一", was: rows, now: "11月30日星期一" + rows))
        XCTAssertTrue(HanTyper.showsPinyin("11月30日 星期一", was: rows, now: "yue3orixingaiyiaa9wetuipasdgnkzxcvnmx123"))
        XCTAssertTrue(HanTyper.showsPlainPinyin("11月30日 星期一", in: "yue3orixingaiyiaa9wetuipasdgnkzxcvnmx123", was: rows))
        XCTAssertFalse(HanTyper.showsPlainPinyin("11月30日 星期一", in: "yue3orixingaiyiaa9wetuipasdgnkzxcvnmx123"),
                       "no screen before: the whole run only")
        XCTAssertFalse(HanTyper.showsPlainPinyin("11月30日 星期一", in: "11月30日xingqiyi", was: rows),
                       "the text's characters came up: Pinyin left a run, not English")
    }

    /// The software keyboard's key rows read with the field (2026-11-25 Spotlight: "wtyup", "aszdfg", "123",
    /// "xcvhbjnkm" low on the screen) are not letters that came out of the typing.
    func testKeyboardKeysAreNotTypedLetters() {
        let before = HanTyper.Seen(words: [("汽水音乐", [40, 120, 300, 160])], height: 1554)
        let after = HanTyper.Seen(words: [("汽水音乐", [40, 120, 300, 160]), ("maps", [40, 300, 140, 330]),
                                          ("q", [20, 1000, 50, 1040]), ("wtyup", [80, 1000, 500, 1040]),
                                          ("aszdfg", [40, 1100, 480, 1140]), ("个", [500, 1100, 540, 1140]),
                                          ("123", [20, 1300, 90, 1340]), ("xcvhbjnkm", [100, 1200, 700, 1240])],
                                  height: 1554)
        XCTAssertNil(HanTyper.foreign("汽水音乐", before: before, after: after, pinyinKnown: false))
        let letters = HanTyper.Seen(words: before.words + [("qishuiyinyue", [40, 180, 400, 220])], height: 1554)
        XCTAssertEqual(HanTyper.foreign("汽水音乐", before: before, after: letters, pinyinKnown: false), .letters,
                       "letters in the field still count")
    }

    /// Pinyin by word: 音乐 is yinyue (乐 alone reads le), so Spotlight finds 汽水音乐.
    func testPolyphonesAreReadByWord() {
        XCTAssertEqual(Pointer.typeable("汽水音乐"), "qishuiyinyue")
        XCTAssertEqual(Pointer.typeable("网易云音乐"), "wangyiyunyinyue")
        XCTAssertEqual(Pointer.typeable("QQ音乐"), "QQyinyue")
        XCTAssertEqual(Pointer.typeable("银行"), "yinhang")
        XCTAssertEqual(Pointer.typeable("重新"), "chongxin")
        XCTAssertEqual(Pointer.typeable("快乐"), "kuaile")
        XCTAssertEqual(Pointer.typeable("西安"), "xi'an")
    }

    /// ctrl+space that does nothing: the same result after it, so one retype and the stop.
    func testASwitchThatDoesNothingStopsAfterOneRetype() async throws {
        let ime = FakeKeyboards([.wubi], knowing: "你好")
        let stop = try await ime.typer(InputSource()).attempt("你好")
        XCTAssertEqual(stop?.noPinyin, true)
        // iPad presses ctrl+space once more (its first press after Spotlight did nothing): one more retype there
        XCTAssertEqual(ime.sent.filter { $0 == "type nihao" }.count, DeviceKind.isPad ? 3 : 2)
        XCTAssertEqual(ime.field, "")
    }

    /// Zhuyin symbols rendered and read with the typer's OCR: Vision has no Zhuyin and reads them as look-alike
    /// radicals (ㄋㄧˇㄏㄠˇ as 了一厂幺, ㄅ as 勹, ㄕ as 尸; simulator, 2026-11-24) or drops them.
    func testZhuyinSymbolsReadAsLookAlikesAreAnotherInputMethod() async {
        func seen(_ rows: [[String]]) async -> HanTyper.Seen {
            let image = ChineseOCRTests.screen(rows, points: 28)
            return HanTyper.Seen(words: await UITreeOCR.lines(image, cells: true), height: image.height)
        }
        let before = await seen([["聊天"]]), zhuyin = await seen([["聊天"], ["ㄋㄧˇㄏㄠˇ"]]), typed = await seen([["聊天"], ["你好"]])
        XCTAssertEqual(HanTyper.foreign("你好", before: before, after: zhuyin, pinyinKnown: false), .zhuyin,
                       "read \(zhuyin.words.map(\.text))")
        XCTAssertNil(HanTyper.foreign("你好", before: before, after: typed, pinyinKnown: false), "read \(typed.words.map(\.text))")
    }

    func testWordsTheCandidateAddedAreFound() {
        // 2026-11-26: nihaomingtian + space put 你好明天早上 in a new note
        XCTAssertEqual(HanTyper.addedAfter("你好明天", in: ["November 26, 2026 at 00:50", "你好明天早上", "我去给就要来你"]), "早上")
        XCTAssertNil(HanTyper.addedAfter("你好明天", in: ["你好明天", "我去给就要来你"]))
        XCTAssertNil(HanTyper.addedAfter("你好", in: ["你好, Henry"]))
    }

    func testPinyinLeftAsLettersIsNotReadAsRight() {
        // 2026-11-27, iPhone 13 Pro: 外套 came out as "waitao" and the read-back took it for right
        let text = "明天最高 48 度，记得带外套"
        XCTAssertTrue(HanTyper.lettersLeft(text, in: HanTyper.core("明天最高 48 度,记得带 waitao")))
        XCTAssertFalse(HanTyper.lettersLeft(text, in: HanTyper.core("明天最高 48 度，记得带外套")))
        XCTAssertFalse(HanTyper.lettersLeft(text, in: HanTyper.core("明天最高 48 度，记得带外套 Done")), "a button's English")
        // 2026-11-27, case 56: the caret read as "l" and the next line's search glyph "Q" glued onto the letters left
        let wechat = "文件传输助手"
        XCTAssertTrue(HanTyper.lettersLeft(wechat, in: HanTyper.core("文件传输zhushoul 大搜索网络结果")))
        XCTAssertTrue(HanTyper.lettersLeft(wechat, in: HanTyper.core("文件传输zhushouQ 文件传输助手")))
        XCTAssertFalse(HanTyper.lettersLeft(wechat, in: HanTyper.core("文件传输助手 Search")))
        XCTAssertFalse(HanTyper.lettersLeft("harness 测试 1", in: HanTyper.core("harness 测试 1")), "letters the text has")
        XCTAssertFalse(HanTyper.lettersLeft("hello", in: "hello wai"), "no Han: not checked")
    }

    func testPlainPinyinInTheChangedAreaIsTheEnglishKeyboard() {
        // 2026-11-25, iPhone 13 Pro: Spotlight's changed area after typing 汽水音乐 on the English keyboard
        XCTAssertTrue(HanTyper.showsPlainPinyin("汽水音乐", in: HanTyper.core("search app store search maps q qishuiyinyue")))
        XCTAssertFalse(HanTyper.showsPlainPinyin("汽水音乐", in: HanTyper.core("汽水音乐 qishuiyinyue")))
        XCTAssertFalse(HanTyper.showsPlainPinyin("汽水音乐", in: HanTyper.core("search maps")))
    }
}
