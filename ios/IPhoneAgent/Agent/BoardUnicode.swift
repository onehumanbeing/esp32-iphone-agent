import Foundation

/// Text through the board's USB HID Unicode report (firmware `utype`, hardware/hid_bridge/unicode_hid.h): each
/// character goes into the field as itself, past the keyboard layout and the IME, with no clipboard (#279). Only a
/// board whose status has `"uni":1` can (default image, USB input mode), and only while Settings › Board › Input ›
/// Type any language directly is on: off by default (Henry 2026-12-09), so Chinese and accented text keep their usual way
/// until it has been tried on more phones. Nothing is read back: the model looks at the field (typedUnsure).
enum BoardUnicode {
    static let enabledKey = "boardUnicode"
    static var enabled: Bool { UserDefaults.standard.bool(forKey: enabledKey) }

    /// Text the board's keys cannot type as it is: kana, Han, accents, emoji. ASCII keeps its usual way.
    static func wants(_ text: String) -> Bool { text.unicodeScalars.contains { !$0.isASCII } }

    /// UTF-16 units in one `utype`: the firmware's limit, about a second at 10 ms a unit.
    static let chunk = 100

    /// A line break or a tab would be a key here (Enter may send a message, past the send guard): such a text keeps
    /// the usual way, which never presses one.
    static func oneLine(_ text: String) -> Bool { !text.contains { $0.isNewline || $0 == "\t" } }

    /// The board commands for text: `utype` pieces of up to `chunk` units that never split a character (grapheme).
    /// Control characters are dropped, as the board's keys drop them.
    static func commands(_ text: String) -> [String] {
        var out: [String] = []
        var piece = "", units = 0
        func flush() {
            if !piece.isEmpty { out.append("utype \(piece)") }
            piece = ""
            units = 0
        }
        for ch in text {
            if ch.unicodeScalars.allSatisfy({ $0.value < 0x20 || (0x7F...0x9F).contains($0.value) }) { continue }
            let n = ch.utf16.count
            if units + n > chunk { flush() }
            piece.append(ch)
            units += n
        }
        flush()
        return out
    }

    /// A command that failed, after `sent` went through.
    struct Failure: Error {
        let sent: Int
        let error: Error
        /// Surely nothing typed: the first command was refused before the board sent a report (no Unicode report,
        /// Bluetooth input, a bad character) or never written. Another way may type the text then. No reply, a lost
        /// link or `err typed N of M` (even N = 0: a report may have gone out) may have typed some: typing it again
        /// would double it.
        var typedNothing: Bool { sent == 0 && Self.refusedBeforeTyping(error) }

        static func refusedBeforeTyping(_ error: Error) -> Bool {
            guard let e = error as? DeviceError else { return false }  // BoardTimeout and the like: it may have typed
            if e.message == "board not connected" { return true }  // BoardCommands.send refused before writing
            // a board err other than a stop while sending; disconnected or link lost: did it arrive?
            return e.message.hasPrefix("err ") && !e.message.hasPrefix("err typed ")
        }
    }

    /// The model's note when typing stopped part way: some of it may be in the field.
    static func stoppedNote(_ why: String) -> String {
        "typing stopped (\(why)); part of it may be in the field: look at the field and type only what is missing, never all of it again"
    }

    /// Sends them in order; a failure carries how many went through.
    static func type(_ text: String, device: HIDDevice) async throws {
        var sent = 0
        for command in commands(text) {
            do { _ = try await device.send(command) } catch { throw Failure(sent: sent, error: error) }
            sent += 1
        }
    }
}

extension AgentLoop {
    /// A `type` of non-ASCII text through the board's Unicode report (BoardUnicode): no keyboard switch, no
    /// clipboard, 0.1-0.2 s for 5-9 characters (iPhone Air, iOS 27, 2026-12-09). nil when the switch is off, the
    /// board has no `uni`, or the text is ASCII or more than one line: the usual ways go on. Not read back, so the
    /// model checks the field.
    func typeWithBoardUnicode(_ text: String) async throws -> (field: String, value: String)? {
        guard BoardUnicode.enabled, BoardUnicode.wants(text), BoardUnicode.oneLine(text), boardUnicode?() == true,
              let phone else { return nil }
        let started = Date()
        do {
            try await BoardUnicode.type(text, device: phone.device)
        } catch let failure as BoardUnicode.Failure where failure.typedNothing {
            DebugLog.write("board unicode: not typed (\(failure.error.localizedDescription)); the usual way")
            return nil
        } catch let failure as BoardUnicode.Failure {
            // part of it may be in the field: never typed again another way, the model looks. All of it unsure, so
            // the send guard holds the next Enter once
            let why = failure.error.localizedDescription
            DebugLog.write("board unicode: stopped after \(failure.sent) commands, maybe partly typed (\(why))")
            sendGuard.typed(text, missing: "", at: steps.count + 1)
            return ("result", BoardUnicode.stoppedNote(why))
        }
        DebugLog.write(String(format: "board unicode: typed %d chars in %.2f s", text.count, Date().timeIntervalSince(started)))
        sendGuard.typed(text, missing: nil, at: steps.count + 1)
        return ("result", Self.typedUnsure)
    }
}
