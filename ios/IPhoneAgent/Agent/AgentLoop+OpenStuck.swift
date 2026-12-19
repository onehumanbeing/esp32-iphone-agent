import Foundation

/// Opens that keep failing because the iPhone does not leave the app in front (Home and Spotlight do nothing there):
/// the icon on the Home Screen once, then the user is asked instead of the model skipping app after app and ending
/// with a done that did only part of the task.
extension AgentLoop {
    /// The home step's word when Home stayed in the app (Pointer.checkedHome), read by `effect`.
    nonisolated static let homeMissedWord = "missed"
    /// run_end `error` when the run stopped at the open-stuck ask.
    nonisolated static let openStuckCause = "open_stuck"
    /// Failed opens in a run (any apps, since the user last took over) before the run stops and asks.
    nonisolated static let openStuckAfter = 3
    /// Opens that failed on the iPhone side: not "not installed" (notFound, store), which is the app's own answer.
    nonisolated static let stuckOpens: Set<String> = [OpenResult.notOpened, .spotlightStayed, .notUp, .stuckInApp, .ownApp]
        .reduce(into: []) { $0.insert($1.rawValue) }

    nonisolated static var openStuckReason: String {
        String(localized: "The iPhone stays in the app in front: Home and Spotlight did not respond. Go to the Home Screen and tap Continue.")
    }

    /// Failed opens in `steps` from index `from` on (openStuckFrom: after the ask's Continue the count starts again).
    nonisolated static func failedOpens(_ steps: [JObject], from: Int = 0) -> Int {
        steps.dropFirst(from).filter { $0["action"]?.str == "open" && stuckOpens.contains($0["opened"]?.str ?? "") }.count
    }

    /// `result` of an open, with the fallbacks: Spotlight did not come up or Home stayed in the app, so its icon on
    /// the Home Screen if it is there; at the third failed open in a run (this one counted), Home by the
    /// AssistiveTouch menu and the icon once more, then the user is asked. Continue: the model goes on from the
    /// Home Screen. Stop (or no one to ask): the run ends as open_stuck, never as done.
    func openOrAsk(_ app: String, _ result: OpenResult) async throws -> OpenResult {
        guard Self.stuckOpens.contains(result.rawValue) else { return result }
        if [.notUp, .stuckInApp].contains(result), try await tapHomeIcon(app) { return .opened }
        guard Self.failedOpens(steps, from: openStuckFrom) + 1 >= Self.openStuckAfter, let phone else { return result }
        DebugLog.write("open \(app): \(Self.openStuckAfter) opens failed in this run; Home and its icon once more, then asking")
        try await phone.goHome(again: false)
        _ = await settle()
        if try await tapHomeIcon(app) { return .opened }
        let reason = Self.openStuckReason
        record(nil, ["action": .str("help"), "reason": .str(reason), "message": .str(reason)])
        let (choice, automatic) = await chooseHelp(reason)
        try Task.checkCancellation()
        switch choice {
        case .resume, .skip, .restart:  // restart (unattended): it is on the Home Screen already
            record(nil, ["action": .str(choice == .resume ? "takeover" : "skipped"),
                         "reason": .str("the user went on after opens kept failing: \(reason)")])
            openStuckFrom = steps.count + 1  // after this open's own step
            await screen?.settled()
            return result
        case .stop:
            record(nil, ["action": .str("stopped"), "by": .str(automatic ? "policy" : "user")])
            throw BlindError(reason: reason, cause: Self.openStuckCause)
        }
    }
}
