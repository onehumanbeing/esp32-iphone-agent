import Foundation

/// A Latin `type` whose spaces did not land (SpaceCheck): typed once more, then the run waits for the user to turn
/// Full Keyboard Access off. Never pasted (no copy and paste across apps).
extension AgentLoop {
    /// What the help card says (also the fail reason when the user does not go on).
    static var spacesHelp: String {
        String(localized: "The iPhone drops every space the board types. Tap Take Over, turn off Settings > Accessibility > Keyboards > Full Keyboard Access, then tap Continue.")
    }

    /// The screen before a `type` that SpaceCheck applies to (nil: nothing to check, no live screen).
    func beforeSpaces(_ text: String) -> Data? {
        guard SpaceCheck.applies(text), let screen, screen.live else { return nil }
        return screen.frame
    }

    /// After a Latin `type` that went in whole: nil when its spaces are on screen (or brought back by one retype, or
    /// by the retype after the user turned the setting off). Still missing: the run ends (BlindError) with the cause.
    func spacesChecked(_ text: String, before: Data) async throws -> (field: String, value: String)? {
        guard let phone, await spacesMissing(text, before: before) else { return nil }
        if typeStats.spacesEaten == 0 {  // once a run: a phone that ate them after a retype eats them again
            DebugLog.write("type: the letters are on screen but not the spaces; clearing and typing it once more")
            _ = try await phone.clearField()
            if try await phone.typeStop(text) == nil, !(await spacesMissing(text, before: before)) {
                DebugLog.write("type: typed again, the spaces are there now")
                typeStats.spacesRetyped += 1
                return nil
            }
        }
        typeStats.spacesEaten += 1
        // the field keeps what landed (the words without their spaces) while the user is asked: cleared, the user's
        // text was gone from it (reproduced on our test iPhone X)
        DebugLog.write("type: the spaces are still missing after typing again: Full Keyboard Access is most likely on; asking the user, the letters stay")
        let reason = Self.spacesHelp
        record(nil, ["action": .str("help"), "reason": .str(SpaceCheck.reasonNote), "message": .str(reason)])
        let (choice, automatic) = await chooseHelp(reason)
        try Task.checkCancellation()
        guard choice == .resume else {
            record(nil, ["action": .str("stopped"), "by": .str(automatic ? "policy" : "user")])
            throw BlindError(reason: reason)
        }
        await screen?.settled()
        // the user may have put the spaces in while taking over: then nothing is typed again
        if await spacesShown(text) {
            DebugLog.write("type: the text is on screen with its spaces after the user went on")
            return nil
        }
        _ = try await phone.clearField()
        if try await phone.typeStop(text) == nil, !(await spacesMissing(text, before: before)) {
            DebugLog.write("type: typed again after the user went on, the spaces are there now")
            return nil
        }
        throw BlindError(reason: reason)  // the field keeps this last typing, never left empty
    }

    private func spacesShown(_ text: String) async -> Bool {
        _ = await settle()
        guard let frame = screen?.frame, let image = Vision.image(frame) else { return false }
        return SpaceCheck.shown(text, in: await UITreeOCR.lines(image, languages: UITreeOCR.languages(for: text)).map(\.text))
    }

    private func spacesMissing(_ text: String, before: Data) async -> Bool {
        _ = await settle()
        guard let after = screen?.frame else { return false }
        let languages = UITreeOCR.languages(for: text)
        guard let now = Vision.image(after) else { return false }
        let afterLines = await UITreeOCR.lines(now, languages: languages).map(\.text)
        guard SpaceCheck.eaten(text, after: afterLines, before: []) else { return false }
        guard let was = Vision.image(before) else { return true }
        return SpaceCheck.eaten(text, after: afterLines, before: await UITreeOCR.lines(was, languages: languages).map(\.text))
    }
}
