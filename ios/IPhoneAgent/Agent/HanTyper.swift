import Foundation
import NaturalLanguage

/// Plain text the board types in one `type` command. Initial estimate: short enough that each command
/// stays inside the firmware's 4 s type budget (and the 8 s task watchdog on older firmware, which types
/// the whole command before it can feed the watchdog). Splits on extended grapheme clusters, so a
/// combining accent is never cut in half.
enum TypeChunks {
    static let maxChars = 48

    static func split(_ text: String, maxChars: Int = maxChars) -> [String] {
        guard maxChars > 0, !text.isEmpty else { return text.isEmpty ? [] : [text] }
        var out: [String] = []
        var current = ""
        var count = 0
        for ch in text {
            if count >= maxChars {
                out.append(current)
                current = ""
                count = 0
            }
            current.append(ch)
            count += 1
        }
        if !current.isEmpty { out.append(current) }
        return out
    }

    /// Sends `text` in chunks. A firmware `err typed N of M: budget|asleep` becomes `TypeHalted`
    /// (N is bytes; chunks are ASCII, so it matches characters). Any other error is rethrown.
    ///
    /// The firmware trims each command line, so a chunk's leading and trailing spaces go as `space` key presses:
    /// 2026-12-15 on our test iPhone X, "Hello, welcome to Manina!" typed piece by piece (no frame to check against)
    /// came out "Hello,welcometoManina!", each " " sent as a `type` of its own and trimmed away; a 48-character
    /// chunk that ends on a space lost it the same way.
    static func send(_ text: String, _ send: (String) async throws -> Void,
                     space: () async throws -> Void) async throws {
        let pieces = split(text)
        for (i, piece) in pieces.enumerated() {
            let lead = piece.prefix { $0 == " " }.count
            let core = piece.dropFirst(lead).reversed().drop { $0 == " " }.reversed()
            let trail = piece.count - lead - core.count
            for _ in 0..<lead { try await space() }
            guard !core.isEmpty else { continue }
            do {
                try await send(String(core))
            } catch let error as DeviceError {
                guard let stop = TypeStop.parse(error.message) else { throw error }
                let kept = min(stop.typed, core.count)
                let left = String(core.dropFirst(kept)) + String(repeating: " ", count: trail) + pieces.dropFirst(i + 1).joined()
                throw TypeHalted(why: stop.why, left: left)
            }
            for _ in 0..<trail { try await space() }
        }
    }
}

/// The board stopped halfway through a `type` command. `left` is the part of this send that did not go in.
struct TypeHalted: Error {
    var why: String
    var left: String
}

enum TypeStop {
    static func parse(_ message: String) -> (typed: Int, total: Int, why: String)? {
        guard let range = message.range(of: "typed ") else { return nil }
        let parts = message[range.upperBound...].split(separator: " ").map(String.init)
        guard parts.count >= 4, parts[1] == "of", let typed = Int(parts[0]) else { return nil }
        let totalWord = parts[2].hasSuffix(":") ? String(parts[2].dropLast()) : parts[2]
        guard let total = Int(totalWord) else { return nil }
        let why = parts[3].trimmingCharacters(in: CharacterSet(charactersIn: ":"))
        guard why == "budget" || why == "asleep" else { return nil }
        return (typed, total, why)
    }
}

/// Text through the board's keyboard, piece by piece, each piece checked in the field before the next one goes in
/// (the agent must know what it typed; one wrong character deleted a whole text, and a typing it
/// could not confirm was typed again and again). The board types ASCII only, so Chinese goes in as pinyin.
///
/// What the iPhone's Pinyin keyboard does with the board's keys (reproduced on our test iPhone X, iOS 16): letters
/// compose (shown in the field, the candidates in the bar above the keyboard); space commits the highlighted
/// candidate, the first one at the start; the right arrow did not move the highlight on with the on-screen keyboard
/// up; a tap on a candidate commits it; return commits the letters as
/// they are (SOHO, MacBook); a digit or a comma typed while composing joins the composition, never picks a
/// candidate; with nothing composing, digits, punctuation and space go in as they are (a comma as the ASCII ",").
///
/// So each Han piece (a word, or a few short words up to `segment` characters) goes in as its pinyin; the screen is
/// read; the piece is picked in the candidate bar (space for the first, else a tap on its cell); not there, the letters are
/// deleted and the piece goes in smaller (words, then characters). A Latin word goes in as its letters and, when
/// they compose, return. Chinese punctuation is tapped on the on-screen keyboard (`marks`); everything else goes in
/// as it is, never while something composes. The read before each
/// piece (or the last read) checks the piece before it: what the field gained is the piece, or the piece is deleted
/// (only it: as many characters as it put there) and typed again smaller; an OCR slip (a character of another
/// pinyin) is not a wrong commit, since every candidate of the keys has their pinyin. Bounded: a piece goes in at most
/// `tries` times, the keyboard is switched (ctrl+space) at most once a typing; anything that does not check out stops
/// the typing with what is in the field and what is not (`Stop`).
@MainActor struct HanTyper {
    struct Seen {
        var words: [(text: String, box: [Int])]
        var height: Int
        var width = 0  // 0: not known (then a candidate is picked with the arrow, never tapped)
    }
    enum Piece: Equatable { case han(String), plain(String) }

