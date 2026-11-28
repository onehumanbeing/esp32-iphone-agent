import Foundation

/// What a Shortcuts action gets back from a run: a status it can branch on and the answer it can pass on.
/// Pure logic; the waiting lives in AppModel+Shortcuts, the actions in ShortcutActions.
struct ShortcutOutcome: Equatable {
    enum Status: String, CaseIterable, Sendable { case done, failed, needsYou, stopped, running, notStarted }
    var status: Status
    /// The done step's answer; for anything else, why it ended or what it waits for.
    var answer: String
    var run: String = ""
    var task: String = ""
    var steps = 0
    var seconds: Double = 0
}

enum ShortcutRun {
    /// The saved intent's prompt with the action's input in it: each [blank] in turn takes the next line of the input;
    /// a prompt without blanks gets the input appended as its own line. nil = blanks left over (nothing to fill them).
    static func fill(_ prompt: String, input: String?) -> String? {
        let input = (input ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        var lines = input.isEmpty ? [] : input.components(separatedBy: .newlines).map {
            $0.trimmingCharacters(in: .whitespaces)
        }.filter { !$0.isEmpty }
        var out = prompt
        guard IntentStore.unfilled(prompt) else { return input.isEmpty ? prompt : prompt + "\n" + input }
        while let blank = firstBlank(in: out) {
            guard !lines.isEmpty else { return nil }
            // the last blank takes all that is left (a message may run over several lines)
            let last = firstBlank(in: out.replacingCharacters(in: blank, with: "")) == nil
            let text = last ? lines.joined(separator: "\n") : lines.removeFirst()
            if last { lines = [] }
            out.replaceSubrange(blank, with: text)
        }
        return out
    }

    private static func firstBlank(in text: String) -> Range<String.Index>? {
        IntentStore.blanks.compactMap { text.range(of: $0) }.min { $0.lowerBound < $1.lowerBound }
    }

    /// A finished (or still running) run as the action reports it.
    static func outcome(of run: Run, running: Bool, help: String?) -> ShortcutOutcome {
        let last = run.steps.last?.action
        var out = ShortcutOutcome(status: .running, answer: "", run: run.id, task: run.task,
                                  steps: run.steps.filter(\.isMove).count, seconds: run.duration ?? 0)
        if running {
            out.status = help == nil ? .running : .needsYou
            out.answer = help ?? ""
            return out
        }
        switch run.outcome(isActive: false) {
        case .done:
            out.status = .done
            out.answer = last?["answer"]?.str ?? last?["message"]?.str ?? ""
        case .stopped:
            out.status = .stopped
            out.answer = last?["reason"]?.str ?? ""
        default:
            out.status = .failed
            out.answer = last?["reason"]?.str ?? ""
        }
        return out
    }
}
