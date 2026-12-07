import SwiftUI

/// Share intents as a .intent file, screenshots off unless ticked; one intent can be mailed to us too.
struct IntentExportSheet: View {
    @ObservedObject var app: AppModel
    let intents: [SavedTask]
    @Environment(\.dismiss) private var dismiss
    @State private var screenshots = false
    @State private var file: URL?
    @State private var error: String?
    /// Home's Export… lists every intent, all ticked: untick the ones to leave out (2026-12-07). One intent's page: no ticks.
    @State private var picked: Set<UUID>

    init(app: AppModel, intents: [SavedTask]) {
        self.app = app
        self.intents = intents
        _picked = State(initialValue: Set(intents.map(\.id)))
    }

    private var picking: Bool { intents.count > 1 }
    private var chosen: [SavedTask] { picking ? intents.filter { picked.contains($0.id) } : intents }
    private var steps: [RecordedStep] { chosen.flatMap { $0.steps ?? [] } }
    private var stepCount: Int { steps.count }
    private var screenCount: Int { steps.filter { $0.frame != nil }.count }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(intents) { item in
                        Button { toggle(item.id) } label: {
                            HStack(spacing: Space.m) {
                                IntentSourceGlyph(symbol: item.symbol)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(verbatim: item.name).lineLimit(1).foregroundStyle(.primary)
                                    Text("\(item.steps?.count ?? 0) recorded steps").font(.footnote).foregroundStyle(.secondary)
                                }
                                Spacer()
                                if picking {
                                    Image(systemName: picked.contains(item.id) ? "checkmark.circle.fill" : "circle")
                                        .font(.title3)
                                        .foregroundStyle(picked.contains(item.id) ? Color.accentColor : Color.secondary)
                                }
                            }
                        }
                        .disabled(!picking)
                        .accessibilityAddTraits(picked.contains(item.id) && picking ? .isSelected : [])
                    }
                } header: {
                    if picking {
                        HStack {
                            Text("\(picked.count) selected")
                            Spacer()
                            // one "Select All" with the rows' circle, smaller: filled while all are ticked (2026-12-07)
                            let all = picked.count == intents.count
                            Button { picked = all ? [] : Set(intents.map(\.id)) } label: {
                                HStack(spacing: 4) {
                                    Text("Select All")
                                    Image(systemName: all ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(all ? Color.accentColor : Color.secondary)
                                }
                            }
                            .font(.footnote.weight(.semibold))
                            .textCase(nil)
                            .accessibilityAddTraits(all ? .isSelected : [])
                        }
                    }
                }
                HeaderSection {
                    Toggle("Include screenshots", isOn: $screenshots).disabled(screenCount == 0)
                } footer: {
                    Text(screenCount == 0 ? "No screenshots to include. Steps without screenshots are hints for the model."
                         : "With screenshots, steps can be tapped again without asking the model. Screenshots can show messages, names or other personal details.")
                }
                HeaderSection {
                    if chosen.isEmpty {
                        Text("Pick the intents to export.").foregroundStyle(.secondary)
                    } else if let file {
                        ShareLink(item: file) { Label("Share File", systemImage: "square.and.arrow.up") }
                    } else if let error {
                        Text(verbatim: error).foregroundStyle(.secondary)
                    } else {
                        ProgressView()
                    }
                } footer: {
                    Text("Instruction, checklist and \(stepCount) steps. Run history is never included.")
                }
                if intents.count == 1, let item = intents.first {
                    HeaderSection {
                        NavigationLink { SendIntentView(app: app, intent: item) } label: {
                            Label("Send to Developer", systemImage: "envelope")
                        }
                    } footer: {
                        Text("Share a useful intent with us by mail. Screenshots are blurred first.")
                    }
                }
            }
            .navigationTitle(intents.count == 1 ? "Export Intent" : "Export Intents")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .onAppear(perform: prepare)
            .onValueChange(of: screenshots) { prepare() }
            .onValueChange(of: picked) { prepare() }
        }
    }

    private func toggle(_ id: UUID) {
        if picked.contains(id) { picked.remove(id) } else { picked.insert(id) }
    }

    private func prepare() {
        file = nil
        error = nil
        guard !chosen.isEmpty else { return }
        let items = chosen.map { IntentArchive.item($0, screenshots: screenshots) }
        do { file = try IntentArchive.write(items) } catch { self.error = error.localizedDescription }
    }
}
