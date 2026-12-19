import SwiftUI

/// Select a source; the parent presents its destination after this sheet dismisses.
struct RecordSheet: View {
    @ObservedObject var app: AppModel
    @ObservedObject var recorder: DemoRecorder
    @ObservedObject var board: BoardLink
    @ObservedObject var agent: AgentLoop
    @ObservedObject var runs: RunStore
    @ObservedObject var settings: Settings
    let selectedRun: (Run) -> Void
    let selectedSetup: (SetupPage) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var textSize

    private var blocker: (String, SetupPage?)? {
        if recorder.busy { return (String(localized: "Finish the current recording first."), nil) }
        if recorder.canRetry { return (String(localized: "Retry or discard the unfinished recording on the Chat tab."), nil) }
        if agent.running || app.startingAgent { return (String(localized: "Wait for the current task to finish."), nil) }
        if !board.connected { return (String(localized: "Connect the board"), .connect) }
        if !app.onDeviceCapture && board.status?.ap != "streaming" { return (String(localized: "Start Screen Mirroring"), .see) }
        if !app.modelReady { return (String(localized: "Set up the model"), .brain) }
        return nil
    }

    private var lastRun: Run? { runs.runs.first { !$0.imported && !$0.steps.isEmpty } }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: Space.l) {
                // one row, two ways in (stacked for the largest text sizes)
                let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: Space.m)) : AnyLayout(HStackLayout(spacing: Space.m))
                layout {
                    Button(action: record) {
                        IntentSourceTile(title: "Record me doing it", symbol: "record",
                                         detail: "Do the task yourself after a 5-second countdown.")
                    }
                    .disabled(blocker != nil)
                    Button(action: saveRun) {
                        IntentSourceTile(title: "Save last run as intent", symbol: "bookmark",
                                         detail: lastRun == nil ? "Run a task first, then save it here."
                                                                : "Turn your latest run into a reusable task.")
                    }
                    .disabled(lastRun == nil || agent.running || app.startingAgent || recorder.busy)
                }
                .buttonStyle(.plain)
                note
                Spacer(minLength: 0)
            }
            .padding(.horizontal, Space.l).padding(.top, Space.s)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .background(Palette.grouped)
            .navigationTitle("New Intent")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
            .onAppear { runs.reload() }
        }
        .presentationDetents(textSize.isAccessibilitySize ? [.large] : [.height(330), .large])
    }

    /// One line under the two: what is missing (a tap goes there), or how a recording becomes steps.
    @ViewBuilder private var note: some View {
        if let blocker, let page = blocker.1 {
            Button { selectedSetup(page); dismiss() } label: {
                Label { Text(verbatim: blocker.0) } icon: { Image(systemName: "exclamationmark.circle") }
                    .font(.subheadline.weight(.semibold)).foregroundStyle(Palette.warning)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(verbatim: blocker.0))
        } else {
            Group {
                if let blocker { Text(verbatim: blocker.0) }
                else if let error = recorder.error, !recorder.canRetry { Text(verbatim: error) }
                else { Text("Steps are worked out from screen changes, not touches. Check the uncertain ones before saving.") }
            }
            .font(.footnote).foregroundStyle(.secondary)
        }
    }

    private func record() {
        if recorder.start() { dismiss() }
    }

    private func saveRun() {
        guard let lastRun else { return }
        selectedRun(lastRun)
        dismiss()
    }
}
