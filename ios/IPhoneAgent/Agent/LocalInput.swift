import Foundation

/// A local input attempt stays visible for the immediately following inspection round so the actor checks
/// the destination field and cannot send a duplicate paste on a lost ACK or resumed run.
struct LocalInput: Equatable {
    enum State: Equatable { case copying, attempted, invalid }
    var state = State.invalid
    static let promptMarker = "\n\nLocal input: "
    static let systemRule = "In this app, type accepts original Unicode through a configured phone-only Shortcut. Send the whole field once as a JSON string, for example type \"你好 🌍\\nsecond line\"; JSON escapes preserve newlines, quotes, tabs and surrounding spaces. Do not convert it to pinyin, split it into lines, switch keyboards or add key cmd+v: the local input operation copies (local only, expiring automatically) and sends one paste itself. If setup or the copy fails, inspect the reported error and ask for help instead of silently falling back. After a paste, inspect the actual field before claiming success or repairing missing text. Leave any iOS paste permission to the user."

    static func needsClipboard(_ text: String) -> Bool {
        text.unicodeScalars.contains { !(0x20...0x7e).contains($0.value) }
    }

    /// Only restore a single-use paste guard when the most recent real step was an uninspected paste attempt.
    static func restored(from steps: [JObject]) -> LocalInput? {
        let ignored: Set<String> = ["plan", "timing", "resumed", "stopped", "hiccup", "reconnected", "stale_look", "help"]
        guard let last = steps.last(where: { !ignored.contains($0["action"]?.str ?? "") }) else { return nil }
        return (last["pasted"] != nil || last["action"]?.str == "local_paste_attempt")
            ? LocalInput(state: .attempted) : nil
    }

    var prompt: String {
        switch state {
        case .copying:
            return Self.promptMarker + "still copying; do not type or paste."
        case .attempted:
            return Self.promptMarker + "one paste was attempted for the previous type. Inspect the actual destination field, including any paste permission. A copy receipt or changed pixels does not prove insertion. Do not repeat cmd+v or retype the whole payload. If repair is needed, inspect the field first and explicitly type only the missing text."
        case .invalid:
            return Self.promptMarker + "no paste was sent. Inspect the reported error and destination before a new type. Do not paste old clipboard data or silently transliterate the payload."
        }
    }
}

extension AgentLoop {
    func markLocalPasteAttempt() {
        localInput = LocalInput(state: .attempted)
        record(nil, ["action": .str("local_paste_attempt"),
                     "reason": .str("One paste is about to be sent; its result needs inspection even if the acknowledgement is lost.")])
    }

    /// Deliberately separate the text result from a screen-change verdict.
    func typeLocally(_ text: String) async throws -> (field: String, value: String) {
        guard localInput?.state != .copying else {
            return ("typed", "nothing typed: another local copy is still running")
        }
        localInput = LocalInput(state: .invalid)
        guard let onUnicodeInput else {
            return ("typed", "nothing typed: local Unicode input is unavailable; no transliteration or paste was sent")
        }
        localInput?.state = .copying
        do {
            let result = try await onUnicodeInput(text)
            if localInput?.state != .attempted { localInput?.state = result.field == "pasted" ? .attempted : .invalid }
            return result
        } catch {
            if localInput?.state != .attempted { localInput?.state = .invalid }
            throw error
        }
    }
}