    /// ASCII the board types as is (accented letters go through `key`: Accents).
    var send: (String) async throws -> Void
    var key: (String) async throws -> Void
    /// ctrl+space, waited for: pinyin <-> English.
    var toggle: () async throws -> Void
    /// A tap at a point of the screen (fractions): a candidate further on is tapped in the bar. With the on-screen
    /// Pinyin keyboard up the right arrow did not move the highlight (our test iPhone X, iOS 16: 望京, the second
    /// candidate, came out as the first, 王晶). nil: the right arrow.
    var tap: ((Double, Double) async throws -> Void)? = nil
    /// The screen's words once it settled; nil = no live screen (then everything is typed unchecked).
    var look: () async -> Seen?
    /// The run's input method (InputSource.shared); nil in tests that do not look at it.
    var source: InputSource? = nil
    /// A short pause after each commit, before the next keys (the keyboard takes the commit first); off in tests.
    var paced = true
    static let commitGap = 0.15
    /// Han characters in one piece: a group of short words commits with one space.
    static let segment = 4
    /// Times one piece goes in (the second time smaller) before the typing stops.
    static let tries = 2
    /// ctrl+space presses in one typing before Pinyin counts as unreachable. From a third-party keyboard the first
    /// press goes to the system keyboard used last, which can be English, and only the next one to Pinyin
    /// (reproduced on our test iPhone X with a test keyboard): one press said "no Pinyin" on a phone that has it.
    static let switches = 3
    /// Labels on the keyboard itself, not candidates (the space key is 选定 while composing, 空格 when not).
    static let keyLabels: Set<String> = ["空格", "选定", "确认", "拼音", "拼", "换行", "发送", "搜索", "前往", "完成"]
    /// The keyboard's own key labels telling the layout: Pinyin's, English's.
    static let pinyinLabels: Set<String> = ["空格", "选定", "确认", "换行"]
    static let englishLabels: Set<String> = ["space", "return"]

    /// A typing that stopped: the note for the model, and `rest` when the field holds exactly what was typed so far.
    struct Stop: Equatable {
        var note: String
        var rest: String? = nil
        /// No Pinyin input source could be reached (InputSource): the user is told.
        var noPinyin = false
        /// Typed, not read back (no live screen): not a failure, but the field is not known to hold it.
        var unsure = false
        /// All of it went in and was read back; only full-width marks went in as their ASCII forms (，→ ,). Not a
        /// part-way type: Enter may send it (SendGuard), the model is only told.
        var asciiMarks = false
    }

    /// The note for a text that went in whole but for full-width marks typed as ASCII.
    nonisolated static func asciiMarksNote(_ marks: String) -> String {
        "typed and read back whole, but \(marks) went in as ASCII punctuation (no on-screen Pinyin keyboard to tap the"
            + " full-width ones on); the text is in the field: go on (Enter sends it as it is)"
    }

    /// What the model is told when the typing could not be read back: never "read back", so it looks first.
    nonisolated static let trustedNote = "typed, but I couldn't read it back; look at the field before going on (type again only what is missing or wrong)"

    /// Types `text`; nil = typed and checked (or no screen to check), else what went wrong and what is left.
    func type(_ text: String, checkLetters: Bool = true) async throws -> String? {
        try await attempt(text, checkLetters: checkLetters).flatMap { $0.unsure ? nil : $0.note }
    }

    /// `type`, with what is left. `checkLetters` false: plain text on a keyboard known to be English (Pointer read
    /// it off the screen), typed in one go without reading the screen.
    func attempt(_ text: String, checkLetters: Bool = true) async throws -> Stop? {
        let start = Date(), looks = Tally()
        var counted = self
        counted.look = { looks.n += 1; return await look() }
        defer {
            let ms = Int(Date().timeIntervalSince(start) * 1000)
            DebugLog.write("type: \(text.count) chars in \(ms) ms, \(looks.n) screen reads")
        }
        do {
            if !Self.isHan(text), !checkLetters {
                try await enter(Accents.plan(text).strokes)
                return nil
            }
            return try await counted.stepwise(text)
        } catch let halt as TypeHalted {
            return Stop(note: "typing stopped (\(halt.why)); not typed: \"\(halt.left)\"")
        }
    }

    private final class Tally { var n = 0 }

    // MARK: - pieces

    /// One piece of the text: Han (its words, to go in smaller when the whole is not offered), a Latin word (letters,
    /// committed with return when they compose), or the rest (digits, punctuation, spaces), typed as is.
    enum Step: Equatable {
        case han([String]), latin(String), other(String)
        var text: String {
            switch self {
            case .han(let words): words.joined()
            case .latin(let s), .other(let s): s
            }
        }
    }

    /// "今天下午三点在望京SOHO开会，记得带MacBook充电器" → han 今天下午, han 三点在, han 望京, latin SOHO, han 开会,
    /// other "，", han 记得带, latin MacBook, han 充电器: short Han words grouped up to `segment` characters.
    static func steps(_ text: String) -> [Step] {
        var out: [Step] = []
        for piece in pieces(text) {
            switch piece {
            case .han(let word):
                if case .han(let group)? = out.last, group.joined().count + word.count <= segment {
                    out[out.count - 1] = .han(group + [word])
                } else {
                    out.append(.han([word]))
                }
            case .plain(let run):
                var current = "", latin = false
                func flush() {
                    guard !current.isEmpty else { return }
                    out.append(latin ? .latin(current) : .other(current))
                    current = ""
                }
                for ch in run {
                    let letter = ch.isASCII && ch.isLetter
                    if letter != latin { flush() }
                    latin = letter
                    current.append(ch)
                }
                flush()
            }
        }
        return out
    }

    /// A piece that did not check out, in smaller pieces: a group as its words, a word by halves, nil for one character.
    static func smaller(_ step: Step) -> [Step]? {
        guard case .han(let words) = step else { return nil }
        if words.count > 1 { return words.map { .han([$0]) } }
        let word = words[0]
        guard word.count > 1 else { return nil }
        let size = word.count > 2 ? 2 : 1
        return stride(from: 0, to: word.count, by: size).map { .han([String(word.dropFirst($0).prefix(size))]) }
    }

    /// The keys for a Han word on the Pinyin keyboard: its pinyin without the syllable mark (di'er → dier). With the
    /// hardware keyboard the ' key types the full-width ‘ there, which ends the composition (iOS 27).
    nonisolated static func pinyinKeys(_ word: String) -> String {
        Pointer.typeable(word).replacingOccurrences(of: "'", with: "")
    }

    // MARK: - typing

    /// A piece committed and not yet seen in the field: checked in the next read, with what was typed after it.
    private struct Pending {
        var step: Step
        var base: String  // the field before it
        var tries: Int
        var after: [String] = []  // `other` text typed since, exactly as typed (digits, punctuation)
    }

    /// Full-width marks that went in as ASCII (no on-screen Pinyin keyboard): the model is told.
    private final class Marks { var chars: [Character] = [] }

