import XCTest
@testable import IPhoneAgent

/// The iPhone's keyboards as the board drives them, the way our test iPhone X (iOS 16) does it: on Pinyin, letters
/// compose (shown in the field), space commits the highlighted candidate, a tap on a candidate commits it, right
/// moves the highlight only with the on-screen keyboard hidden (`labels` false), return commits
/// the letters as they are, and a digit or a comma typed while composing joins the composition; with nothing
/// composing, digits, punctuation and space go in as they are (a comma as ","). English types everything as it is,
/// return a new line. The screen is the field at the top, the candidate bar and the keyboard's labels below.
@MainActor private final class FakeIME {
    enum Layout { case pinyin, english, zhuyin, thirdParty }
    var layout = Layout.pinyin
    var toggles = true  // ctrl+space reaches Pinyin (else it goes round the other layouts)
    /// thirdParty (a voice keyboard): the board's letters land as letters, no labels; ctrl+space goes to the system
    /// keyboard used last (reproduced on our test iPhone X: English when English was used last).
    var lastSystem = Layout.english
    var field = "", composing = "", highlight = 0
    var focused = true  // false: the keys go nowhere
    var sent: [String] = []
    /// Every Chinese string the keyboard knows (its candidates for a pinyin: the known ones that spell it).
    var known: Set<String> = []
    /// Candidates put first, by pinyin; `only` replaces the known ones.
    var decoys: [String: [String]] = [:], only: [String: [String]] = [:]
    /// What the bar suggests after a commit, with nothing composing (Han words: never the field).
    var association = ["图书馆", "食堂", "公司"]
    var committed = false
    /// The keyboard's labels on screen (false: hidden, as with a hardware keyboard on some iPhones).
    var labels = true
    /// What OCR reads of the field.
    var fieldShown: (String) -> String = { $0 }
    /// What OCR reads of the bar, by place (a slip: another word than the one there).
    var barShown: ([String]) -> [String] = { $0 }
    /// The on-screen keyboard's 123 page is up (its keys at their place on the 720 x 1560 screen: HanTyper.marks).
    var page123 = false
    /// Taps on the 123 key that do nothing (a pointer that missed it), from the next one on.
    var missed123 = 0
    var looks = 0
    /// Looks right after keys that still show the screen from before them (the picture lags the keys).
    var lag = 0
    private var stale = 0, shownLast: HanTyper.Seen?

    init(knowing text: String) {
        let chars = Array(text.filter { HanTyper.isHan(String($0)) })
        for i in chars.indices { for n in 1...4 where i + n <= chars.count { known.insert(String(chars[i..<i + n])) } }
    }

    func candidates(_ p: String) -> [String] {
        if p.contains(where: { !$0.isLetter }) || p.contains(where: \.isUppercase) { return [p] }  // as typed
        if let only = only[p] { return only }
        let spelled = known.filter { HanTyper.pinyinKeys($0) == p }.sorted { $0.count > $1.count || ($0.count == $1.count && $0 < $1) }
        let found = (decoys[p] ?? []) + spelled
        return found.isEmpty ? ["阿", "啊"] : found  // a real keyboard always offers characters for pinyin
    }

    func send(_ s: String) {
        sent.append("type \(s)")
        stale = lag
        guard focused else { return }
        for ch in s {
            switch layout {
            case .english, .thirdParty: field.append(ch); committed = false
            case .zhuyin: field.append(ch.isLetter ? "ㄅ" : ch); committed = false
            case .pinyin:
                if composing.isEmpty && !(ch.isASCII && ch.isLetter) { field.append(ch); committed = false; continue }
                composing.append(ch)  // a digit or a comma joins it
                highlight = 0
                committed = false
            }
        }
    }

    func key(_ k: String) {
        sent.append("key \(k)")
        guard focused else { return }
        switch k {
        case "space":
            if layout == .pinyin, !composing.isEmpty {
                let c = candidates(composing)
                field += c[min(highlight, c.count - 1)]
                (composing, highlight, committed) = ("", 0, true)
            } else { field += " " }
        case "right": if !composing.isEmpty, !labels { highlight += 1 }
        case "enter":
            if layout == .pinyin, !composing.isEmpty { field += composing; (composing, committed) = ("", true) } else { field += "\n" }
        case "backspace": if composing.isEmpty { _ = field.popLast() } else { _ = composing.popLast() }
        default: break
        }
    }

    /// A tap at fractions of the 720 x 1560 screen: on a candidate's cell in the bar, that candidate.
    func tap(_ x: Double, _ y: Double) {
        let px = Int(x * 720), py = Int(y * 1560)
        if py > 1000 { return keyboardTap(px, py) }
        sent.append("tap \((px - 10) / 180)")
        guard focused, !composing.isEmpty, (935...995).contains(py) else { return }
        let c = barShown(candidates(composing)), i = (px - 10) / 180
        guard c.indices.contains(i), (px - 10) % 180 <= 160 else { return }
        field += candidates(composing)[i]
        (composing, highlight, committed) = ("", 0, true)
    }

