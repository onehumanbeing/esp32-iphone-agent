import SwiftUI

/// An intent: run it, its stats (last run, success rate, average time), its words, edit and delete.
struct IntentDetailView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var intents: IntentStore
    let id: UUID
    @Environment(\.dismiss) private var dismiss
    @State private var confirmDelete = false
    @State private var exporting = false
    @State private var draft: String?  // the instruction while it is being typed
    @FocusState private var typing: Bool
    @State private var selection: Any?  // a TextSelection (iOS 18); typed Any so the view builds on iOS 16
    @State private var checking = false  // Replan running after an edit
    @State private var proposal: Replan.Proposal?
    @State private var renaming: String?  // the name while the rename alert is open
    @State private var addingHint: String?  // the new hint while its alert is open
    @State private var filling = false  // the blanks sheet for one run (FillBlanksSheet)
    @State private var confirmUndoLearned = false  // the learned steps go only after a yes (2026-12-07)

    var body: some View {
        if let item = intents.item(id) {
            List {
                Section {
                    VStack(spacing: Space.m) {
                        Image(systemName: item.symbol)
                            .font(.system(size: 34, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(width: 72, height: 72)
                            .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(IntentTint.color(item.color)))
                        Button { renaming = item.name } label: {
                            HStack(alignment: .firstTextBaseline, spacing: Space.s) {
                                Text(verbatim: item.name).font(.title2.bold()).multilineTextAlignment(.center)
                                Image(systemName: "pencil").font(.body.weight(.semibold)).foregroundStyle(.secondary)
                            }
                        }
                        .buttonStyle(.plain)
                        .accessibilityHint(Text("Rename Intent"))
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                HeaderSection {
                    // Edited in place (Henry 2026-11-13): tap the words and type; the first [blank] is selected, so
                    // typing replaces it. Saved when the keyboard goes away or the page closes.
                    instructionField(item)
                        .focused($typing)
                        .onValueChange(of: typing) { _, on in on ? selectBlank(item) : savePrompt(item) }
                    // Follows the words ("Call …" turns it on) until switched by hand; on: always the call routine.
                    Toggle(isOn: Binding(get: { Calls.isCall(draft ?? item.prompt, kind: item.kind) },
                                         set: { on in var copy = item; copy.kind = on ? "call" : "task"; intents.upsert(copy) })) {
                        HStack(spacing: Space.s) { Text("Phone call"); BetaBadge() }
                    }
                } header: { Text("Instruction") } footer: {
                    if checking {
                        Label("Checking the steps against the new instruction…", systemImage: "sparkles")
                    } else {
                        // the rule said where it is used, and what this instruction will ask, as it is typed (2026-12-07)
                        VStack(alignment: .leading, spacing: Space.s) {
                            let names = IntentStore.blanks(in: draft ?? item.prompt, any: (draft != nil || item.typedBlanks == true) && !item.hasSteps).map(FillBlanksSheet.label)
                            if names.isEmpty {
                                Text("An instruction can be a template: what is in [ ] or 【】 is asked for each time it runs, e.g. “Call [who] at [time]”.")
                            } else {
                                Label { Text("Asked each time it runs: \(names.joined(separator: ", "))") }
                                    icon: { Image(systemName: "square.and.pencil") }
                            }
                            Text("Phone call: the agent dials, speaks with Live Speech and listens with Live Captions. On when the instruction starts with Call.")
                        }
                    }
                }
                // what it says, then how it does it, first (2026-12-07: the instruction was the fifth block); stats after
                ScriptSection(intents: intents, item: item)
                Section {
                    stat("Last run", item.runs.last.map { ($0.ok ? "✓ " : "✗ ") + $0.date.formatted(.relative(presentation: .named)) })
                    stat("Success rate", item.successRate.map { $0.formatted(.percent.precision(.fractionLength(0))) })
                    stat("Average time", item.averageSeconds?.durationText)
                    stat("Runs", item.runs.isEmpty ? nil : "\(item.runs.count)")
                    if let steps = item.steps, !steps.isEmpty {
                        stat("Recorded steps", "\(steps.count)")
                    }
                }
                IntentRunsSection(app: app, item: item)
                IntentPlanSection(cache: app.planCache, intents: intents, item: item)
                // Added here (2026-12-07): before, only Edit's sheet could add one, and Edit opened the same page as
                // Review Last Run, so it went
                HeaderSection {
                    ForEach(item.checklist, id: \.self) { h in
                        Label { Text(verbatim: h) } icon: { Image(systemName: "checkmark.circle").foregroundStyle(Palette.ok) }
                    }
                    .onDelete { rows in  // a lesson a run brought that does not hold
                        var copy = item
                        copy.hints = item.checklist.enumerated().filter { !rows.contains($0.offset) }.map(\.element)
                        intents.upsert(copy)
                    }
                    Button { addingHint = "" } label: { Label("Add Hint", systemImage: "plus.circle.fill") }
                } header: { Text("Checklist") } footer: {
                    Text("Given to the agent as hints every time this intent runs.")
                }
                if let run = item.learnedFrom {  // IntentLearner: the steps came from a run (that worked, or not: demoted)
                    HeaderSection {
                        Button { app.openReview(run: run) } label: {
                            Label("Learned from the run on \(Self.runTime(run, date: app.runs.run(run)?.date))", systemImage: "wand.and.stars")
                        }
                        // 2026-12-07: "Undo: Use the Previous Steps" was tapped to find out what it does, and the steps
                        // were gone at once; it now says what it drops and asks first
                        Button { confirmUndoLearned = true } label: {
                            if item.runs.last(where: { $0.run == run })?.ok == false {
                                Label("Go Back to the Previous Steps", systemImage: "arrow.uturn.backward")
                            } else {
                                Label("Don't Use the Learned Steps", systemImage: "arrow.uturn.backward")
                            }
                        }
                    } footer: {
                        if item.runs.last(where: { $0.run == run })?.ok == false {
                            Text("Some saved steps missed in that run, which did not finish: taps nothing names were removed, the others are now AI steps.")
                        } else {
                            Text("These steps were learned from a run that worked. Next time the intent follows them.")
                        }
                    }
                }
                Section {
                    // One button per page (2026-12-07): Edit opened the last run's review, the same page as Review Last
                    // Run (or the demonstration's); the instruction, name and checklist are edited on this page
                    let last = item.runs.last?.run
                    let demo = item.refRun.flatMap { app.runs.run($0)?.isDemo == true ? $0 : nil }
                    if item.refRecording != nil {  // recorded before recordings were runs
                        Button { app.review = ReviewDraft(intent: item) } label: {
                            Label("Review Demonstration", systemImage: "record.circle")
                        }
                    } else if let demo, demo != last {
                        Button { app.openReview(run: demo) } label: { Label("Review Demonstration", systemImage: "record.circle") }
                    }
                    if let run = last ?? (demo == nil ? item.refRun : nil) {
                        Button { app.openReview(run: run) } label: { Label("Review Last Run", systemImage: "play.rectangle") }
                    }
                    Button(role: .destructive) { confirmDelete = true } label: { Label("Delete Intent", systemImage: "trash") }
                }
            }
            .navigationTitle(Text(verbatim: item.name))
            .onAppear { app.planCache.reload() }  // Files › Plans may have changed
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    if typing {
                        Button("Done") { typing = false }.fontWeight(.semibold)
                    } else {
                        Button { exporting = true } label: { Image(systemName: "square.and.arrow.up") }
                            .accessibilityLabel(Text("Export"))
                    }
                }
            }
            .sheet(isPresented: $exporting) { IntentExportSheet(app: app, intents: [item]) }
            .sheet(isPresented: $filling) {
                FillBlanksSheet(item: item) { filled in
                    dismiss()
                    Task { await app.run(filled, intent: item) }
                }
            }
            .sheet(isPresented: Binding(get: { proposal != nil }, set: { if !$0 { proposal = nil } })) {
                if let proposal { ReplanSheet(intents: intents, id: id, proposal: proposal) }
            }
            .safeAreaInset(edge: .bottom) {
                BottomBar {
                    Button {
                        if item.unfilled { filling = true; return }  // a template: its blanks for this run only
                        Haptics.start()
                        dismiss()
                        Task { await app.run(item.prompt, intent: item) }
                    } label: { Label("Run", systemImage: "play.fill") }
                    .buttonStyle(BigButton())
                    .disabled(app.agent.running || app.startingAgent || app.recorder.busy || typing)
                }
            }
            .onDisappear { if draft != nil { savePrompt(item) } }
            .alert("Rename Intent", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) {
                TextField("Name", text: Binding(get: { renaming ?? "" }, set: { renaming = $0 }))
                Button("Cancel", role: .cancel) {}
                Button("Save") { rename(item) }
            }
            .alert("Add Hint", isPresented: Binding(get: { addingHint != nil }, set: { if !$0 { addingHint = nil } })) {
                TextField("Hint", text: Binding(get: { addingHint ?? "" }, set: { addingHint = $0 }))
                Button("Cancel", role: .cancel) {}
                Button("Add") { addHint(item) }
            }
            .confirmationDialog("Go back to the previous steps?", isPresented: $confirmUndoLearned, titleVisibility: .visible) {
                Button("Go Back", role: .destructive) { intents.undoLearned(id) }
            } message: {
                Text("The learned steps are deleted. A later run that works can learn them again.")
            }
            .confirmationDialog("Delete this intent?", isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("Delete", role: .destructive) { intents.delete(id); dismiss() }
            }
        } else {
            UnavailableView("Intent deleted", systemImage: "trash")
        }
    }

    private func stat(_ title: LocalizedStringKey, _ value: String?) -> some View {
        Labeled(title) { Text(verbatim: value ?? "–").monospacedDigit() }
    }

    /// iOS 16 has no text selection: the field opens with the caret at the end instead of the blank selected.
    @ViewBuilder private func instructionField(_ item: SavedTask) -> some View {
        let text = Binding(get: { draft ?? item.prompt }, set: { draft = $0 })
        if #available(iOS 18.0, *) {
            TextField("Instruction", text: text,
                      selection: Binding(get: { selection as? TextSelection }, set: { selection = $0 }), axis: .vertical)
        } else {
            TextField("Instruction", text: text, axis: .vertical)
        }
    }

    /// The first template blank ("[who]") selected, so what is typed replaces it.
    private func selectBlank(_ item: SavedTask) {
        let text = draft ?? item.prompt
        guard let range = IntentStore.blankRanges(in: text, any: !item.hasSteps).first else { return }
        guard #available(iOS 18.0, *) else { return }
        Task { selection = TextSelection(range: range) }  // after the field took focus, or it puts the caret back
    }

    /// Keeps what was typed as the instruction; an emptied field goes back to the saved words.
    private func savePrompt(_ item: SavedTask) {
        let text = (draft ?? item.prompt).trimmingCharacters(in: .whitespacesAndNewlines)
        draft = nil
        guard !text.isEmpty, text != item.prompt else { return }
        var copy = item
        copy.prompt = text
        copy.typedBlanks = true  // typed now: any [words] in it is a blank (SavedTask.anyBlanks)
        intents.upsert(copy)
        guard !(item.steps ?? []).isEmpty || !item.checklist.isEmpty else { return }  // nothing to check
        checking = true
        Task {
            defer { checking = false }
            do {
                let found = try await app.replan(copy, old: item.prompt)
                // only if nobody edited it meanwhile, and only when something would change
                guard intents.item(id)?.prompt == text,
                      found.changes > 0 || (!found.name.isEmpty && found.name != item.name) || found.hints != item.checklist
                else { return }
                proposal = found
            } catch {
                DebugLog.write("intent \"\(item.name)\": steps not checked after the edit: \(error.localizedDescription)")
            }
        }
    }

    /// Only the name changes; the instruction and the saved steps stay as they are.
    private func addHint(_ item: SavedTask) {
        let hint = (addingHint ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        addingHint = nil
        guard !hint.isEmpty, !item.checklist.contains(hint) else { return }
        var copy = item
        copy.hints = item.checklist + [hint]
        intents.upsert(copy)
    }

    private func rename(_ item: SavedTask) {
        let name = (renaming ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        renaming = nil
        guard !name.isEmpty, name != item.name, var copy = intents.item(id) else { return }
        copy.name = name
        intents.upsert(copy)
    }

    /// A run as people read it, "Dec 7, 1:26 AM", not its folder name "20261207-012600" (2026-12-07). The run's own
    /// date, else the one in its name (a deleted run), else the name as it is.
    nonisolated static func runTime(_ id: String, date: Date? = nil) -> String {
        let parser = DateFormatter()
        parser.locale = Locale(identifier: "en_US_POSIX")
        parser.dateFormat = "yyyyMMdd-HHmmss"
        guard let when = date ?? parser.date(from: String(id.prefix(15))) else { return id }
        return when.formatted(.dateTime.month(.abbreviated).day().hour().minute())
    }
}

/// An intent's [blanks] filled for one run (2026-12-07). Before, a template could not run: Home's ▶ said "edit the
/// parts in [brackets] first" and dropped its text into the task field, where an edited run no longer counted for
/// the intent (no stats, no learning, no checklist); filling the blanks on its page replaced the template for good,
/// so texting someone else meant editing it again. Here each blank gets a field, the run is the intent's with the
/// filled text, and the template stays as it is. Shortcuts already fill blanks per run (ShortcutRun.fill).
struct FillBlanksSheet: View {
    let item: SavedTask
    let run: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var values: [String]
    @FocusState private var focused: Int?
    private let blanks: [String]

    init(item: SavedTask, run: @escaping (String) -> Void) {
        self.item = item
        self.run = run
        let blanks = item.blanks
        self.blanks = blanks
        _values = State(initialValue: Array(repeating: "", count: blanks.count))
    }

    /// The prompt's blanks, each once, in the order they first appear.
    static func blanks(in prompt: String) -> [String] {
        IntentStore.blanks(in: prompt)
    }

    /// The prompt with every blank replaced by its value (a blank written twice gets the same value twice).
    static func filled(_ prompt: String, blanks: [String], values: [String]) -> String {
        zip(blanks, values).reduce(prompt) { out, pair in
            out.replacingOccurrences(of: pair.0, with: pair.1.trimmingCharacters(in: .whitespacesAndNewlines))
        }
    }

    /// The field's placeholder: the words in the brackets; the built-in English templates' words, said in the phone's language.
    static func label(_ blank: String) -> String {
        switch blank {
        case "[who]": return String(localized: "Who")
        case "[message]": return String(localized: "Message")
        case "[topic]": return String(localized: "Topic")
        default: return IntentStore.blankName(blank)
        }
    }

    private var ready: Bool {
        !values.isEmpty && values.allSatisfy { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(blanks.indices, id: \.self) { i in
                        TextField(text: $values[i], axis: .vertical) { Text(verbatim: Self.label(blanks[i])) }
                            .lineLimit(blanks[i] == "[message]" || blanks[i] == "[内容]" ? 2...5 : 1...2)
                            .focused($focused, equals: i)
                            .submitLabel(i == blanks.count - 1 ? .go : .next)
                            .onSubmit { if i < blanks.count - 1 { focused = i + 1 } else if ready { go() } }
                    }
                } header: {
                    Text(verbatim: item.name)
                } footer: {
                    Text("Only for this run: the intent keeps its blanks for next time.")
                }
                if ready {
                    Section("This run") {
                        Text(verbatim: Self.filled(item.prompt, blanks: blanks, values: values)).foregroundStyle(.secondary)
                    }
                }
            }
            .navigationTitle("Fill In and Run")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Run", action: go).fontWeight(.semibold).disabled(!ready) }
            }
            .onAppear { focused = 0 }
        }
        .presentationDetents([.medium, .large])
    }

    private func go() {
        guard ready else { return }
        Haptics.start()
        let text = Self.filled(item.prompt, blanks: blanks, values: values)
        dismiss()
        run(text)
    }
}