    private func stepwise(_ text: String) async throws -> Stop? {
        let ascii = Marks()
        let stop = try await stepwise(text, asAscii: ascii)
        guard !ascii.chars.isEmpty, stop == nil || stop?.unsure == true else { return stop }
        if stop == nil { return Stop(note: Self.asciiMarksNote(String(ascii.chars)), asciiMarks: true) }
        return Stop(note: "typed, but \(String(ascii.chars)) went in as ASCII punctuation (no on-screen Pinyin keyboard to "
                    + "tap the full-width ones on); look at the field")
    }

    private func stepwise(_ text: String, asAscii ascii: Marks) async throws -> Stop? {
        func noteAscii(_ ch: Character) { ascii.chars.append(ch) }
        var queue = Self.steps(text).map { (step: $0, tries: 1) }[...]
        guard let first = await look() else {  // no screen: typed unchecked, the model is told to look
            for (step, _) in queue { try await blind(step) }
            return Stop(note: Self.trustedNote, unsure: true)
        }
        var last = first, lastField = Self.field(first, before: nil)
        var pinyin: Bool? = Self.layout(first) ?? (source?.state == .pinyin ? true : nil)
        var toggles = 0  // ctrl+space presses in this typing (switches)
        var typed = ""  // read back in the field
        var pending: Pending?
        var bar: ClosedRange<Int>?  // the candidate bar's band, once seen
        var markLooks = 0  // marks to tap next on a page read off the screen, not blind
        func rest(_ from: [Step]) -> String { (from.map(\.text) + queue.map(\.step.text)).joined() }
        func stop(_ why: String, left: [Step]) -> Stop {
            Stop(note: "\(why); typed \"\(typed)\", not typed: \"\(rest(left))\"", rest: rest(left))
        }
        func moved(_ now: Seen) { lastField = Self.field(now, before: last, bar: bar); last = now }
        /// The screen once it shows `keys` at the field's end. The picture can come after the keys: a frame from
        /// before them looks settled (our test iPhone X: "kaihui" read on the frame still composing SOHO, its
        /// candidates taken for none). Looked at again a few times, then taken as it is (keys that went nowhere).
        func lookAfter(_ keys: String) async -> Seen? {
            guard var now = await look() else { return nil }
            for _ in 0..<Self.lagLooks where !Self.shows(keys, in: Self.field(now, before: last, bar: bar)) {
                if paced { try? await Task.sleep(nanoseconds: 600_000_000) }
                guard let again = await look() else { break }
                now = again
            }
            return now
        }
        /// A full-width mark tapped on the on-screen Pinyin keyboard's 123 page (`marks`), and the letters brought back.
        /// false: no such page came up (no on-screen keyboard, or an English one); nothing was typed.
        func tapMark(_ ch: Character) async throws -> Bool {
            guard let tap, let spot = Self.marks[ch] else { return false }
            let blind = markLooks == 0
            markLooks = max(0, markLooks - 1)
            // the page found once on this screen: its keys tapped without reading the screen (what they typed is read
            // back with the next piece, `settle`)
            if blind, last.width > 0, Self.layout(last) == true, let page = Self.pages[Self.size(last)] {  // Pinyin's keys on screen
                if paced { try await Task.sleep(nanoseconds: UInt64(Self.redraw * 1e9)) }
                try await tap(page.key.x, page.key.y)
                if paced { try await Task.sleep(nanoseconds: UInt64(Self.pageGap * 1e9)) }
                let at = page.spot(spot)
                try await tap(at.x, at.y)
                if paced { try await Task.sleep(nanoseconds: UInt64(Self.pageGap * 1e9)) }
                if !Self.pageCloses.contains(ch) {  // 拼音 sits where 123 was
                    try await tap(page.key.x, page.key.y)
                    if paced { try await Task.sleep(nanoseconds: UInt64(Self.pageGap * 1e9)) }
                }
                return true
            }
            guard let now = await look(), now.width > 0 else { return false }
            // already on the 123 page (a blind 拼音 tap that found the letters opened it)
            if let found = Self.numberPage(now), let back = Self.key("拼音", now) {
                let at = NumberPage(key: back, top: found.top, pitch: found.pitch).spot(spot)
                try await tap(at.x, at.y)
                if paced { try await Task.sleep(nanoseconds: UInt64(Self.pageGap * 1e9)) }
                if !Self.pageCloses.contains(ch) {
                    try await tap(back.x, back.y)
                    if paced { try await Task.sleep(nanoseconds: UInt64(Self.pageGap * 1e9)) }
                }
                return true
            }
            guard let page = Self.key("123", now) else { return false }
            try await tap(page.x, page.y)
            var at: (x: Double, y: Double)?
            for _ in 0...Self.lagLooks {  // the picture can still show the letters
                if paced { try await Task.sleep(nanoseconds: 400_000_000) }
                guard let shown = await look() else { break }
                if let found = Self.numberPage(shown) {
                    Self.pages[Self.size(shown)] = NumberPage(key: page, top: found.top, pitch: found.pitch)
                    at = NumberPage(key: page, top: found.top, pitch: found.pitch).spot(spot)
                    break
                }
            }
            guard let at else {
                if let shown = await look(), let back = Self.key("ABC", shown) ?? Self.key("拼音", shown) { try await tap(back.x, back.y) }
                return false
            }
            try await tap(at.x, at.y)
            if paced { try await Task.sleep(nanoseconds: UInt64(Self.pageGap * 1e9)) }
            // the page goes back to the letters after every mark but ： by itself (`pageCloses`); after ： its 拼音 key brings them
            if !Self.pageCloses.contains(ch) {
                try await tap(page.x, page.y)
                if paced { try await Task.sleep(nanoseconds: UInt64(Self.pageGap * 1e9)) }
            }
            return true
        }
        func lookAgain() async { if let fresh = await look() { last = fresh; lastField = Self.field(fresh, before: nil, bar: bar) } }

        /// Checks the pending piece in `now`, where `ahead` was typed since (at the cursor: composing letters or a
        /// Latin word). nil: it is there (or nothing pending). Else everything from the piece on is deleted and the
        /// steps to type in its place come back (empty: it failed twice, give up).
        func settle(_ now: Seen, ahead: String) async throws -> [Step]? {
            guard let p = pending else { return nil }
            pending = nil
            let after = p.after.joined()
            var field = Self.withoutComposing(Self.field(now, before: last, bar: bar), keys: ahead)
            // marks tapped last that came out as letters: a 123 tap missed (our test iPhone X, right after the pointer
            // homed), so the mark's key was a letter's on the letters page, and the pages went out of step for the
            // marks after it in the same run ("SOHO），" came out "SOHOhc", composing with `ahead`). The letters (one
            // at most per mark) and the marks that did land after the piece are deleted; the run is tapped again on
            // pages read off the screen
            let tail = String(after.reversed().prefix { Self.marks[$0] != nil }.reversed())
            let strays = min(tail.count, field.reversed().prefix { $0.isASCII && $0.isLetter }.count)
            var cut = 0  // characters at the field's end that go with `strays`
            if strays > 0 {
                field.removeLast(strays)
                let landed = min(tail.count - strays, field.reversed().prefix { !$0.isLetter && !$0.isNumber && !$0.isWhitespace }.count)
                field.removeLast(landed)
                cut = strays + landed
            }
            let rest = cut > 0 ? String(after.dropLast(tail.count)) : after
            let want = p.step.text + rest
            switch Self.check(want, base: p.base, now: field) {
            case .seen:
                typed += want
                DebugLog.write("type: \"\(p.step.text)\" read back in the field")
                guard cut > 0 else { return nil }
                DebugLog.write("type: \(tail) came out with \(strays) letter(s); deleting \(cut), tapping \(tail) on pages read off the screen")
                try await erase(ahead.count + cut)
                markLooks = tail.count
                return [.other(tail)]
            case .wrong(let shown):
                // what the piece put there: what was inserted, less what went in after it (exact keys)
                let own = max(0, shown.count - Self.core(rest).count)
                DebugLog.write("type: \"\(p.step.text)\" reads \"\(shown)\" in the field; deleting \(own) and what followed, typing it again")
                try await erase(ahead.count + cut + Self.typedCount(rest) + own)
                guard p.tries < Self.tries else { return [] }
                if cut > 0 { markLooks = tail.count }
                return (Self.smaller(p.step) ?? [p.step]) + p.after.map { .other($0) }
            }
        }

        while true {
            guard let (step, tries) = queue.popFirst() else {
                guard let p = pending else { return nil }
                guard let now = await look() else { return Stop(note: Self.trustedNote, unsure: true) }
                guard let again = try await settle(now, ahead: "") else { return nil }
                if again.isEmpty { return stop("\"\(p.step.text)\" did not come out right twice (deleted)", left: []) }
                queue.append(contentsOf: again.map { ($0, p.tries + 1) })
                await lookAgain()
                continue
            }
            switch step {
            case .han(let words):
                let word = words.joined(), keys = Self.pinyinKeys(word)
                if pinyin == false, toggles == 0 {  // Latin went in on the English keyboard: back to Pinyin
                    try await toggle()
                    toggles += 1
                    pinyin = nil
                    await lookAgain()
                }
                try await emit(keys)
                guard let now = await lookAfter(keys) else { return Stop(note: Self.trustedNote, unsure: true) }
                let held = pending
                if let again = try await settle(now, ahead: keys) {
                    if again.isEmpty { return stop("\"\(held?.step.text ?? "")\" did not come out right twice (deleted)", left: [step]) }
                    queue.insert(contentsOf: again.map { ($0, (held?.tries ?? 1) + 1) } + [(step, tries)], at: queue.startIndex)
                    await lookAgain()
                    continue
                }
                var row = Self.candidateRow(now, before: last)
                // the bar suggested after the last commit may hold the very words now offered: none looks new
                if row.isEmpty, let bar { row = Self.rowIn(now, band: bar) }
                let candidates = row.map { now.words[$0].text }
                if let seenBar = Self.band(now, row) { bar = seenBar }
                if row.isEmpty, Self.composing(now) {
                    // the keys compose (the keyboard shows 选定): Pinyin, but its candidates were not read
                    DebugLog.write("type: no candidate row for \(keys) in " + now.words.filter { $0.box.count == 4 && $0.box[1] * 100 >= now.height * 35 }
                        .map { "\($0.text)@\($0.box[1])" }.joined(separator: " "))
                    try await erase(keys.count)
                    return stop("the candidates for \(keys) could not be read off the screen (its letters deleted)", left: [step])
                }
                if row.isEmpty || Self.layout(now) == false {
                    // no candidates: the letters went in as they are (English), or as Zhuyin symbols
                    let field = Self.field(now, before: last, bar: bar)
                    let symbols = Self.zhuyinCount(field) - Self.zhuyinCount(lastField)
                    let kind: Foreign = symbols >= 1 ? .zhuyin : .letters
                    guard field.count > lastField.count || Self.layout(now) == false else {
                        return stop("nothing appeared in the field (it may not have focus): tap the text field, then type again", left: [step])
                    }
                    try await erase(kind == .letters ? keys.count : symbols)
                    if toggles >= Self.switches {
                        source?.state = .unreachable(kind)
                        DebugLog.write("type: \(keys) came out as \(kind.rawValue) after \(toggles) ctrl+space: no Pinyin keyboard")
                        return Stop(note: Self.noPinyinNote(kind, text: rest([step])) + "; typed \"\(typed)\"", rest: rest([step]), noPinyin: true)
                    }
                    DebugLog.write("type: \(keys) came out as \(kind.rawValue): not Pinyin; deleted, ctrl+space (\(toggles + 1))")
                    try await toggle()
                    toggles += 1
                    pinyin = nil
                    await lookAgain()
                    queue.insert((step, tries), at: queue.startIndex)
                    continue
                }
                pinyin = true
                if source?.state == .unknown { source?.state = .pinyin }
                guard let at = Self.choice(word, in: candidates) else {
                    try await erase(keys.count)
                    await lookAgain()
                    if let smaller = Self.smaller(step) {
                        DebugLog.write("type: \"\(word)\" (\(keys)) is not among the candidates \(candidates.prefix(6)); smaller")
                        queue.insert(contentsOf: smaller.map { ($0, tries) }, at: queue.startIndex)
                        continue
                    }
                    return stop("\"\(word)\" is not among the candidates for \(keys) (its letters deleted)", left: [step])
                }
                if at > 0, let tap, now.width > 0, now.words[row[at]].box.count == 4 {
                    let b = now.words[row[at]].box
                    try await tap(Double(b[0] + b[2]) / 2 / Double(now.width), Double(b[1] + b[3]) / 2 / Double(now.height))
                } else {
                    for _ in 0..<at { try await key("right") }
                    try await key("space")
                }
                if paced { try await Task.sleep(nanoseconds: UInt64(Self.commitGap * 1e9)) }
                DebugLog.write("type: \"\(word)\" (\(keys)): candidate \(at + 1) of \(candidates.count)")
                pending = Pending(step: step, base: Self.withoutComposing(Self.field(now, before: last, bar: bar), keys: keys), tries: tries)
                moved(now)
            case .latin(let letters):
                try await emit(letters)
                guard let now = await lookAfter(letters) else { return Stop(note: Self.trustedNote, unsure: true) }
                let held = pending
                if let again = try await settle(now, ahead: letters) {
                    if again.isEmpty { return stop("\"\(held?.step.text ?? "")\" did not come out right twice (deleted)", left: [step]) }
                    queue.insert(contentsOf: again.map { ($0, (held?.tries ?? 1) + 1) } + [(step, tries)], at: queue.startIndex)
                    await lookAgain()
                    continue
                }
                let shown = Self.layout(now)
                let base = Self.withoutComposing(Self.field(now, before: last, bar: bar), keys: letters)
                // composing: return commits the letters as they are. Only on a keyboard seen to be Pinyin: return on
                // the English one is a new line, or sends
                if shown == true || (shown == nil && pinyin == true) {
                    try await key("enter")
                    if paced { try await Task.sleep(nanoseconds: UInt64(Self.commitGap * 1e9)) }
                    pinyin = true
                } else if shown == false {
                    pinyin = false
                }
                pending = Pending(step: step, base: base, tries: tries)
                moved(now)
            case .other(let s):
                if s.contains(where: { Self.marks[$0] != nil }), tap != nil, pinyin == false, toggles == 0 {
                    try await toggle()  // full-width marks are on the Pinyin keyboard's 123 page, not the English one
                    toggles += 1
                    pinyin = nil
                    await lookAgain()
                }
                var plain = ""
                for ch in s {
                    guard Self.marks[ch] != nil, tap != nil else { plain.append(ch); continue }
                    if !plain.isEmpty { try await enter(Accents.plan(plain).strokes); plain = "" }
                    if try await tapMark(ch) { continue }
                    DebugLog.write("type: \(ch) went in as ASCII: no on-screen Pinyin keyboard to tap it on")
                    noteAscii(ch)
                    try await enter(Accents.plan(String(ch)).strokes)
                }
                if !plain.isEmpty { try await enter(Accents.plan(plain).strokes) }
                if paced { try await Task.sleep(nanoseconds: UInt64(Self.commitGap * 1e9)) }
                // exact keys (one character each): checked with the piece before them, if any
                if pending != nil { pending?.after.append(s) } else { typed += s }
            }
        }
    }

