import Foundation

/// Settings › Developer › Typing test: types a long mixed Chinese and Latin sentence into a new note in Notes through
/// the board (HanTyper), then reads the screen and checks every character landed, with no model in the loop.
/// The last step (`expecttext`) ends the run: done when the text is on screen, fail with what was read otherwise.
enum TypingTest {
    static let sentence = "今天下午三点在望京SOHO开会，记得带MacBook充电器"

    static var task: SavedTask { task(sentence) }

    /// The test with another text (the harness: `-typing-test TEXT`).
    static func task(_ sentence: String) -> SavedTask {
        func move(_ a: JObject) -> RecordedStep {
            var a = a
            a["blind"] = .bool(true)
            // a fixed tap finds the pointer first: on our test iPhone X the compose tap (921, 929) missed by ~30 px
            // after the pointer drifted during the open (1.0.21 gate), and the test failed with nothing typed
            if a["action"] == .str("tap") { a["precise"] = .bool(true) }
            return RecordedStep(action: a, sure: true, frame: nil)
        }
        return SavedTask(name: "Typing test", prompt: "Typing test: open Notes, start a new note, type \(sentence) and check it.",
                         steps: [
                            move(["action": .str("open"), "app": .str("Notes")]),
                            move(["action": .str("wait"), "seconds": .num(2)]),
                            // back twice (to the notes, or the folders: no keyboard there), then compose, bottom
                            // right on both (iOS 16-18). cmd+n did nothing on our test iPhone X when Notes reopened
                            // an empty note
                            move(["action": .str("tap"), "x": .num(111), "y": .num(81)]),
                            move(["action": .str("wait"), "seconds": .num(1.5)]),
                            move(["action": .str("tap"), "x": .num(111), "y": .num(81)]),
                            move(["action": .str("wait"), "seconds": .num(1.5)]),
                            move(["action": .str("tap"), "x": .num(921), "y": .num(929)]),
                            move(["action": .str("wait"), "seconds": .num(2)]),
                            move(["action": .str("type"), "text": .str(sentence)]),
                            RecordedStep(action: ["action": .str("expecttext"), "text": .str(sentence)], sure: true, frame: nil),
                         ])
    }

    /// Whether `want` reads on screen exactly: the lines joined in order (a wrapped line breaks nowhere in the text),
    /// spaces dropped, each two-width mark as its ink measured it (`UITreeOCR.lines(widths:)`), the quotes folded
    /// (“ ” and " are one character to OCR).
    static func lands(_ want: String, in lines: [String]) -> Bool {
        let fold = { (s: String) in String(s.compactMap { c -> Character? in
            if c.isWhitespace { return nil }
            return "“”".contains(c) ? "\"" : c
        }) }
        return fold(lines.joined()).contains(fold(want))
    }

    /// The marks that come in two widths: full-width (typed on the Pinyin keyboard's 123 page) and ASCII (the board's
    /// keys), by either of the two.
    static let twins: [Character: (full: Character, ascii: Character)] = {
        let pairs: [(Character, Character)] = [("，", ","), ("。", "."), ("：", ":"), ("；", ";"), ("！", "!"), ("？", "?"),
                                               ("（", "("), ("）", ")")]
        var out: [Character: (full: Character, ascii: Character)] = [:]
        for (full, ascii) in pairs { out[full] = (full, ascii); out[ascii] = (full, ascii) }
        return out
    }()

    /// A two-width mark whose width could not be measured (nothing after it on its line): never equal to either.
    static let unmeasured: Character = "□"

    /// Whether the mark whose ink is nearest `x` (columns of its line, `height` high) is full-width: the blank around
    /// it, from the ink before it to the ink after it less its own, is most of a square cell for a full-width mark and
    /// a sliver for an ASCII one (our test iPhone X, a 41 px line: 35 px around "，", 9 to 10 px around ","). nil: no
    /// ink before or after it on the line.
    static func wide(ink: [Bool], at x: Int, height: Int) -> Bool? {
        let spans = HanTyper.inkSpans(ink, gap: 1)
        let near = spans.indices.filter { spans[$0].count * 2 <= height }.min { a, b in
            func off(_ r: ClosedRange<Int>) -> Int { r.contains(x) ? 0 : min(abs(r.lowerBound - x), abs(r.upperBound - x)) }
            return off(spans[a]) < off(spans[b])
        }
        guard let k = near, k > 0, k < spans.count - 1 else { return nil }
        let blank = spans[k + 1].lowerBound - spans[k - 1].upperBound - spans[k].count
        return blank * 100 >= height * 45
    }
}

extension AgentLoop {
    /// `expecttext`: the run's verdict on the screen as it is now (OCR, Chinese and English, whole lines).
    func expectText(_ want: String) async -> ScriptResult {
        _ = await settle()
        var read: [String] = []
        if let frame = screen?.frame, let img = Vision.image(frame) {
            read = await UITreeOCR.lines(img, whole: true, widths: true).map(\.text)
        }
        if TypingTest.lands(want, in: read) {
            record(screen?.frame, ["action": .str("done"), "answer": .str("the text landed exactly: \(want)")])
        } else {
            record(screen?.frame, ["action": .str("fail"), "reason": .str("not on screen as typed: \(want); read (\(TypingTest.unmeasured): "
                                     + "a mark whose width could not be measured): " + read.joined(separator: " | "))])
        }
        return .ended
    }
}
