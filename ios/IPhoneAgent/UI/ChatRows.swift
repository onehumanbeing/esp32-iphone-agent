import SwiftUI

/// What the user said (trailing), what the planner said (leading, with answers to tap under a question), or why it
/// gave no answer (with the way on: run the words as they are).
struct ChatBubble: View {
    let note: ChatNote
    let live: Bool  // the newest line: its answers can still be tapped
    let pick: (String, Bool) -> Void
    let runAsIs: () -> Void

    var body: some View {
        HStack {
            if note.role == .user { Spacer(minLength: 48) }
            VStack(alignment: .leading, spacing: Space.s) {
                if note.role == .error {
                    Label { Text(verbatim: note.text) } icon: { Image(systemName: "exclamationmark.circle") }
                        .foregroundStyle(Palette.warning)
                    if live { option(Text("Run it as it is"), action: runAsIs) }
                } else {
                    if let image = ChatImages.data(note.image).flatMap({ UIImage(data: $0) }) {
                        Image(uiImage: image).resizable().scaledToFit().frame(maxWidth: 180, maxHeight: 220)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                    Text(verbatim: note.text)
                }
                if note.role == .assistant, live, let options = note.options, !options.isEmpty {
                    ForEach(options, id: \.self) { o in option(Text(verbatim: o)) { pick(o, false) } }
                    option(Text("Just run it")) { pick(String(localized: "Just run it, decide for me"), true) }
                }
            }
            .font(.body)
            .padding(.horizontal, Space.m + 2).padding(.vertical, Space.s + 2)
            .background(note.role == .user ? Color.accentColor.opacity(0.18) : Color(uiColor: .tertiarySystemFill),
                        in: RoundedRectangle(cornerRadius: 20, style: .continuous))
            if note.role != .user { Spacer(minLength: 32) }
        }
        .padding(.horizontal, Space.l)
    }

    private func option(_ title: Text, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            title.font(.subheadline).foregroundStyle(.primary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, Space.m).padding(.vertical, Space.s + 2)
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(Color.secondary.opacity(0.5), style: StrokeStyle(lineWidth: 1, dash: [4, 3])))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

struct ThinkingRow: View {
    var text: LocalizedStringKey = "Writing the plan"
    var body: some View {
        HStack(spacing: Space.s) {
            ProgressView().controlSize(.small)
            Text(text).font(.subheadline).foregroundStyle(.secondary)
            Spacer()
        }
        .padding(.horizontal, Space.xl)
    }
}

/// A finished run in the chat: its screen and how it ended (what it found is the agent's message under it, RunReply);
/// a tap opens its replay. One button: the replay (or going on, for
/// the newest run when it stopped before done).
struct RunTurnCard: View, Equatable {
    /// Not observed: the chat redraws on every change to the app model (about 1.5 a second), and every card redrawing
    /// with it held the main thread (2026-12-08). What the card shows of the app comes in `live`; the card redraws
    /// only when that or its turn changes (`.equatable()` where it is used).
    let app: AppModel
    let turn: ChatTurn
    let newest: Bool
    var delete: (Run) -> Void = { _ in }
    /// Inside the intent card it came from (one card, not two): no title, no card of its own, and
    /// the card's Run beside its button.
    var again: (() -> Void)?
    var live: Live

    /// The app's state the card shows, taken by whoever draws it.
    struct Live: Equatable {
        var resumable: Bool, canStart: Bool, hasRun: Bool, outcome: Outcome?, deletable: Bool
        @MainActor init(app: AppModel, turn: ChatTurn, newest: Bool) {
            let run = app.runs.run(turn.run)
            let ended: Outcome = ["done"].contains(turn.outcome) ? .done : ["fail", "failed", "error"].contains(turn.outcome) ? .failed : .stopped
            resumable = newest && turn.run == app.runID && app.canResume && ended != .done
            canStart = !(app.agent.running || app.startingAgent || app.blocker != nil)
            hasRun = run != nil
            outcome = run?.outcome
            deletable = run.map(app.canDeleteRun) ?? false
        }
    }

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.turn == b.turn && a.newest == b.newest && a.live == b.live && (a.again == nil) == (b.again == nil)
    }

    private var outcome: Outcome {
        switch turn.outcome { case "done": return .done; case "fail", "failed", "error": return .failed; default: return .stopped }
    }

    var body: some View {
        let run = app.runs.run(turn.run)
        let resumable = live.resumable
        VStack(alignment: .leading, spacing: Space.m) {
            // the run's line opens its replay (no Replay button beside Run Again)
            Button { app.openReview(run: turn.run) } label: {
            HStack(alignment: .top, spacing: Space.m) {
                // the run's last screen when it kept one; an empty phone said nothing
                if let cover = run?.cover, FileManager.default.fileExists(atPath: cover.path) {
                    Thumb(url: cover).frame(width: 40, height: 86)
                }
                VStack(alignment: .leading, spacing: 4) {
                    if again == nil { Text(verbatim: turn.title ?? turn.ask).font(.subheadline.weight(.semibold)).lineLimit(2) }
                    OutcomeLabel(outcome: run?.outcome ?? outcome).font(.footnote.weight(.medium))
                    Text(verbatim: [turn.stats, turn.date.formatted(.relative(presentation: .named))].compactMap { $0 }
                        .joined(separator: " · "))
                        .font(.caption).foregroundStyle(.secondary).monospacedDigit().lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
                if run != nil { Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary) }
            }
            .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .allowsHitTesting(run != nil)
            .accessibilityIdentifier("run-card-open")
            if resumable || again != nil {
                HStack(spacing: Space.s) {
                    // only the run kept in memory goes on (resumeRun goes on with that one, whichever card is tapped)
                    if resumable {
                        Button { Task { await app.resumeRun() } } label: { Label("Continue", systemImage: "play.fill") }
                            .buttonStyle(CardButton(compact: true))
                    }
                    if let again {
                        Button(action: again) { Label("Run Again", systemImage: "play.fill") }
                            .buttonStyle(CardButton(tinted: true, compact: true))
                            .disabled(!live.canStart)
                    }
                    Spacer(minLength: 0)
                }
            }
        }
        .modifier(OwnCard(on: again == nil))
        .contextMenu {
            if let run {
                Button { app.openReview(run: turn.run) } label: { Label("Replay", systemImage: "arrow.counterclockwise") }
                if live.deletable {
                    Button("Delete run", systemImage: "trash", role: .destructive) { delete(run) }
                }
            }
        }
        .handsyRunAnnotation(turn.run)  // Siri: "replay this one"
    }
}

/// The run that is going: its screen, the step it is on. Stop is the field's round button.
struct LiveRunCard: View {
    @ObservedObject var app: AppModel
    @ObservedObject var agent: AgentLoop
    let feed: TaskScreen
    let card: RunCardSnapshot

    var body: some View {
        HStack(alignment: .top, spacing: Space.m) {
            RunThumbnail(feed: feed, card: card)
                .frame(width: 52, height: 112)
                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            VStack(alignment: .leading, spacing: Space.s) {
                Text(verbatim: card.task).font(.headline).lineLimit(2)
                if let last = card.lastStep {
                    Label { Text(verbatim: StepText.line(last)).lineLimit(3) } icon: {
                        Image(systemName: StepText.symbol(last["action"]?.str))
                    }
                    .font(.subheadline).foregroundStyle(Color.accentColor)
                } else {
                    Text("Starting…").font(.subheadline).foregroundStyle(.secondary)
                }
                ProgressView(value: Double(min(card.moveCount, agent.stepLimit)), total: Double(agent.stepLimit))
                Group {
                    if agent.notebook.items.isEmpty { Text("Step \(card.moveCount)") }
                    else { Text("Step \(card.moveCount) · \(agent.notebook.items.count) items listed") }
                }
                .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            }
        }
        .chatCard()
        .handsyRunAnnotation(app.runID)
    }
}

/// The run card's screen: the live frame while a run goes. Its own view, so each new frame re-renders only this
/// thumbnail, and decodes nothing while the app is in the background.
struct RunThumbnail: View {
    @ObservedObject var feed: TaskScreen
    let card: RunCardSnapshot
    @Environment(\.scenePhase) private var phase

    var body: some View {
        if phase != .background, let img = (feed.frame ?? card.frame).flatMap({ UIImage(data: $0) }) {
            Image(uiImage: img).resizable().scaledToFit()
        } else {
            Color(uiColor: .tertiarySystemFill)
        }
    }
}

/// A card's one button: filled for the step forward (Run, Continue), tinted for looking back (Replay).
struct CardButton: ButtonStyle {
    var tint: Color = .accentColor
    var tinted = false
    var compact = false  // under a finished run: as wide as its words
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(compact ? .footnote.weight(.semibold) : .subheadline.weight(.semibold))
            .padding(.horizontal, compact ? 14 : 0)
            .frame(maxWidth: compact ? nil : .infinity, minHeight: compact ? 34 : 42)
            .foregroundStyle(!enabled ? Color.secondary : tinted ? tint : Color.white)
            .background(RoundedRectangle(cornerRadius: 13, style: .continuous)
                .fill(!enabled ? Color(uiColor: .tertiarySystemFill) : tinted ? tint.opacity(0.14) : tint))
            .opacity(configuration.isPressed ? 0.8 : 1)
    }
}

/// A run card standing alone is a card; inside an intent card it is that card's lower half.
private struct OwnCard: ViewModifier {
    let on: Bool
    func body(content: Content) -> some View {
        if on { content.chatCard() } else { content }
    }
}

extension View {
    func chatCard() -> some View {
        padding(Space.m + 2)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
            .padding(.horizontal, Space.l)
    }
}

/// A run's result from its card: the folder (or the one file's folder) in a sheet of its own.
struct ResultSheet: View {
    @ObservedObject var app: AppModel
    let url: URL
    @Environment(\.dismiss) private var dismiss

    private var folder: URL {
        var isFolder: ObjCBool = false
        FileManager.default.fileExists(atPath: url.path, isDirectory: &isFolder)
        return isFolder.boolValue ? url : url.deletingLastPathComponent()
    }

    var body: some View {
        NavigationStack {
            LocalFilesView(app: app, directory: folder, showsOrigin: false)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
        }
    }
}
