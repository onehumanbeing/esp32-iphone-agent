import Foundation

/// Shortcuts actions that wait for a run's result (ShortcutActions): start a saved intent, wait for it to end or to
/// need the user, and read it back.
extension AppModel {
    /// Shortcuts cancels an action after about 30 s (measured 29 s on the 13 Pro, 2026-11-28, with progress reported
    /// or not), and a cancelled action ends the whole shortcut: an action waits less than that and hands back Still
    /// Running. Counted from the start of perform: starting a run took 4-5 s (2026-11-28), and 25 s from the run's
    /// start was already cancelled at 24.7 s.
    nonisolated static let shortcutWait: Double = 20

    /// Waits until run `id` ends, needs the user, or `shortcutWait` has passed since `started` (the action's start).
    func waitForShortcut(_ id: String, since started: Date = Date(), progress: Progress? = nil) async {
        let deadline = started.addingTimeInterval(Self.shortcutWait)
        progress?.totalUnitCount = Int64(Self.shortcutWait)
        while (agent.running || startingAgent) && runID == id && help == nil && Date() < deadline {
            if Task.isCancelled {  // Shortcuts gave up on the action; the run goes on
                DebugLog.write(String(format: "shortcut: run \(id): the action was cancelled after %.0f s", Date().timeIntervalSince(started)))
                break
            }
            progress?.completedUnitCount = Int64(Date().timeIntervalSince(started))
            try? await Task.sleep(nanoseconds: 500_000_000)
        }
    }

    /// Starts the saved intent with the action's input and waits for it (`waitForShortcut`).
    /// A question (help / confirm) ends the wait at once as needsYou: the run itself keeps waiting for the user.
    func runForShortcut(_ id: UUID, input: String?, progress: Progress? = nil) async -> ShortcutOutcome {
        let began = Date()
        guard let saved = intents.item(id) else {
            return ShortcutOutcome(status: .notStarted, answer: String(localized: "That intent isn't on this iPhone any more."))
        }
        guard let task = ShortcutRun.fill(saved.prompt, input: input, any: saved.anyBlanks) else {
            return ShortcutOutcome(status: .notStarted, answer: String(localized: "Fill the parts in [brackets] with Input, one line each."),
                                   task: saved.prompt)
        }
        // a run already going: the result action must not add its words to someone else's task (Siri's steer)
        guard !agent.running, !startingAgent else {
            return ShortcutOutcome(status: .notStarted, answer: String(localized: "Already running: \(agent.task)"), task: task)
        }
        let line = await runFromIntent(task, intent: saved)
        guard agent.running else { return ShortcutOutcome(status: .notStarted, answer: line, task: task) }
        let id = runID
        DebugLog.write("shortcut: run \(id) started")
        await waitForShortcut(id, since: began, progress: progress)
        let out = shortcutResult(id) ?? ShortcutOutcome(status: .running, answer: "", run: id, task: task)
        DebugLog.write("shortcut: run \(id) \(out.status.rawValue)")
        return out
    }

    /// A run as the result action reports it; nil id = the newest run. nil = no such run.
    func shortcutResult(_ id: String?) -> ShortcutOutcome? {
        runs.reload()
        let run = id.flatMap { runs.run($0) } ?? (id == nil ? runs.runs.first { !$0.id.hasPrefix("rec-") } : nil)
        guard let run else { return nil }
        let active = run.id == runID && (startingAgent || agent.running)
        return ShortcutRun.outcome(of: run, running: active, help: active ? help : nil)
    }
}
