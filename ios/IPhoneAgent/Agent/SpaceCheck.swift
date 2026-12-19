import Foundation

/// Spaces that never reach the field. With iOS's Full Keyboard Access on, a hardware keyboard's Space is "Activate":
/// the letters of "i love you Michael Jackson" landed and every space was eaten ("iloveyouMichaelJackson",
/// reproduced on our test iPhone X; off, the same text types fine). iOS has no API to read that setting, so a Latin
/// `type` with spaces is read back: its words joined on screen, and nowhere with their space, means the spaces went.
enum SpaceCheck {
    /// The text's words: letters and digits only, lowercased (punctuation is not what is checked).
    static func words(_ text: String) -> [String] {
        text.split(whereSeparator: \.isWhitespace).map(norm).filter { !$0.isEmpty }
    }

    /// Latin text with at least two words: its spaces are keys the iPhone has to take.
    static func applies(_ text: String) -> Bool {
        !HanTyper.isHan(text) && !Scripts.needsPaste(text) && words(text).count >= 2
    }

    /// The screen shows the text's words joined where they had a space (new since `before`), at least every other
    /// gap of them, and none of its gaps with the space.
    static func eaten(_ text: String, after: [String], before: [String]) -> Bool {
        let w = words(text)
        guard w.count >= 2 else { return false }
        var gaps: [(joined: String, spaced: String)] = []
        for i in 0..<(w.count - 1) { gaps.append((w[i] + w[i + 1], w[i] + " " + w[i + 1])) }
        let now = after.map(line), was = before.map(line)
        func tokens(_ lines: [String]) -> [Substring] { lines.flatMap { $0.split(separator: " ") } }
        let nowTokens = tokens(now), wasTokens = tokens(was)
        if gaps.contains(where: { gap in now.contains { $0.contains(gap.spaced) } }) { return false }
        let joined = gaps.filter { gap in
            nowTokens.contains { $0.contains(gap.joined) } && !wasTokens.contains { $0.contains(gap.joined) }
        }.count
        return joined > 0 && joined * 2 >= gaps.count
    }

    /// The text is on screen with its spaces: its words in order (OCR may read them apart, or slip a gap) and not
    /// run together the way eaten spaces leave them.
    static func shown(_ text: String, in lines: [String]) -> Bool {
        let w = words(text)
        let flat = lines.map(line).joined().filter { $0 != " " }
        return !w.isEmpty && flat.contains(w.joined()) && !eaten(text, after: lines, before: [])
    }

    /// A screen line as words: letters and digits lowercased, other characters gone, one space between words.
    private static func line(_ s: String) -> String {
        s.split(whereSeparator: \.isWhitespace).map(norm).filter { !$0.isEmpty }.joined(separator: " ")
    }

    private static func norm<S: StringProtocol>(_ s: S) -> String {
        String(s.lowercased().filter { $0.isLetter || $0.isNumber })
    }

    /// The fail reason's addition and run_end `error` when the spaces were eaten this run.
    static let cause = "spaces_eaten"
    static let reasonNote = "the iPhone dropped every space the board typed (Full Keyboard Access is on)"
}