    /// A tap on the on-screen keyboard: 123 or 拼音 (bottom left), a mark's key on the 123 page (the digit row at
    /// y 1060, the 拼音 key at 1370, as on the iPhone X).
    private func keyboardTap(_ px: Int, _ py: Int) {
        guard labels, focused else { return sent.append("tap keyboard") }
        if px < 90, (1340...1400).contains(py) {
            if !page123, missed123 > 0 { missed123 -= 1; return sent.append("tap 123 missed") }
            sent.append(page123 ? "tap 拼音" : "tap 123")
            page123.toggle()
            return
        }
        guard page123 else {
            // the letters page: its second row (a to l) where the 123 page's first mark row is, its third (z to m)
            // under it; a letter starts or joins the composition, as the board's keys do
            let row = py < 1210 ? Array("asdfghjkl") : Array("zxcvbnm")
            let i = row.count == 9 ? px * 9 / 720 : Int((Double(px) / 720 - 0.15) / 0.1)
            guard row.indices.contains(i) else { return sent.append("tap keyboard") }
            sent.append("tap \(row[i])")
            if layout == .pinyin { composing.append(row[i]); highlight = 0 } else { field.append(row[i]) }
            committed = false
            return
        }
        let row = (py - 1060 + 52) / 103, slot = (px * 10) / 720
        let hit = HanTyper.marks.first { mark in
            mark.value.row == row && (row == 1 ? mark.value.at == slot
                : abs(Double(px) / 720 - (0.5 + (Double(mark.value.at) - 2.5) * 0.12)) < 0.06)
        }
        guard let hit else { return sent.append("tap keyboard") }
        sent.append("tap \(hit.key)")
        field.append(hit.key)
        committed = false
        if hit.key != "：" { page123 = false }  // every mark but ： brings the letters back (our test iPhone X, iOS 16)
    }

    func toggle() {
        sent.append("toggle")
        committed = false
        if layout == .thirdParty { layout = lastSystem; return }
        guard toggles else { if layout == .zhuyin { layout = .english } else if layout == .english { layout = .zhuyin }; return }
        layout = layout == .pinyin ? .english : .pinyin
    }

    var seen: HanTyper.Seen {
        looks += 1
        if stale > 0, let shownLast { stale -= 1; return shownLast }
        let now = current
        shownLast = now
        return now
    }

    private var current: HanTyper.Seen {
        var words: [(text: String, box: [Int])] = []
        // the field shows the composing letters by syllables, as iOS does
        let shown = fieldShown(field) + (composing.isEmpty ? "" : " " + composing)
        if !shown.isEmpty { words.append((shown, [40, 240, 700, 280])) }
        let row = layout == .pinyin ? (!composing.isEmpty ? candidates(composing) : committed ? association : []) : []
        for (i, w) in barShown(row).enumerated() { words.append((w, [10 + 180 * i, 935, 170 + 180 * i, 995])) }
        if labels, layout != .thirdParty {
            let space: String, ret: String
            switch layout {
            case .pinyin: (space, ret) = composing.isEmpty ? ("空格", "换行") : ("选定", "确认")
            case .english, .zhuyin, .thirdParty: (space, ret) = ("space", "return")
            }
            words += [(space, [300, 1350, 420, 1390]), (ret, [560, 1350, 680, 1390])]
            if page123 {
                words += [("1234567890", [20, 1040, 700, 1080]), (layout == .pinyin ? "拼音" : "ABC", [10, 1350, 80, 1390])]
            } else {
                words.append(("123", [10, 1350, 80, 1390]))
            }
        }
        return HanTyper.Seen(words: words, height: 1560, width: 720)
    }

    func typer(screen: Bool = true, taps: Bool = true) -> HanTyper {
        var t = HanTyper(send: { self.send($0) }, key: { self.key($0) }, toggle: { self.toggle() },
                         look: { screen ? self.seen : nil }, paced: false)
        if taps { t.tap = { self.tap($0, $1) } }
        return t
    }
}