    /// Characters `text` makes in the field when typed with nothing composing (one a key; Accents' letters one each).
    static func typedCount(_ text: String) -> Int { Accents.plan(text).typed.count }

    /// With no screen: Han as its pinyin and space (the first candidate), the rest as it is.
    private func blind(_ step: Step) async throws {
        switch step {
        case .han(let words):
            try await emit(Self.pinyinKeys(words.joined()))
            try await key("space")
        case .latin(let s), .other(let s):
            try await enter(Accents.plan(s).strokes)
        }
    }

    // MARK: - reading

    /// The layout the keyboard's own key labels show: true Pinyin, false English, nil none on screen (a hardware
    /// keyboard hides it on some iPhones).
    static func layout(_ seen: Seen) -> Bool? {
        let lower = seen.words.filter { $0.box.count == 4 && $0.box[1] * 100 >= seen.height * 55 }.map { $0.text.trimmingCharacters(in: .whitespaces) }
        if lower.contains(where: pinyinLabels.contains) { return true }
        if lower.contains(where: { englishLabels.contains($0.lowercased()) }) { return false }
        return nil
    }

    /// Chinese punctuation the board's keys cannot make: on the Pinyin keyboard they type the ASCII marks (",", "?";
    /// also with alt or ctrl), reproduced on our test iPhone X (iOS 16). The on-screen Pinyin keyboard's 123 page has
    /// them full-width: on the row under the digits ：；（） on keys 3-6 and “” on keys 9-10 (`at`: 0-based, ten keys
    /// across the screen), on the row under that 。，、？！ on the first five of its six wide keys (1.2 keys each, the six centred).
    static let marks: [Character: (row: Int, at: Int)] = [
        "：": (1, 2), "；": (1, 3), "（": (1, 4), "）": (1, 5), "“": (1, 8), "”": (1, 9),
        "。": (2, 0), "，": (2, 1), "、": (2, 2), "？": (2, 3), "！": (2, 4)]

