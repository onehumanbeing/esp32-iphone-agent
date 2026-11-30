import Foundation

/// `clear`: empties the focused text field from the keyboard. cmd+a then backspace does not always select, so
/// the cursor goes to the end (cmd+down, cmd+right) and words are deleted (option+backspace) in bursts, each
/// read back, until the screen's text stops changing. Bounded; a first burst that changes nothing means no
/// text was deleted (no field focused, or it was empty).
@MainActor struct FieldClearer {
    static let nothingDeleted = "nothing was deleted: no text field is focused, or it was already empty"
    /// Right after a type: the typed text went into no field (2026-11-30, DeepSeek in Notes cleared and retyped 5 times).
    static let typedNowhere = "nothing was deleted and the screen did not change: the text your last type sent is in no field (none had focus). Tap inside the field until a cursor blinks, then type; clearing and typing again will not help"

    var key: (String) async throws -> Void
    /// The screen's text once it settled; nil = no live screen (then two bursts go out unchecked).
    var read: () async -> [String]?
    /// The screen's text before the keys, read off the frame already shown while the first keys go out; nil = `read`
    /// it first. 2026-11-25: a clear took 14 s at the median, three settle-and-OCR reads one after another.
    var initial: (() async -> [String]?)? = nil
    static let burst = 12, rounds = 8

    /// nil = the field is empty; else a note for the model.
    func clear() async throws -> String? {
        try await key("cmd+down")
        try await key("cmd+right")
        let first = initial == nil ? await read() : nil
        guard var before = initial == nil ? first : await initial?() else {
            for _ in 0..<2 { try await deleteBurst() }
            return "deleted \(2 * Self.burst) words unchecked (no screen to read)"
        }
        for round in 0..<Self.rounds {
            try await deleteBurst()
            guard let now = await read() else {
                return "deleted \((round + 1) * Self.burst) words, then the screen could not be read; the field may not be empty"
            }
            if now == before {
                return round == 0 ? Self.nothingDeleted : nil
            }
            before = now
        }
        return "text was still being deleted after \(Self.rounds * Self.burst) words; clear again for the rest"
    }

    private func deleteBurst() async throws {
        for _ in 0..<Self.burst { try await key("alt+backspace") }
    }
}

extension Gestures {
    /// Fakes and phones without a screen: the keys go out unchecked.
    func clearField() async throws -> String? {
        try await FieldClearer(key: { [self] in try await key($0) }, read: { nil }).clear()
    }
}

extension Pointer {
    /// The focused field emptied (FieldClearer); nil when it is, else a note for the model.
    func clearField() async throws -> String? {
        func text(_ frame: Data?) async -> [String]? {
            guard let image = frame.flatMap(Vision.image) else { return nil }
            let top = image.height * 6 / 100  // the status bar's clock is no progress
            return await UITreeOCR.lines(image).filter { $0.box[1] > top }.map(\.text)
        }
        // the frame the agent last looked at is the field before the keys: read while the keys go out
        let shown = screen?.live == true ? screen?.frame : nil
        let before = shown.map { frame in Task { await text(frame) } }
        defer { before?.cancel() }
        var clearer = FieldClearer(key: { [self] in try await key($0) }, read: { [weak self] in
            guard let screen = self?.screen, screen.live else { return nil }
            await screen.settled(quiet: 0.3, least: 0.5, most: 2.0)
            return await text(screen.frame)
        })
        if let before { clearer.initial = { await before.value } }
        let note = try await clearer.clear()
        log("clear: \(note ?? "the field is empty")")
        return note
    }
}