@MainActor final class HanTyperTests: XCTestCase {
    /// The test sentence: Chinese, Latin words and a comma land exactly, every piece read back (the comma full-width,
    /// tapped on the 123 page). A digit never picks a candidate; return commits SOHO and MacBook.
    func testAMixedSentenceLandsExactly() async throws {
        let text = "今天下午三点在望京SOHO开会，记得带MacBook充电器"
        let ime = FakeIME(knowing: text)
        ime.decoys["jintianxiawu"] = ["今天下午三点在"]  // a phrase the keyboard learned: longer than asked
        let stop = try await ime.typer().attempt(text)
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, text)
        XCTAssertEqual(ime.sent.filter { $0 == "key enter" }.count, 2, "\(ime.sent)")
        XCTAssertFalse(ime.sent.contains("key backspace"), "nothing deleted: \(ime.sent)")
        XCTAssertFalse(ime.sent.contains { $0.hasPrefix("type ") && $0.dropFirst(5).contains(where: \.isNumber) })
    }

    /// Chinese punctuation is tapped full-width on the on-screen keyboard's 123 page: the board's keys make ASCII
    /// marks there (our test iPhone X). Every mark but ： brings the letters back itself; after ： the 拼音 key does.
    func testChinesePunctuationIsTappedFullWidth() async throws {
        HanTyper.pages = [:]
        let text = "好的，明天见！地点：国贸。你来吗？"
        let ime = FakeIME(knowing: text)
        let stop = try await ime.typer().attempt(text)
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, text)
        XCTAssertFalse(ime.page123)
        XCTAssertEqual(ime.sent.filter { $0 == "tap 123" }.count, 5, "\(ime.sent)")
        XCTAssertEqual(ime.sent.filter { $0 == "tap 拼音" }, ["tap 拼音"], "only after ：")
        XCTAssertFalse(ime.sent.contains { $0.hasPrefix("type ") && $0.contains(where: { ",.!?:".contains($0) }) }, "\(ime.sent)")
    }

    /// Times bring clock emoji into the bar (liangdian: 两点 🕑 两点半 🕗 亮点 on our test iPhone X): they are no
    /// candidates, and the text ones around them are still picked.
    func testClockEmojiInTheBarAreSkipped() async throws {
        HanTyper.pages = [:]
        let text = "下午两点和三点半见"
        let ime = FakeIME(knowing: text)
        ime.only["liangdian"] = ["两点", "🕑", "两点半", "🕗", "亮点"]
        ime.only["sandianban"] = ["🕞", "三点半", "三点"]
        ime.only["liangdianhesandianban"] = ["两点和", "🕑"]
        let stop = try await ime.typer().attempt(text)
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, text)
        XCTAssertFalse(ime.sent.contains("key backspace"), "\(ime.sent)")
    }

    /// The 123 page is read once per screen size: later marks are tapped without reading the screen (on our test
    /// iPhone X three reads or more made a mark take 9 to 24 s).
    func testMarksAfterTheFirstAreTappedWithoutReadingTheScreen() async throws {
        HanTyper.pages = [:]
        let first = FakeIME(knowing: "好的")
        _ = try await first.typer().attempt("好的，")
        XCTAssertNotNil(HanTyper.pages["720x1560"])
        let text = "好的，，“，”：！"
        let ime = FakeIME(knowing: text)
        let stop = try await ime.typer().attempt(text)
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, text)
        XCTAssertFalse(ime.page123)
        XCTAssertLessThanOrEqual(ime.looks, first.looks, "six marks read no more of the screen than one did the first time")
    }

    /// A blind 123 tap that missed: the mark's key was a letter on the letters page, which then composed with the next
    /// word's pinyin (our test iPhone X, "别迟到！带" came out "别迟到n"). The next read-back sees the letter, deletes it
    /// and taps the mark on the page read off the screen; the text lands exactly. Of two marks in a row only the missed
    /// one comes out as a letter ("SOHO），": "SOHOg，"): the letter and the mark after it are deleted and tapped again.
    func testAMissed123TapIsCaughtAndTheMarkTappedAgain() async throws {
        HanTyper.pages = [:]
        _ = try await FakeIME(knowing: "好的").typer().attempt("好的，")
        for (text, letter) in [("别迟到！带电脑", "tap n"), ("提醒：明天开会", "tap d"), ("望京SOHO），别忘了", "tap g")] {
            let ime = FakeIME(knowing: text)
            ime.missed123 = 1
            let stop = try await ime.typer().attempt(text)
            XCTAssertNil(stop, stop?.note ?? "")
            XCTAssertEqual(ime.field, text, "\(ime.sent)")
            XCTAssertTrue(ime.sent.contains(letter), "\(ime.sent)")
            XCTAssertFalse(ime.page123)
        }
    }

    /// Quotes, brackets and ； bring the letters back by themselves, as 。 does: no 拼音 tap after them (it opened the
    /// 123 page again, and the next mark's 123 tap then brought the letters: "；别迟到！" came out "；别迟到n" on our test
    /// iPhone X).
    func testQuotesAndBracketsBringTheLettersBack() async throws {
        HanTyper.pages = [:]
        for text in ["他说“好的”（明天）", "开会；别迟到！带“电脑”了吗？"] {
            let ime = FakeIME(knowing: text)
            let stop = try await ime.typer().attempt(text)
            XCTAssertNil(stop, stop?.note ?? "")
            XCTAssertEqual(ime.field, text)
            XCTAssertFalse(ime.page123)
            XCTAssertFalse(ime.sent.contains("tap 拼音"), "\(ime.sent)")
        }
    }

    /// No on-screen keyboard to tap on: the mark goes in as the board types it, and the model is told.
    func testWithoutAnOnScreenKeyboardAMarkGoesInAsAsciiAndIsNoted() async throws {
        let text = "好的，明天见"
        let ime = FakeIME(knowing: text)
        ime.labels = false
        let stop = try await ime.typer().attempt(text)
        XCTAssertEqual(ime.field, "好的,明天见")
        XCTAssertTrue(stop?.note.contains("ASCII") == true, stop?.note ?? "nil")
        XCTAssertNil(stop?.rest)
        XCTAssertEqual(stop?.asciiMarks, true, "all of it went in: not a part-way type")
    }

    func testTheMarksKeysOnTheIPhoneX() throws {
        let page = HanTyper.Seen(words: [("1234567890", [28, 1040, 695, 1078]), ("拼音", [17, 1352, 70, 1386])],
                                 height: 1560, width: 720)
        let comma = try XCTUnwrap(HanTyper.markSpot(try XCTUnwrap(HanTyper.marks["，"]), page))
        XCTAssertEqual(comma.x * 720, 230, accuracy: 4)  // measured on our test iPhone X
        XCTAssertEqual(comma.y * 1560, 1265, accuracy: 8)
        let colon = try XCTUnwrap(HanTyper.markSpot(try XCTUnwrap(HanTyper.marks["："]), page))
        XCTAssertEqual(colon.x * 720, 180, accuracy: 4)
        XCTAssertEqual(colon.y * 1560, 1160, accuracy: 8)
        var digits: [(text: String, box: [Int])] = []
        for i in 0..<10 { digits.append((String((i + 1) % 10), [28 + 72 * i, 1040, 44 + 72 * i, 1078])) }
        let apart = HanTyper.Seen(words: digits + [("拼音", [17, 1352, 70, 1386])], height: 1560, width: 720)
        let read = try XCTUnwrap(HanTyper.markSpot(try XCTUnwrap(HanTyper.marks["，"]), apart), "the digits read one by one")
        XCTAssertEqual(read.y * 1560, 1265, accuracy: 8)
        XCTAssertNil(HanTyper.markSpot(try XCTUnwrap(HanTyper.marks["，"]),
                                       HanTyper.Seen(words: [("123", [17, 1352, 70, 1386])], height: 1560, width: 720)),
                     "the letters, not the 123 page")
    }

    /// The picture comes a look after the keys: the frame from before them is not taken for theirs (on our test
    /// iPhone X the typing stopped at kaihui after SOHO, its candidates read on the frame still composing SOHO).
    func testAPictureLaggingTheKeysIsWaitedFor() async throws {
        let text = "望京SOHO开会"
        let ime = FakeIME(knowing: text)
        ime.lag = 1
        let stop = try await ime.typer().attempt(text)
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, text)
        XCTAssertFalse(ime.sent.contains("key backspace"), "\(ime.sent)")
    }

    /// A candidate further on is tapped in the bar, never picked by a digit (it joins the composition on iOS 16) nor
    /// with the right arrow (it did not move the highlight with the on-screen keyboard up, our test iPhone X).
    func testACandidateFurtherOnIsTappedInTheBar() async throws {
        let ime = FakeIME(knowing: "今天")
        ime.decoys["jintian"] = ["金天", "近天"]
        let stop = try await ime.typer().attempt("今天")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "今天")
        XCTAssertEqual(ime.sent, ["type jintian", "tap 2"])
    }

    /// With no way to tap, the highlight is moved with the arrow (the bar alone, no on-screen keyboard).
    func testWithoutTapsTheArrowMovesTheHighlight() async throws {
        let ime = FakeIME(knowing: "今天")
        ime.decoys["jintian"] = ["金天", "近天"]
        ime.labels = false
        let stop = try await ime.typer(taps: false).attempt("今天")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "今天")
        XCTAssertEqual(ime.sent, ["type jintian", "key right", "key right", "key space"])
    }

    /// After 望 the bar suggests 京 and 经, the very candidates of jing: none of them is new, yet they are the
    /// candidates (the bar's place), not letters on an English keyboard (no ctrl+space). On our test iPhone X this
    /// switched the keyboard to English mid-sentence.
    func testCandidatesTheBarAlreadySuggestedAreStillCandidates() async throws {
        let ime = FakeIME(knowing: "望京")
        ime.only["wangjing"] = ["王晶"]
        ime.only["jing"] = ["京", "经"]
        ime.association = ["京", "经"]
        let stop = try await ime.typer().attempt("望京")
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, "望京")
        XCTAssertFalse(ime.sent.contains("toggle"), "\(ime.sent)")
    }

    /// A wrong commit (the bar read one place off) is found in the next read: only that piece and the pinyin after
    /// it are deleted, never what the field held before or the pieces already checked.
    func testAWrongCommitDeletesOnlyThatPiece() async throws {
        let ime = FakeIME(knowing: "会议记录开会")
        ime.field = "备忘："
        ime.decoys["kaihui"] = ["开回", "开会"]
        var slipped = false
        ime.barShown = { row in  // read once with the first two swapped: 开会 seen first, 开回 committed
            guard !slipped, row.first == "开回" else { return row }
            slipped = true
            return ["开会", "开回"] + row.dropFirst(2)
        }
        let stop = try await ime.typer().attempt("会议记录开会")
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, "备忘：会议记录开会")
        XCTAssertEqual(ime.sent.filter { $0 == "key backspace" }.count, 2, "开回 only: \(ime.sent)")
    }

    /// The same wrong commit found mid-text: the next piece's pinyin and the wrong piece go, nothing before them.
    func testAWrongPieceMidTextIsDeletedWithThePinyinAfterIt() async throws {
        let ime = FakeIME(knowing: "西岸美术馆开门")
        ime.decoys["xian"] = ["西安", "西岸"]
        var slipped = false
        ime.barShown = { row in
            guard !slipped, row.first == "西安" else { return row }
            slipped = true
            return ["西岸", "西安"]
        }
        let stop = try await ime.typer().attempt("西岸美术馆开门")
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, "西岸美术馆开门")
        let typedAfter = HanTyper.pinyinKeys(ime.sent.contains("type meishuguan") ? "美术馆" : "美术")
        XCTAssertEqual(ime.sent.filter { $0 == "key backspace" }.count, typedAfter.count + 2, "\(ime.sent)")
    }

    /// A group not offered goes in as its words, a word not offered by halves.
    func testAPieceNotOfferedGoesInSmaller() async throws {
        let ime = FakeIME(knowing: "天安门")
        ime.only["tiananmen"] = ["天安们"]
        let stop = try await ime.typer().attempt("天安门")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "天安门")
        XCTAssertTrue(ime.sent.contains("type tianan"), "\(ime.sent)")
        XCTAssertEqual(HanTyper.smaller(.han(["北方锅贴"])), [.han(["北方"]), .han(["锅贴"])])
        XCTAssertEqual(HanTyper.smaller(.han(["今天", "下午"])), [.han(["今天"]), .han(["下午"])])
        XCTAssertNil(HanTyper.smaller(.han(["北"])))
    }

    /// One character never offered: its letters go, the typing stops with what is in the field and what is not;
    /// what the field held before stays.
    func testACharacterNotOfferedStopsWithTheRest() async throws {
        let ime = FakeIME(knowing: "")
        ime.field = "备忘"
        ime.only["haoma"] = ["号码"]
        ime.only["hao"] = ["号", "毫"]
        let stop = try await ime.typer().attempt("好吗")
        XCTAssertEqual(ime.field, "备忘")
        XCTAssertEqual(stop?.rest, "好吗")
        XCTAssertTrue(stop?.note.contains("is not among the candidates") == true, stop?.note ?? "")
        XCTAssertEqual(ime.composing, "")
    }

    /// An OCR slip (索 read as 素, another pinyin) is not a wrong commit: nothing is deleted.
    func testAnOCRSlipIsNotAWrongCommit() async throws {
        let ime = FakeIME(knowing: "搜索")
        ime.decoys["sousuo"] = ["搜", "艘"]  // 搜索 (also a key's label) among other candidates
        ime.fieldShown = { $0.replacingOccurrences(of: "索", with: "素") }
        let stop = try await ime.typer().attempt("搜索")
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertFalse(ime.sent.contains("key backspace"))
        XCTAssertEqual(HanTyper.check("西岸", base: "", now: "西安"), .wrong("西安"), "a homophone is the other candidate")
        XCTAssertEqual(HanTyper.check("搜索", base: "", now: "搜素"), .seen)
    }

    /// The English keyboard: the pinyin went in as letters; they are deleted, ctrl+space, typed again.
    func testTheEnglishKeyboardIsSwitchedOnce() async throws {
        let ime = FakeIME(knowing: "你好")
        ime.layout = .english
        ime.labels = false
        let stop = try await ime.typer().attempt("你好")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "你好")
        XCTAssertEqual(ime.sent.filter { $0 == "toggle" }.count, 1)
    }

    /// Zhuyin: its symbols are deleted, ctrl+space reaches Pinyin, typed again.
    func testZhuyinIsSwitched() async throws {
        let ime = FakeIME(knowing: "你好")
        ime.layout = .zhuyin
        ime.labels = false
        let stop = try await ime.typer().attempt("你好")
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, "你好")
        XCTAssertEqual(ime.sent.filter { $0 == "toggle" }.count, 1)
    }

    /// A third-party keyboard with English used last: the first ctrl+space lands on English, the second on Pinyin.
    /// One press per typing said "no Pinyin" here before.
    func testAThirdPartyKeyboardIsLeftForPinyinPastEnglish() async throws {
        let ime = FakeIME(knowing: "你好")
        ime.layout = .thirdParty
        ime.labels = false
        let stop = try await ime.typer().attempt("你好")
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, "你好")
        XCTAssertEqual(ime.sent.filter { $0 == "toggle" }.count, 2)
    }

    /// ctrl+space never reaches Pinyin: what was typed is deleted, the typing stops after `switches` presses, never a loop.
    func testNoPinyinKeyboardStopsAfterItsSwitches() async throws {
        let ime = FakeIME(knowing: "你好")
        ime.layout = .english
        ime.labels = false
        ime.toggles = false
        ime.field = "备忘"
        let stop = try await ime.typer().attempt("你好")
        XCTAssertTrue(stop?.noPinyin == true, stop?.note ?? "")
        XCTAssertEqual(ime.field, "备忘", "only what it typed is deleted")
        XCTAssertEqual(ime.sent.filter { $0 == "toggle" }.count, HanTyper.switches)
    }

    /// Keys that go nowhere (no focus): the typing stops at once, nothing deleted.
    func testNothingAppearingStopsWithoutDeleting() async throws {
        let ime = FakeIME(knowing: "你好")
        ime.focused = false
        let stop = try await ime.typer().attempt("你好")
        XCTAssertTrue(stop?.note.contains("nothing appeared") == true, stop?.note ?? "")
        XCTAssertFalse(ime.sent.contains("key backspace"))
        XCTAssertFalse(ime.sent.contains("toggle"))
    }

    /// "我要3杯拿铁": the digit goes in after 我要 is committed, never while composing.
    func testADigitNeverPicksACandidate() async throws {
        let ime = FakeIME(knowing: "我要杯拿铁")
        let stop = try await ime.typer().attempt("我要3杯拿铁")
        XCTAssertNil(stop, stop?.note ?? "")
        XCTAssertEqual(ime.field, "我要3杯拿铁")
    }

    /// English on the English keyboard: return is never pressed (a new line, or Send).
    func testReturnIsNeverPressedOnTheEnglishKeyboard() async throws {
        let ime = FakeIME(knowing: "")
        ime.layout = .english
        let stop = try await ime.typer().attempt("MacBook Pro")
        XCTAssertNil(stop)
        XCTAssertEqual(ime.field, "MacBook Pro")
        XCTAssertFalse(ime.sent.contains("key enter"))
    }

    /// The bar after a commit suggests words: they are not the field.
    func testTheSuggestionsAfterACommitAreNotTheField() {
        let seen = HanTyper.Seen(words: [("公司开会", [40, 240, 700, 280]), ("公司", [10, 935, 170, 995]),
                                         ("空格", [300, 1350, 420, 1390])], height: 1560)
        XCTAssertEqual(HanTyper.field(seen, before: nil), "公司开会", "below the keyboard's top")
        XCTAssertEqual(HanTyper.field(seen, before: nil, bar: 930...1000), "公司开会")
        XCTAssertEqual(HanTyper.layout(seen), true)
        XCTAssertEqual(HanTyper.withoutComposing("开会jintian", keys: "jintian"), "开会")
        XCTAssertEqual(HanTyper.inserted(base: "备忘开会", now: "备忘开会今天"), "今天")
    }

    /// Without a screen each piece is committed blind and the model is told to look.
    func testWithoutAScreenEachPieceIsCommittedBlind() async throws {
        let ime = FakeIME(knowing: "你好")
        let stop = try await ime.typer(screen: false).attempt("你好")
        XCTAssertEqual(stop?.unsure, true)
        XCTAssertEqual(ime.field, "你好")
    }

    func testStepsGroupShortWordsAndSplitLatin() {
        XCTAssertEqual(HanTyper.steps("在望京SOHO开会，记得").map(\.text), ["在望京", "SOHO", "开会", "，", "记得"])
        XCTAssertEqual(HanTyper.steps("MacBook Pro"), [.latin("MacBook"), .other(" "), .latin("Pro")])
    }

    /// The ' between syllables is the full-width ‘ on the Pinyin keyboard: it is never typed (2026-12-04).
    func testPinyinIsTypedWithoutTheSyllableMark() {
        XCTAssertEqual(HanTyper.pinyinKeys("第二课堂"), "dierketang")
        XCTAssertEqual(HanTyper.pinyinKeys("西安"), "xian")
        XCTAssertFalse(HanTyper.pinyinKeys("天安门").contains("'"))
    }

    /// Pinyin by word: 音乐 is yinyue (乐 alone reads le).
    func testPolyphonesAreReadByWord() {
        XCTAssertEqual(Pointer.typeable("汽水音乐"), "qishuiyinyue")
        XCTAssertEqual(Pointer.typeable("银行"), "yinhang")
        XCTAssertEqual(Pointer.typeable("西安"), "xi'an")
    }

    /// 2026-11-23: the model typed the end of a long text again after it went in whole.
    func testPartOfATextJustTypedWholeIsNotTypedAgain() {
        let whole = "今天下午三点开会，餐厅我已经订好了，七点之前到就行。"
        let typed: JObject = ["action": .str("type"), "text": .str(whole), "result": .str(AgentLoop.typedWhole)]
        XCTAssertNotNil(AgentLoop.typedAlready("七点之前到就行。", after: [typed]))
        XCTAssertNil(AgentLoop.typedAlready("明天见", after: [typed]), "other text")
    }

    func testPiecesCutHanIntoShortWords() {
        let pieces = HanTyper.pieces("今天天气不错, ok")
        XCTAssertEqual(pieces.last, .plain(", ok"))
        let han = pieces.compactMap { if case .han(let w) = $0 { w } else { nil } }
        XCTAssertEqual(han.joined(), "今天天气不错")
        XCTAssertTrue(han.allSatisfy { $0.count <= HanTyper.segment })
        XCTAssertEqual(HanTyper.words("中华人民共和国万岁").joined(), "中华人民共和国万岁")
    }

    func testTheCandidateRowIsTheNewRowLowOnTheScreen() {
        let before = HanTyper.Seen(words: [("聊天", [20, 100, 120, 140])], height: 1554)
        let now = HanTyper.Seen(words: [("聊天", [20, 100, 120, 140]), ("金天", [100, 1400, 160, 1440]),
                                        ("今天", [20, 1402, 80, 1442]), ("空格", [300, 1500, 400, 1540])], height: 1554)
        XCTAssertEqual(HanTyper.candidateRow(now, before: before).map { now.words[$0].text }, ["今天", "金天"])
        XCTAssertEqual(HanTyper.candidateRow(before, before: before), [])
    }

    /// Per-character boxes Vision gave for the bar on the device frames (718 px wide), cut into cells.
    func testCellsCutTheBarAtItsWideCharacters() {
        func glyphs(_ text: String, _ widths: [Int], height: Int) -> [HanTyper.Glyph] {
            var x = 15
            return zip(text, widths).map { ch, w in defer { x += w }; return HanTyper.Glyph(char: ch, x0: x, x1: x + w, height: height) }
        }
        let beifang = HanTyper.cells(glyphs("北方北方人北房被杯背倍北", [36, 62, 31, 35, 58, 36, 63, 67, 67, 67, 63, 63], height: 36))
        XCTAssertEqual(beifang?.map(\.text), ["北方", "北方人", "北房", "被", "杯", "背", "倍", "北"])
        XCTAssertNil(HanTyper.cells(glyphs("美容S", [36, 36, 20], height: 36)), "a Latin letter: not the bar")
    }

    /// The bar for jintianxiawu as drawn (our test iPhone X, 720 px): 今天下午 | 今天下午三点在 | 今天 | 金. Vision's
    /// boxes made 今 a cell of its own by width; the ink gaps tell the cells.
    func testCellsByInkKeepAWordWhole() {
        var ink = [Bool](repeating: false, count: 720)
        func draw(_ x: Int, chars: Int) -> Int {  // 36 px glyphs, 4 px apart; the cell's end
            for c in 0..<chars { for i in 0..<36 { ink[x + c * 40 + i] = true } }
            return x + chars * 40 - 4
        }
        var x = 20, spans: [Int] = []
        for n in [4, 7, 2, 1] { spans.append(x); x = draw(x, chars: n) + 44 }
        let cut = HanTyper.inkSpans(ink, gap: 16)
        XCTAssertEqual(cut.map(\.lowerBound), spans)
        // Vision's boxes: each a share of the bar, the first one wide
        let text = Array("今天下午今天下午三点在今天金")
        var glyphs: [HanTyper.Glyph] = [], gx = 20
        for (i, ch) in text.enumerated() {
            let w = i == 0 ? 62 : 40
            glyphs.append(HanTyper.Glyph(char: ch, x0: gx, x1: gx + w, height: 36))
            gx += [3, 10, 12].contains(i) ? 80 : 40
        }
        XCTAssertEqual(HanTyper.cells(glyphs, spans: cut)?.map(\.text), ["今天下午", "今天下午三点在", "今天", "金"])
        XCTAssertNil(HanTyper.cells(Array(glyphs.prefix(2)) + [HanTyper.Glyph(char: "S", x0: 100, x1: 120, height: 36)], spans: cut))
    }

    func testTheFieldLeavesOutTheStatusBarAndWhatIsBelowTheBar() {
        let seen = HanTyper.Seen(words: [("23:17", [50, 20, 130, 45]), ("Manina AI", [40, 55, 150, 80]),
                                         ("今天", [40, 245, 110, 280]), ("我", [20, 950, 60, 985]),
                                         ("你", [100, 950, 140, 985])], height: 1560)
        XCTAssertEqual(HanTyper.field(seen, before: nil, bar: 940...995), "今天")
    }

    func testTheCandidateRowSkipsMixedSuggestionsAndStrayCharacters() {
        let before = HanTyper.Seen(words: [], height: 1560)
        let now = HanTyper.Seen(words: [("銚丽人女子美容S", [90, 1000, 300, 1030]), ("A会所", [340, 1000, 440, 1030]),
                                        ("锅贴", [15, 1100, 115, 1136]), ("个", [29, 1290, 65, 1316])], height: 1560)
        XCTAssertEqual(HanTyper.candidateRow(now, before: before).map { now.words[$0].text }, ["锅贴"])
    }
}