    /// The 123 page's rows in `seen` (fractions of the height): its digit row and its 拼音 key (bottom left), three rows
    /// apart. nil when that page is not up.
    static func numberPage(_ seen: Seen) -> (top: Double, pitch: Double)? {
        guard seen.width > 0, let back = key("拼音", seen) else { return nil }
        // the digit row, read as one word or digit by digit (our test iPhone X), well above the 拼音 key's row
        let rows = seen.words.filter { w in
            let t = w.text.filter { !$0.isWhitespace }
            return w.box.count == 4 && w.box[1] * 100 >= seen.height * 50 && !t.isEmpty && t.allSatisfy(\.isNumber)
        }.map { Double($0.box[1] + $0.box[3]) / 2 / Double(seen.height) }.filter { $0 < back.y - 0.1 }.sorted()
        guard !rows.isEmpty else { return nil }
        let top = rows[rows.count / 2], pitch = (back.y - top) / 3
        return pitch > 0 ? (top, pitch) : nil
    }

    /// Where a mark's key is on the 123 page in `seen` (fractions); nil when that page is not up.
    static func markSpot(_ spot: (row: Int, at: Int), _ seen: Seen) -> (x: Double, y: Double)? {
        numberPage(seen).map { NumberPage(key: (0, 0), top: $0.top, pitch: $0.pitch).spot(spot) }
    }

