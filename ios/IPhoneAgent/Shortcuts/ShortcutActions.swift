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

    /// Shown by the next action (Show Content, a notification): the answer first, the status under it.
    var displayRepresentation: DisplayRepresentation {
        let state = ShortcutOutcome.Status.caseDisplayRepresentations[status]?.title ?? "\(status.rawValue)"
        return answer.isEmpty ? DisplayRepresentation(title: state) : DisplayRepresentation(title: "\(answer)", subtitle: state)
    }
}

/// Runs a saved intent and waits for it: its answer and status go on to the next action.
struct RunIntentForResultIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Run Intent and Get Result"
    static let description = IntentDescription(
        "Runs one of your saved intents and gives back its answer and whether it was done, failed or needs you. Shortcuts waits about 20 seconds: a longer run comes back as Still Running, and Get Run Result can wait for it again. Screen Mirroring must be on.")

    @Parameter(title: "Intent") var intent: SavedIntentEntity
    /// Fills the intent's [blanks] in turn, one line each; an intent without blanks gets it as an extra line.
    @Parameter(title: "Input", inputOptions: String.IntentInputOptions(multiline: true)) var input: String?

    init() {}

    static var parameterSummary: some ParameterSummary {
        Summary("Run \(\.$intent) with \(\.$input)")
    }

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<RunResultEntity> {
        var shown: Progress?  // Shortcuts shows it while the run goes
        if #available(iOS 17, *) { shown = progress }
        let out = await AppModel.shared.runForShortcut(intent.id, input: input, progress: shown)
        return .result(value: RunResultEntity(out))
    }
}

@available(iOS 17, *)
extension RunIntentForResultIntent: ProgressReportingIntent {}

/// Reads a run's result later: the newest run, or the one with this ID (from Run Intent and Get Result).
struct GetRunResultIntent: AppIntent {
    static let title: LocalizedStringResource = "Get Run Result"
    static let description = IntentDescription("Gives back the answer and status of the newest run, or of the run with this ID. With Wait Until It Ends, a run still going is waited for up to about 20 seconds; repeat it for a longer run.")

    @Parameter(title: "Run ID") var run: String?
    /// A run still going: wait for it (as long as Shortcuts lets an action run), so a Repeat can wait for a long one.
    @Parameter(title: "Wait Until It Ends", default: false) var wait: Bool

    init() {}

    static var parameterSummary: some ParameterSummary { Summary("Get the result of \(\.$run)") { \.$wait } }

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<RunResultEntity> {
        let id = run?.trimmingCharacters(in: .whitespacesAndNewlines)
        if wait, let current = AppModel.shared.shortcutResult(id?.isEmpty == false ? id : nil), current.status == .running {
            await AppModel.shared.waitForShortcut(current.run)
        }
        let none = ShortcutOutcome(status: .notStarted, answer: String(localized: "That run isn't on this iPhone any more."))
        return .result(value: RunResultEntity(AppModel.shared.shortcutResult(id?.isEmpty == false ? id : nil) ?? none))
    }
}

/// Shortcuts can lose a selected AppEntity before invoking its query. Store the UUID directly
/// for automations so a rename or a duplicate title can never change the target.
struct SavedIntentOptions: DynamicOptionsProvider {
    func results() async throws -> IntentItemCollection<String> {
        Self.options(for: SharedState.load()?.intents ?? [])
    }

    static func options(for intents: [AgentSnapshot.Item]) -> IntentItemCollection<String> {
        let items = intents.filter { $0.ready != false }.map { item in
            IntentItem(item.id.uuidString, title: "\(item.name)", image: .init(systemName: item.symbol))
        }
        return IntentItemCollection(sections: [.init(items: items)])
    }
}

struct RunSavedAutomationIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Run a Saved Intent in an Automation"
    static let description = IntentDescription("Choose a saved intent here if Shortcuts keeps asking which one to run.")

    @Parameter(title: "Intent", optionsProvider: SavedIntentOptions()) var intent: String

    static var parameterSummary: some ParameterSummary { Summary("Run \(\.$intent)") }

    struct Failure: LocalizedError {
        let errorDescription: String?
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        let model = AppModel.shared
        guard let saved = model.intents.item(UUID(uuidString: intent)) else {
            throw Failure(errorDescription: String(localized: "That intent isn't on this iPhone any more."))
        }
        guard !saved.unfilled, saved.builtin == nil else {
            throw Failure(errorDescription: String(localized: "Choose a saved intent that can run without input."))
        }
        // An automation must never steer a different task that happens to be running.
        guard !model.agent.running, !model.startingAgent else {
            throw Failure(errorDescription: String(localized: "Already running: \(model.agent.task)"))
        }
        let line = await model.runFromIntent(saved.prompt, intent: saved)
        guard model.agent.running else { throw Failure(errorDescription: line) }
        return .result()
    }
}