@MainActor final class TypeChunkTests: XCTestCase {
    func testLongTextSplitsOnCharacterBoundaries() {
        let text = String(repeating: "a", count: 500)
        let parts = TypeChunks.split(text)
        XCTAssertEqual(parts.joined(), text)
        XCTAssertTrue(parts.allSatisfy { $0.count <= TypeChunks.maxChars })
    }

    func testPinyinAndAccentsAreNotCutInsideACluster() {
        let mark = "e\u{301}"  // e + combining acute, one Character
        let text = String(repeating: mark, count: TypeChunks.maxChars + 3)
        XCTAssertEqual(TypeChunks.split(text).map(\.count), [TypeChunks.maxChars, 3])
        XCTAssertEqual(TypeChunks.split(""), [])
    }

    func testAPartialFirmwareReplyKeepsTheUntypedTail() async {
        let text = String(repeating: "b", count: 60)
        var sent: [String] = []
        do {
            try await TypeChunks.send(text, { piece in
                sent.append(piece)
                if sent.count == 1 { throw DeviceError(message: "err typed 10 of \(piece.count): budget") }
            }, space: {})
            XCTFail("expected the budget stop")
        } catch let halt as TypeHalted {
            XCTAssertEqual(halt.why, "budget")
            XCTAssertEqual(halt.left, String(repeating: "b", count: 60 - 10))
        } catch {
            XCTFail("unexpected \(error)")
        }
        XCTAssertEqual(TypeStop.parse("err typed 3 of 8: asleep")?.why, "asleep")
        XCTAssertNil(TypeStop.parse("err unknown command"))
    }