    /// The Pinyin keyboard's 123 page as read once on a screen: its 123 key (拼音 on the page) and its rows. Read each
    /// time, a mark took 9 to 24 s (three screen reads or more); tapped from here, 2 to 3.5 s (our test iPhone X).
    struct NumberPage {
        var key: (x: Double, y: Double)
        var top, pitch: Double
        func spot(_ spot: (row: Int, at: Int)) -> (x: Double, y: Double) {
            let x = spot.row == 1 ? (Double(spot.at) + 0.5) / 10 : 0.5 + (Double(spot.at) - 2.5) * 0.12
            return (x, top + pitch * Double(spot.row))
        }
    }

    /// The 123 page found per screen size ("720x1560").
    static var pages: [String: NumberPage] = [:]
    static func size(_ seen: Seen) -> String { "\(seen.width)x\(seen.height)" }
    /// The marks after which the page goes back to the letters by itself; after the others (：) 拼音 brings them back.
    /// Reproduced on our test iPhone X (iOS 16) for each: only ： stays on the 123 page. A 拼音 tap after ；“”（） opened
    /// the 123 page again, the next word went in on the board's keys with it up, and the next mark's 123 tap (拼音 there)
    /// brought the letters, so that mark typed the letter under it (；别迟到！ came out ；别迟到n).
    static let pageCloses: Set<Character> = ["。", "，", "、", "？", "！", "；", "（", "）", "“", "”"]
    /// A pause after each tap on the keyboard (it switches pages at once).
    static let pageGap = 0.25
    /// A pause before the 123 tap after a commit: the keyboard redraws its bar then and lost the tap (our test iPhone X:
    /// missed 36 to 371 ms after the commit, taken 412 to 600 ms after it).
    static let redraw = 0.5

    /// The centre of a key labelled `label` in the keyboard (the lowest 30% of the screen), in fractions.
    static func key(_ label: String, _ seen: Seen) -> (x: Double, y: Double)? {
        guard seen.width > 0, let w = seen.words.last(where: { $0.box.count == 4 && $0.box[1] * 100 >= seen.height * 70
                  && $0.text.trimmingCharacters(in: .whitespaces) == label }) else { return nil }
        return (Double(w.box[0] + w.box[2]) / 2 / Double(seen.width), Double(w.box[1] + w.box[3]) / 2 / Double(seen.height))
    }

    /// Looks again for a picture that lags the keys (`lookAfter`), 0.6 s apart.
    static let lagLooks = 3

    /// Whether the field ends with the letters just typed (composing, or as typed): their last four, case and
    /// spaces aside (iOS shows composing pinyin by syllables; OCR may misread a letter further back).
    static func shows(_ keys: String, in field: String) -> Bool {
        let k = keys.lowercased().filter { $0.isLetter }, f = field.lowercased().filter { $0.isLetter }
        return !k.isEmpty && f.hasSuffix(String(k.suffix(4)))
    }

    /// The status bar's height in % of the screen: its clock and the back link to the app before ("◀ Manina AI")
    /// are not the field, and a clock that turns a minute between two reads made a commit look wrong (our test
    /// iPhone X, 2026-12-12).
    static let statusBar = 6

    /// Whether the keyboard's keys read as Pinyin composing (space 选定, return 确认).
    static func composing(_ seen: Seen) -> Bool {
        seen.words.contains { $0.box.count == 4 && $0.box[1] * 100 >= seen.height * 55
            && ["选定", "确认"].contains($0.text.trimmingCharacters(in: .whitespaces)) }
    }

    /// The field's text: the screen's words above the keyboard, run together without spaces. Left out: the status
    /// bar, the candidate row against `before`, the bar's band and all below it once a row was seen there (`bar`:
    /// after a commit it suggests words), and what lies below the keyboard's top (its key labels sit on its lowest
    /// row, about 28% of the screen below the bar on an iPhone X; reproduced on our test iPhone X).
    static func field(_ seen: Seen, before: Seen?, bar: ClosedRange<Int>? = nil) -> String {
        let row = Set(before.map { candidateRow(seen, before: $0) } ?? [])
        let labels = pinyinLabels.union(englishLabels)
        let labelTop = seen.words.filter { $0.box.count == 4 && $0.box[1] * 100 >= seen.height * 70
            && labels.contains($0.text.trimmingCharacters(in: .whitespaces).lowercased()) }.map { $0.box[1] }.min()
        let cut = labelTop.map { $0 - seen.height * 28 / 100 } ?? seen.height
        return seen.words.indices.filter { i in
            let w = seen.words[i]
            guard !row.contains(i), w.box.count == 4 else { return !row.contains(i) }
            let center = (w.box[1] + w.box[3]) / 2
            return center < cut && center < (bar?.lowerBound ?? .max) && center * 100 > seen.height * statusBar
        }.map { seen.words[$0].text }.joined().filter { !$0.isWhitespace }
    }

    /// The candidate row by where the bar is: the Han words in its band, left to right.
    static func rowIn(_ seen: Seen, band: ClosedRange<Int>) -> [Int] {
        seen.words.indices.filter { i in
            let w = seen.words[i]
            return w.box.count == 4 && !w.text.isEmpty && w.text.allSatisfy { isHan(String($0)) }
                && !keyLabels.contains(w.text) && band.contains((w.box[1] + w.box[3]) / 2)
        }.sorted { seen.words[$0].box[0] < seen.words[$1].box[0] }
    }

    /// The band (top...bottom) of a candidate row, a little wider.
    static func band(_ seen: Seen, _ row: [Int]) -> ClosedRange<Int>? {
        let boxes = row.map { seen.words[$0].box }.filter { $0.count == 4 }
        guard let top = boxes.map({ $0[1] }).min(), let bottom = boxes.map({ $0[3] }).max() else { return nil }
        let pad = (bottom - top) / 4
        return (top - pad)...(bottom + pad)
    }

