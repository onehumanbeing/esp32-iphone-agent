import Foundation

/// The Manina keyboard's keys (ManinaKeyboard/), kept apart from its view so the app's tests can check them:
/// QWERTY, numbers with English punctuation, and Chinese (full-width) punctuation. Pinyin stays with the system
/// keyboard; this one is for the agent's text and quick everyday typing.
enum KeyboardKeys {
    enum Layer: Equatable { case letters, numbers, chinese }

    enum Key: Equatable {
        case char(String)
        case shift, delete, space, newline, globe
        case layer(Layer)  // the key that goes to this layer
    }

    static let letterRows = [["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"],
                             ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
                             ["z", "x", "c", "v", "b", "n", "m"]]
    static let numberRows = [["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
                             ["-", "/", ":", ";", "(", ")", "$", "&", "@", "\""],
                             [".", ",", "?", "!", "'"]]
    static let chineseRows = [["，", "。", "？", "！", "、", "：", "；", "“", "”", "…"],
                              ["（", "）", "《", "》", "【", "】", "‘", "’", "—", "·"],
                              ["￥", "～", "%", "#", "*", "+", "="]]

    /// The rows of a layer. `globe`: iOS asks for a next-keyboard key (needsInputModeSwitchKey; iPhones with a Home
    /// button, the iPad); on Face ID iPhones the system's own globe sits under the keyboard.
    static func rows(_ layer: Layer, shifted: Bool, globe: Bool) -> [[Key]] {
        let grid: [[String]]
        switch layer {
        case .letters: grid = letterRows.map { $0.map { shifted ? $0.uppercased() : $0 } }
        case .numbers: grid = numberRows
        case .chinese: grid = chineseRows
        }
        var rows = grid.map { $0.map(Key.char) }
        let left: Key
        switch layer {
        case .letters: left = .shift
        case .numbers: left = .layer(.chinese)
        case .chinese: left = .layer(.numbers)
        }
        rows[2] = [left] + rows[2] + [.delete]
        var bottom: [Key] = [.layer(layer == .letters ? .numbers : .letters)]
        if globe { bottom.append(.globe) }
        bottom += [.space, .char(layer == .letters ? "，" : "。"), .newline]
        return rows + [bottom]
    }

    /// What a key types, nil for keys that do something else.
    static func text(_ key: Key) -> String? {
        switch key {
        case .char(let s): return s
        case .space: return " "
        case .newline: return "\n"
        default: return nil
        }
    }

    /// The label on a key.
    static func label(_ key: Key, shifted: Bool) -> String {
        switch key {
        case .char(let s): return s
        case .shift: return shifted ? "⬆︎" : "⇧"
        case .delete: return "⌫"
        case .space: return Lang.zh ? "空格" : "space"
        case .newline: return Lang.zh ? "换行" : "return"
        case .globe: return "🌐"
        case .layer(.letters): return "ABC"
        case .layer(.numbers): return "123"
        case .layer(.chinese): return "，。"
        }
    }

    /// The keyboard's few words in the user's language: Chinese for a Chinese first language, else English.
    enum Lang {
        static var zh: Bool { Locale.preferredLanguages.first?.hasPrefix("zh") == true }
    }
}
