import AppIntents
import Foundation

/// Shortcuts actions with an output: a saved intent runs and hands its answer and status to the next action, so apps
/// with no Shortcuts actions of their own can sit in the middle of a shortcut.

extension ShortcutOutcome.Status: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Run Status"
    static let caseDisplayRepresentations: [Self: DisplayRepresentation] = [
        .done: "Done",
        .failed: "Failed",
        .needsYou: "Needs You",
        .stopped: "Stopped",
        .running: "Still Running",
        .notStarted: "Not Started",
    ]
}

/// One run's result, as the next action in a shortcut sees it.
struct RunResultEntity: TransientAppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Run Result"

    @Property(title: "Status") var status: ShortcutOutcome.Status
    @Property(title: "Answer") var answer: String
    @Property(title: "Task") var task: String
    @Property(title: "Run ID") var run: String
    @Property(title: "Steps") var steps: Int
    @Property(title: "Seconds") var seconds: Double

    init() {
        status = .notStarted
        answer = ""
        task = ""
        run = ""
        steps = 0
        seconds = 0
    }

    init(_ out: ShortcutOutcome) {
        self.init()
        status = out.status
        answer = out.answer
        task = out.task
        run = out.run
        steps = out.steps
        seconds = out.seconds
    }

    var displayRepresentation: DisplayRepresentation {
        let title = ShortcutOutcome.Status.caseDisplayRepresentations[status]?.title ?? "\(status.rawValue)"
        return DisplayRepresentation(title: title, subtitle: "\(answer)")
    }
}

/// Runs a saved intent and waits for it: its answer and status go on to the next action.
struct RunIntentForResultIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Run Intent and Get Result"
    static let description = IntentDescription(
        "Runs one of your saved intents and waits until it ends. Gives back its answer and whether it was done, failed or needs you. Screen Mirroring must be on.")

    @Parameter(title: "Intent") var intent: SavedIntentEntity
    /// Fills the intent's [blanks] in turn, one line each; an intent without blanks gets it as an extra line.
    @Parameter(title: "Input", inputOptions: String.IntentInputOptions(multiline: true)) var input: String?
    @Parameter(title: "Wait Up To (minutes)", default: 10) var minutes: Int

    init() {}

    static var parameterSummary: some ParameterSummary {
        Summary("Run \(\.$intent) with \(\.$input)") { \.$minutes }
    }

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<RunResultEntity> & ProvidesDialog {
        let out = await AppModel.shared.runForShortcut(intent.id, input: input, wait: Double(max(minutes, 1)) * 60)
        return .result(value: RunResultEntity(out), dialog: "\(ShortcutText.line(out))")
    }
}

/// Reads a run's result later: the newest run, or the one with this ID (from Run Intent and Get Result).
struct GetRunResultIntent: AppIntent {
    static let title: LocalizedStringResource = "Get Run Result"
    static let description = IntentDescription("Gives back the answer and status of the newest run, or of the run with this ID.")

    @Parameter(title: "Run ID") var run: String?

    init() {}

    static var parameterSummary: some ParameterSummary { Summary("Get the result of \(\.$run)") }

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<RunResultEntity> & ProvidesDialog {
        let id = run?.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let out = AppModel.shared.shortcutResult(id?.isEmpty == false ? id : nil) else {
            let none = ShortcutOutcome(status: .notStarted, answer: String(localized: "That run isn't on this iPhone any more."))
            return .result(value: RunResultEntity(none), dialog: "\(none.answer)")
        }
        return .result(value: RunResultEntity(out), dialog: "\(ShortcutText.line(out))")
    }
}

enum ShortcutText {
    /// What Shortcuts shows when the action runs on its own.
    static func line(_ out: ShortcutOutcome) -> String {
        switch out.status {
        case .done: return out.answer.isEmpty ? String(localized: "Done.") : out.answer
        case .failed: return String(localized: "Not finished: \(out.answer)")
        case .needsYou: return String(localized: "Needs you: \(out.answer)")
        case .stopped: return String(localized: "Stopped.")
        case .running: return String(localized: "Still running. Get Run Result can read it later.")
        case .notStarted: return out.answer
        }
    }
}
