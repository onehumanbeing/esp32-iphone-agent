import SwiftUI

/// An intent written in the chat, to check before it runs. The name and every step are edited in place (or by
/// saying so in the chat: a new card comes back); the bookmark keeps it under Intents; one button runs it. When
/// something is missing for a run, that button says what and opens the page that fixes it.
struct IntentCard: View {
    @ObservedObject var app: AppModel
    @ObservedObject var agent: AgentLoop
    @ObservedObject var intents: IntentStore
    let note: ChatNote
    /// Its last run in this chat: shown in the card, in place of a second card under it.
    var turn: ChatTurn?
    var newest = false
    var delete: (Run) -> Void = { _ in }
    @State private var draft: IntentDraft

    init(app: AppModel, agent: AgentLoop, intents: IntentStore, note: ChatNote, turn: ChatTurn? = nil, newest: Bool = false,
         delete: @escaping (Run) -> Void = { _ in }) {
        (self.turn, self.newest, self.delete) = (turn, newest, delete)
        self.app = app
        self.agent = agent
        self.intents = intents
        self.note = note
        _draft = State(initialValue: note.draft ?? IntentDraft(name: "", prompt: "", steps: []))
    }

    private var saved: SavedTask? { intents.item(draft.saved) }

    var body: some View {
        VStack(alignment: .leading, spacing: Space.m) {
            HStack(spacing: Space.m) {
                SettingsIcon(symbol: draft.icon ?? "bolt.fill", color: IntentTint.color(draft.color))
                TextField("Name", text: $draft.name).font(.headline).submitLabel(.done)
                Button(action: toggleSaved) {
                    HStack(spacing: 4) {  // with its word: a bare bookmark did not say Save
                        Image(systemName: saved == nil ? "bookmark" : "bookmark.fill")
                        Text(saved == nil ? "Save" : "Saved")
                    }
                    .font(.footnote.weight(.semibold))
                    .padding(.horizontal, 12).frame(height: 34)
                    .background(Capsule().fill(Color.accentColor.opacity(0.12)))
                }
                .buttonStyle(.borderless)
                .accessibilityLabel(saved == nil ? Text("Save intent") : Text("Remove from Intents"))
                .accessibilityIdentifier("intent-card-save")
            }
            if !draft.steps.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(draft.steps.indices, id: \.self) { i in
                    if i > 0 { Divider() }
                    HStack(alignment: .firstTextBaseline, spacing: Space.s) {
                        Text(verbatim: "\(i + 1)").font(.subheadline.monospacedDigit()).foregroundStyle(.secondary).frame(width: 16)
                        TextField("Step", text: step(i), axis: .vertical).font(.subheadline).lineLimit(1...4)
                    }
                    .padding(.vertical, Space.s)
                }
            }
            .padding(.horizontal, Space.m)
            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(Color.secondary.opacity(0.4), style: StrokeStyle(lineWidth: 1, dash: [4, 3])))
            .accessibilityIdentifier("intent-card-steps")
            }
            HStack(spacing: 5) {  // not a Label: in a list its icon gets a column of its own, a wide gap
                Image(systemName: "clock")
                Text(verbatim: meta)
            }
            .font(.caption).foregroundStyle(.secondary)
            if let turn, !(agent.running && turn.run == app.runID) {
                Divider()
                RunTurnCard(app: app, turn: turn, newest: newest, delete: delete,
                            again: { app.launch(draft.prompt, intent: saved, plan: draft.plan, words: app.threads.current.said) },
                            live: .init(app: app, turn: turn, newest: newest))  // not .equatable(): `again` follows the card's draft
            } else { action }
        }
        .chatCard()
        .onValueChange(of: draft) { old, new in
            var changed = note
            changed.draft = new
            app.threads.update(changed)
            if var kept = intents.item(new.saved), kept.name != new.name { kept.name = new.name; intents.upsert(kept) }
            // steps edited on a kept card: its ▶ under Intents starts from them too, as when it was kept
            if let kept = intents.item(new.saved), new.plan != old.plan { app.planCache.save(new.plan, for: kept, run: "") }
        }
    }

    private func step(_ i: Int) -> Binding<String> {
        Binding(get: { i < draft.steps.count ? draft.steps[i] : "" }, set: { if i < draft.steps.count { draft.steps[i] = $0 } })
    }

    /// One grey line: how long, whether it changes anything, and that the app steps aside.
    private var meta: String {
        var parts: [String] = []
        if let minutes = draft.minutes, minutes > 0 { parts.append(String(localized: "About \(minutes) min")) }
        if draft.readOnly == true { parts.append(String(localized: "read only")) }
        if app.settings.provider == .handsyTrial && !Trial.shared.keyed { parts.append(String(localized: "free line: up to 60 min")) }
        parts.append(String(localized: "I leave this app while I work"))
        return parts.joined(separator: " · ")
    }

    @ViewBuilder private var action: some View {
        if agent.running || app.startingAgent {
            Button {} label: { Label("Run", systemImage: "play.fill") }.buttonStyle(CardButton()).disabled(true)
        } else if let blocker = app.blocker {
            Button { app.setupPage = blocker.page } label: { Label(blocker.text, systemImage: "exclamationmark.circle") }
                .buttonStyle(CardButton(tint: Palette.warning, tinted: true))
                .accessibilityIdentifier("intent-card-blocked")
        } else {
            Button { app.launch(draft.prompt, intent: saved, plan: draft.plan, words: app.threads.current.said) } label: { Label("Run", systemImage: "play.fill") }
                .buttonStyle(CardButton())
                .accessibilityIdentifier("intent-card-run")
        }
    }

    private func toggleSaved() {
        Haptics.tick()
        if let saved {
            intents.delete(saved.id)
            draft.saved = nil
        } else {
            let task = SavedTask(name: draft.name.isEmpty ? String(draft.prompt.prefix(30)) : draft.name, prompt: draft.prompt,
                                 icon: draft.icon, color: draft.color)
            intents.upsert(task)
            app.planCache.save(draft.plan, for: task, run: "")  // its ▶ starts from these steps too
            draft.saved = task.id
        }
    }
}
