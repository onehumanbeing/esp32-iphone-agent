import Foundation

/// The phone's input method as Chinese typing found it, kept for the run (`shared`, reset when a run starts).
/// Chinese typing failed on phones whose active input method was not the system Pinyin one (Zhuyin, Wubi or stroke, a third-party keyboard;
/// Pinyin's 9-key layout composes the board's letters as full pinyin, like QWERTY). The board is a hardware
/// keyboard: iOS gives its keys to the active system input source (a third-party keyboard never gets them, so they
/// stay plain letters; Zhuyin and Wubi read them as their own key codes), and ctrl+space steps through the
/// keyboards. A typing that could not reach Pinyin clears what it typed and says so; the next Chinese `type` tries
/// again (2026-11-25: one misread used to block Chinese for the whole run, and every later open failed).
@MainActor final class InputSource {
    static let shared = InputSource()
    enum State: Equatable {
        case unknown
        case pinyin  // a typing read back right: the weak sign (other characters) is not taken as another method
        case unreachable(HanTyper.Foreign)  // ctrl+space went round without Pinyin
    }
    var state = State.unknown
    /// The user was told this run (one notice).
    var noticed = false
    /// No on-screen keyboard was seen in this run even on a second look (the board types as a hardware keyboard,
    /// iOS then hides it): later types read once, not twice with a wait between (~2 s per type, 2026-11-29).
    var noKeyboard = false

    func reset() { (state, noticed, noKeyboard) = (.unknown, false, false) }
}

extension HanTyper {
    /// What a pinyin typing turned into when the active input method is not system Pinyin.
    enum Foreign: String, Equatable {
        case letters  // English, a third-party keyboard: the letters stay letters
        case zhuyin   // the Zhuyin layout: the keys are ㄅㄆㄇ… symbols
        case digits   // a layout that turns the keys into digits
        case shapes   // Wubi / stroke: other characters, none of them the text's or one with its pinyin
    }

    /// Zhuyin symbols and their tone marks.
    static func zhuyinCount(_ s: String) -> Int {
        s.unicodeScalars.filter { (0x3105...0x312f).contains($0.value) || (0x31a0...0x31bf).contains($0.value) || "ˊˇˋ˙".unicodeScalars.contains($0) }.count
    }

    /// What the model is told when ctrl+space did not reach Pinyin.
    static func noPinyinNote(_ kind: Foreign, text: String) -> String {
        let shown: String
        switch kind {
        case .letters: shown = "the letters stayed letters (an English or third-party keyboard)"
        case .zhuyin: shown = "the keys came out as Zhuyin symbols"
        case .digits: shown = "the keys came out as digits"
        case .shapes: shown = "the keys came out as other characters (a Wubi or stroke keyboard)"
        }
        return "the iPhone's keyboard is not the system Chinese Pinyin one: \(shown), and ctrl+space did not reach Pinyin"
            + " (what was typed is cleared). Do not send; the user was asked to switch to the system Pinyin keyboard (Settings > General > Keyboard > Keyboards > Chinese, Simplified > Pinyin – QWERTY)."
            + " English still types; not typed: \"\(text)\""
    }
}