    /// The firmware trims each command line: the typed text is what reaches it trimmed, plus the space keys.
    final class TrimmingBoard {
        var typed = ""
        lazy var typer = HanTyper(send: { self.typed += $0.trimmingCharacters(in: .whitespaces) },
                                  key: { if $0 == "space" { self.typed += " " } }, toggle: {}, look: { nil })
    }

    /// 2026-12-15, our test iPhone X: typed piece by piece with no frame to check against, the spaces were lost.
    func testSpacesSurviveTheBoardsTrimWhenTypedBlind() async throws {
        let board = TrimmingBoard()
        _ = try await board.typer.attempt("Hello, welcome to Manina!")
        XCTAssertEqual(board.typed, "Hello, welcome to Manina!")
    }

    func testSpacesAtChunkEdgesSurvive() async throws {
        let text = "The quick brown fox jumps over the lazy dog ago " + "and again, every day of the week."
        XCTAssertEqual(TypeChunks.split(text)[0].last, " ", "the first chunk ends on a space")
        let board = TrimmingBoard()
        _ = try await board.typer.attempt(text, checkLetters: false)
        XCTAssertEqual(board.typed, text)
        var spaces = 0, sent: [String] = []
        try await TypeChunks.send("  a b  ", { sent.append($0) }, space: { spaces += 1 })
        XCTAssertEqual(sent, ["a b"])
        XCTAssertEqual(spaces, 4)
    }