    /// The field without the letters composing at its end (iOS shows them in the field, by syllables).
    static func withoutComposing(_ field: String, keys: String) -> String {
        var f = Array(field), k = Array(keys.lowercased())
        while let c = f.last, c.isASCII, c.isLetter || c == "'" {
            if let l = k.last, Character(c.lowercased()) == l { k.removeLast() } else if c != "'" { break }
            f.removeLast()
        }
        return String(f)
    }

    enum Check: Equatable { case seen, wrong(String) }

    /// Whether the field now holds `want` where it grew since `base`: what was inserted (the text between the common
    /// start and the common end) is `want`, up to OCR slips. A Han character in its place with the same pinyin is the
    /// keyboard's other candidate, a real wrong commit; one with another pinyin is OCR reading it otherwise. Letters
    /// composing at the end are left out. `wrong` carries what was inserted instead (deleted by its length).
    static func check(_ want: String, base: String, now: String) -> Check {
        let w = core(want), inserted = inserted(base: core(base), now: core(now))
        let han = isHan(want)
        // pinyin of the next piece composing after it: not part of it
        let got = han ? String(inserted.reversed().drop { $0.isASCII && $0.isLetter }.reversed()) : inserted
        if got == w || count(w, in: core(now)) > count(w, in: core(base)) { return .seen }
        if got.isEmpty, w.isEmpty { return .seen }
        if got.count == w.count, !otherCandidate(w, in: got) { return .seen }  // OCR slips only
        if !han, got.lowercased() == w.lowercased() { return .seen }  // a capital the field shows otherwise
        return .wrong(got.isEmpty ? "" : got)
    }

    /// What `now` has that `base` has not: the text between their common start and common end.
    static func inserted(base: String, now: String) -> String {
        let b = Array(base), n = Array(now)
        var head = 0
        while head < b.count, head < n.count, b[head] == n[head] { head += 1 }
        var tail = 0
        while tail < b.count - head, tail < n.count - head, b[b.count - 1 - tail] == n[n.count - 1 - tail] { tail += 1 }
        return String(n[head..<(n.count - tail)])
    }

    /// A wanted character missing while one with its pinyin, not wanted, is there: the keyboard's other candidate
    /// (西安 for 西岸), a wrong commit, not a misread.
    static func otherCandidate(_ want: String, in text: String) -> Bool {
        var pinyin: [Character: String] = [:]
        func py(_ c: Character) -> String {
            if let p = pinyin[c] { return p }
            let p = Pointer.typeable(String(c)); pinyin[c] = p; return p
        }
        let w = Array(want), t = Array(text)
        guard w.count == t.count else { return true }
        return zip(w, t).contains { a, b in a != b && (py(a) == py(b) || !isHan(String(b))) }
    }

    /// Letters, digits and Han, folded: what OCR reads reliably (punctuation and spaces left out).
    static func core(_ text: String) -> String {
        Scripts.fold(text.applyingTransform(.fullwidthToHalfwidth, reverse: false) ?? text).filter { $0.isLetter || $0.isNumber }
    }

    /// One `type` command, split so a long run cannot sit inside the board's watchdog.
    private func emit(_ text: String) async throws {
        try await TypeChunks.send(text, send, space: { try await key("space") })
    }

    private func enter(_ strokes: [Accents.Stroke]) async throws {
        for stroke in strokes {
            switch stroke {
            case .text(let t): try await emit(t)
            case .key(let k): try await key(k)
            }
        }
    }

    private func erase(_ count: Int) async throws {
        for _ in 0..<max(0, count) { try await key("backspace") }
    }

    /// The candidate to pick for `word` (0 = the first): an exact one, else one that reads as it but for OCR slips (a
    /// character of another pinyin in its place).
    static func choice(_ word: String, in candidates: [String]) -> Int? {
        if let at = candidates.firstIndex(of: word) { return at }
        return candidates.firstIndex { $0.count == word.count && !otherCandidate(word, in: $0) }
    }

    struct Glyph { var char: Character; var x0, x1, height: Int }
    /// What OCR makes of the chevron at the candidate bar's end that opens the full list (2026-11-11 trace: "<", "：v").
    static let barTail = Set("<>vV∨^：:﹀…·.")

    /// The candidates in one OCR word of the candidate bar; nil when the word is not a run of Han characters (bar
    /// the chevron at its end). Vision reads the bar's tight cells as one word ("北方北方人北房被杯背倍北" for
    /// beifang, 2026-11-11 trace), its box for each character spanning that character's share of the bar: a cell's
    /// last character takes the gap to the next cell and comes out about 1.6 to 2 times as wide as high, the other
    /// characters about square. Plain text cut here does no harm: the candidate row is told apart by its new words.
    static func cells(_ glyphs: [Glyph]) -> [(text: String, x0: Int, x1: Int)]? {
        var run = glyphs[...]
        while let last = run.last, run.count > glyphs.count - 2, !isHan(String(last.char)), barTail.contains(last.char) {
            run.removeLast()
        }
        guard run.count >= 2, run.allSatisfy({ isHan(String($0.char)) && $0.height > 0 && $0.x1 > $0.x0 }) else { return nil }
        var out: [(text: String, x0: Int, x1: Int)] = [], text = "", x0 = run.first!.x0
        for (i, g) in zip(run.indices, run) {
            text.append(g.char)
            if (g.x1 - g.x0) * 10 > g.height * 13 || i == run.indices.last {
                out.append((text, x0, g.x1))
                (text, x0) = ("", g.x1)
            }
        }
        return out
    }

    /// The bar's cells from its pixels: `ink` tells, column by column across an OCR word's box, whether anything is
    /// drawn there; columns with ink closer than `gap` belong to one cell (a candidate's characters sit about 5 px
    /// apart, candidates about 40 px, on our test iPhone X's 720 px frame). Vision's per-character boxes alone cut
    /// 今天下午 into 今 and 天下午 there, and the right arrow then went one candidate too far.
    nonisolated static func inkSpans(_ ink: [Bool], gap: Int) -> [ClosedRange<Int>] {
        var spans: [ClosedRange<Int>] = []
        for (x, on) in ink.enumerated() where on {
            if let last = spans.last, x - last.upperBound <= gap {
                spans[spans.count - 1] = last.lowerBound...x
            } else {
                spans.append(x...x)
            }
        }
        return spans
    }

