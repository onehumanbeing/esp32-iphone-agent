import Foundation

/// Shortcuts actions that wait for a run's result (ShortcutActions): start a saved intent, wait for it to end or to
/// need the user, and read it back.
extension AppModel {
    /// Starts the saved intent with the action's input and waits up to `wait` seconds for it to end.
    /// A question (help / confirm) ends the wait at once as needsYou: the run itself keeps waiting for the user.
    func runForShortcut(_ id: UUID, input: String?, wait: Double) async -> ShortcutOutcome {
        guard let saved = intents.item(id) else {
            return ShortcutOutcome(status: .notStarted, answer: String(localized: "That intent isn't on this iPhone any more."))
        }
        guard let task = ShortcutRun.fill(saved.prompt, input: input) else {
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
        DebugLog.write("shortcut: run \(id) started, waits up to \(Int(wait)) s")
        let deadline = Date().addingTimeInterval(wait)
        while (agent.running || startingAgent) && runID == id && help == nil && Date() < deadline {
            try? await Task.sleep(nanoseconds: 500_000_000)
        }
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