    func testTypingStopsAndReportsTheRest() async throws {
        let text = String(repeating: "c", count: 50)
        var sent: [String] = []
        let typer = HanTyper(send: { piece in
            sent.append(piece)
            if piece.count > 10 { throw DeviceError(message: "err typed 4 of \(piece.count): asleep") }
        }, key: { _ in }, toggle: {}, look: { nil })
        let note = try await typer.type(text, checkLetters: false)
        XCTAssertEqual(sent.count, 1)
        XCTAssertTrue(note?.contains("typing stopped (asleep)") == true)
    }
}

final class TypingTestTests: XCTestCase {
    /// 1.0.21 gate, iPhone X: the blind compose tap missed by ~30 px after pointer drift. Every fixed tap aims now.
    func testEveryFixedTapFindsThePointerFirst() {
        let taps = (TypingTest.task.steps ?? []).compactMap(\.object).filter { $0["action"] == .str("tap") }
        XCTAssertEqual(taps.count, 3)
        for tap in taps {
            XCTAssertEqual(tap["precise"], .bool(true), "\(tap)")
            XCTAssertEqual(tap["blind"], .bool(true), "still a fixed move: no reference screen")
        }
    }

    func testLandsAcrossWrappedLines() {
        XCTAssertTrue(TypingTest.lands(TypingTest.sentence, in: ["9:41", "今天下午三点在望京SOHO开会，记得带", "MacBook充电器"]))
    }