    /// `cells` by ink: each character goes to the span its first em covers most (Vision's boxes start where the
    /// character starts, the last one of a cell runs on over the gap). Spans with no character (the chevron) drop.
    /// nil when the word is not a run of Han characters or a character lands on no span.
    static func cells(_ glyphs: [Glyph], spans: [ClosedRange<Int>]) -> [(text: String, x0: Int, x1: Int)]? {
        var run = glyphs[...]
        while let last = run.last, run.count > glyphs.count - 2, !isHan(String(last.char)), barTail.contains(last.char) {
            run.removeLast()
        }
        guard run.count >= 2, !spans.isEmpty,
              run.allSatisfy({ isHan(String($0.char)) && $0.height > 0 && $0.x1 > $0.x0 }) else { return nil }
        var texts = [String](repeating: "", count: spans.count)
        for g in run {
            let em = g.x0...(g.x0 + g.height)
            let cover = spans.map { s in max(0, min(s.upperBound, em.upperBound) - max(s.lowerBound, em.lowerBound)) }
            guard let best = cover.indices.max(by: { cover[$0] < cover[$1] }), cover[best] > 0 else { return nil }
            texts[best].append(g.char)
        }
        return zip(texts, spans).filter { !$0.0.isEmpty }.map { ($0.0, $0.1.lowerBound, $0.1.upperBound) }
    }

    /// "今天天气不错, ok" → han 今天, han 天气, han 不错, plain ", ok": Han runs cut into words of ≤ 4.
    static func pieces(_ text: String) -> [Piece] {
        var out: [Piece] = [], run = "", runHan = false
        func flush() {
            guard !run.isEmpty else { return }
            out += runHan ? words(run).map(Piece.han) : [.plain(run)]
            run = ""
        }
        for ch in text {
            let han = isHan(String(ch))
            if han != runHan { flush() }
            run.append(ch)
            runHan = han
        }
        flush()
        return out
    }

    /// A Han run in words (the system's Chinese word breaker), longer ones cut into pieces of ≤ 4.
    static func words(_ run: String) -> [String] {
        let tokenizer = NLTokenizer(unit: .word)
        tokenizer.setLanguage(.simplifiedChinese)
        tokenizer.string = run
        var words: [String] = []
        tokenizer.enumerateTokens(in: run.startIndex..<run.endIndex) { range, _ in
            words.append(String(run[range]))
            return true
        }
        if words.joined() != run { words = [run] }  // the breaker skipped something: cut the run as is
        return words.flatMap { w -> [String] in
            stride(from: 0, to: w.count, by: segment).map { String(w.dropFirst($0).prefix(segment)) }
        }
    }

    nonisolated static func isHan(_ s: String) -> Bool {
        s.unicodeScalars.contains { (0x4e00...0x9fff).contains($0.value) || (0x3400...0x4dbf).contains($0.value) }
    }

    /// Indexes (left to right) of the candidate row: the row in the lower part of the screen with the most Han
    /// words that were not on the screen before, plus the other Han words on that row. Only words all of Han
    /// characters count, and the bar counts by its cells (`cells`): read as one word, the bar lost to a search
    /// suggestion row ("…美容S P A会所": two new Han words) or a stray 个 read off a key (2026-11-11 trace).
    static func candidateRow(_ now: Seen, before: Seen, ignoring: Set<Int> = []) -> [Int] {
        var old: [String: Int] = [:]
        // the previous candidate row is gone once new pinyin is typed: its words do not count as old
        for (i, w) in before.words.enumerated() where !ignoring.contains(i) { old[w.text, default: 0] += 1 }
        func center(_ i: Int) -> Int { (now.words[i].box[1] + now.words[i].box[3]) / 2 }
        func size(_ i: Int) -> Int { max(1, now.words[i].box[3] - now.words[i].box[1]) }
        let han = now.words.indices.filter { i in
            let t = now.words[i].text
            return now.words[i].box.count == 4 && !t.isEmpty && t.allSatisfy({ isHan(String($0)) })
                && center(i) > now.height * 35 / 100
        }
        // a key's label (选定 while composing) never anchors the row, but a candidate that reads like one (搜索) is
        // still in it when it sits on the row of the others
        var fresh: [Int] = []
        for i in han where !keyLabels.contains(now.words[i].text) {
            if old[now.words[i].text, default: 0] > 0 { old[now.words[i].text]! -= 1 } else { fresh.append(i) }
        }
        func sameRow(_ a: Int, _ b: Int) -> Bool { abs(center(a) - center(b)) * 2 < max(size(a), size(b)) }
        func tally(_ i: Int) -> (words: Int, chars: Int) {
            let row = fresh.filter { sameRow($0, i) }
            return (row.count, row.reduce(0) { $0 + now.words[$1].text.count })
        }
        guard let anchor = fresh.max(by: { a, b in
            let (ta, tb) = (tally(a), tally(b))
            return ta != tb ? ta < tb : center(a) < center(b)  // most new words, then characters, then the lowest
        }) else { return [] }
        return han.filter { sameRow($0, anchor) }.sorted { now.words[$0].box[0] < now.words[$1].box[0] }
    }

    /// The screen's text without the candidate row, run together (a field's text wraps over lines).
    static func fieldText(_ seen: Seen, minus row: [Int]) -> String {
        let skip = Set(row)
        return seen.words.indices.filter { !skip.contains($0) }.map { seen.words[$0].text }.joined()
            .filter { !$0.isWhitespace }
    }

    static func count(_ needle: String, in text: String) -> Int {
        guard !needle.isEmpty else { return 0 }
        return text.components(separatedBy: needle).count - 1
    }
}

extension HanTyper.Piece {
    var text: String {
        switch self { case .han(let s), .plain(let s): return s }
    }
}