    /// Exactly: an ASCII comma for the full-width one is wrong, and so is a mark whose width was not measured.
    func testAnAsciiMarkForAFullWidthOneFails() {
        XCTAssertFalse(TypingTest.lands(TypingTest.sentence, in: ["今天下午三点在望京SOHO开会,记得带", "MacBook充电器"]))
        XCTAssertFalse(TypingTest.lands(TypingTest.sentence, in: ["今天下午三点在望京SOHO开会\(TypingTest.unmeasured)记得带MacBook充电器"]))
        XCTAssertTrue(TypingTest.lands("他说“好”", in: ["他说\"好\""]), "OCR does not tell the quotes apart")
    }

    /// The ink around a mark, as measured on our test iPhone X (a 41 px line): "开会,记" with an ASCII comma, "f“，z"
    /// with a full-width one.
    func testAMarksWidthIsMeasuredByTheBlankAroundIt() {
        func ink(_ spans: [ClosedRange<Int>], to end: Int) -> [Bool] { (0..<end).map { x in spans.contains { $0.contains(x) } } }
        let ascii = ink([4...33, 38...42, 46...57, 59...76], to: 100)
        XCTAssertEqual(TypingTest.wide(ink: ascii, at: 41, height: 41), false)
        let full = ink([0...3, 5...8, 16...19, 46...59], to: 70)
        XCTAssertEqual(TypingTest.wide(ink: full, at: 20, height: 41), true)
        XCTAssertNil(TypingTest.wide(ink: ink([0...28, 33...36], to: 40), at: 35, height: 41), "nothing after it: the line's end")
    }

    func testOneWrongCharacterFails() {
        XCTAssertFalse(TypingTest.lands(TypingTest.sentence, in: ["今天下午三点在望京SOHO开会,记得戴MacBook充电器"]))
        XCTAssertFalse(TypingTest.lands(TypingTest.sentence, in: ["今天下午三点在望京开会,记得带MacBook充电器"]))
    }

    func testTheTaskEndsOnTheCheck() {
        XCTAssertTrue(TypingTest.task.steps?.last?.action.contains("\"expecttext\"") == true)
        XCTAssertTrue(Replay(intent: TypingTest.task).isScript, "a script runs its check itself, not the model")
    }
}
