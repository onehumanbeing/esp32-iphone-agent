import SwiftUI

/// The heart of the model page (onboarding's "Give Me a Brain" and Settings › Model): who decides each step.
/// Two rows, Jev and the large language model: drag a row by its handle to set the order, switch each on or off,
/// tap one for its settings (Jev: Manina AI or your own TypeSafe key; the model: provider, key and model). "Ask Both"
/// is a small toggle at the header's trailing edge (Henry 2026-11-12: not a card of its own), and the model row
/// shows whether the last connection test worked. On your own model, switching Jev on asks for its consent first.
/// Builds without the free line have no Jev: the caller shows the model fields as they are.
struct DecidersPanel: View {
    @ObservedObject var settings: Settings
    var inForm = false
    @State private var deciders = Deciders.standard(freeLine: false)
    @ObservedObject private var presenter = DecidersSheetPresenter.shared
    @State private var consentRevision = 0  // JevConsent isn't observable: bumped after the sheet agrees
    @State private var dragging: Decider?
    @State private var dragOffset: CGFloat = 0
    @State private var swapped: CGFloat = 0  // rows moved past while dragging, in points
    @AppStorage(Deciders.raceKey) private var race = true
    @AppStorage(JevConfig.ownKey) private var jevOwnKey = false
    @ObservedObject private var trial = Trial.shared
    @ObservedObject private var app = AppModel.shared

    private static let rowHeight: CGFloat = 64
    private var freeLine: Bool { settings.provider == .handsyTrial }

    var body: some View {
        Group {
            if inForm {  // the sheets come from the Form around it (ModelSettingsView), never from this row
                PlanCard(inForm: true)
                hooked(HeaderSection { rows } header: { header.textCase(nil) } footer: { footerText })
            } else {
                hooked(VStack(alignment: .leading, spacing: Space.s) {
                    PlanCard().padding(.bottom, Space.m)
                    header.font(.footnote).foregroundStyle(.secondary).padding(.horizontal, Space.l)
                    Panel { rows }
                    footerText.font(.footnote).foregroundStyle(.secondary).padding(.horizontal, Space.l)
                })
                .decidersSheetHost(settings: settings)
            }
        }
    }

    /// The loads and saves on one view (a Group's modifiers inside a Form go onto each of its children).
    private func hooked<Content: View>(_ content: Content) -> some View {
        content
            .onAppear { deciders = .load(freeLine: freeLine) }
            .onValueChange(of: settings.provider) { deciders = .load(freeLine: freeLine) }
            .onValueChange(of: deciders) { deciders.save(freeLine: freeLine) }
            .onValueChange(of: presenter.sheet) { if presenter.sheet == nil { reload() } }  // a sheet closed
    }

    @ViewBuilder private var rows: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(deciders.order.enumerated()), id: \.element) { index, decider in
                row(decider)
                    .overlay(alignment: .top) { if index > 0 && dragging == nil { Divider() } }
                    .offset(y: dragging == decider ? dragOffset : 0)
                    .zIndex(dragging == decider ? 1 : 0)
                    .animation(dragging == decider ? nil : .snappy, value: deciders.order)
            }
            let pending = pendingConsent
            if pending.model || pending.jev {
                Divider()
                SendConsentCard(settings: settings, model: pending.model, jev: pending.jev) { consentRevision += 1 }
            }
        }
        .namedCoordinateSpace("deciders")  // on the container: the dragged row itself moves
    }

    private func row(_ decider: Decider) -> some View {
        HStack(spacing: Space.m) {
            Image(systemName: "line.3.horizontal")
                .font(.body).foregroundStyle(.tertiary)
                .frame(width: 32, height: Self.rowHeight)
                .contentShape(.rect)
                .highPriorityGesture(drag(decider))
                .accessibilityLabel("Reorder")
            Image(systemName: decider == .jev ? "bolt" : "brain").frame(width: 24)
            Button { presenter.sheet = decider == .jev ? .jev : .model } label: { label(decider) }
                .buttonStyle(.plain)
            Toggle(title(decider), isOn: binding(decider))
                .labelsHidden()
                .tint(Palette.accent)
        }
        .frame(height: Self.rowHeight)
        .background {
            if dragging == decider {
                RoundedRectangle(cornerRadius: 12).fill(Palette.surface).shadow(color: .black.opacity(0.15), radius: 8, y: 2)
                    .padding(.horizontal, -Space.s)
            }
        }
    }

    /// Hold the handle, then move: past half a row, the rows swap; the row keeps following the finger.
    /// The short hold first lets the page's scroll view leave the drag to the row.
    private func drag(_ decider: Decider) -> some Gesture {
        LongPressGesture(minimumDuration: 0.15)
            .sequenced(before: DragGesture(minimumDistance: 0, coordinateSpace: .named("deciders")))
            .onChanged { value in
                guard case .second(true, let drag) = value else { return }
                if dragging == nil { dragging = decider; Haptics.tick() }
                let moved = drag?.translation.height ?? 0
                dragOffset = moved - swapped
                guard let i = deciders.order.firstIndex(of: decider) else { return }
                let j = dragOffset > Self.rowHeight / 2 ? i + 1 : dragOffset < -Self.rowHeight / 2 ? i - 1 : i
                guard j != i, deciders.order.indices.contains(j) else { return }
                deciders.order.swapAt(i, j)
                swapped += CGFloat(j - i) * Self.rowHeight
                dragOffset = moved - swapped
                Haptics.tick()
            }
            .onEnded { _ in
                swapped = 0
                withAnimation(.snappy) { dragOffset = 0; dragging = nil }
            }
    }

    /// "Who decides each step", and with Jev first, the "Ask Both" toggle at its trailing edge.
    private var header: some View {
        HStack {
            Text("Who decides each step")
            Spacer(minLength: Space.s)
            if deciders.mode == .jevFirst {
                Toggle(isOn: $race) {
                    Label("Ask Both", systemImage: "arrow.triangle.branch")
                }
                .toggleStyle(.button)
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)
                .controlSize(.small)
                .tint(race ? Palette.accent : .secondary)
                .accessibilityHint("Manina AI and the model get each step together: faster, uses more tokens.")
            }
        }
    }

    private var footerText: some View {
        VStack(alignment: .leading, spacing: Space.xs) {
            Text(footer)
            if deciders.mode == .jevFirst && race {
                Text(Self.askBothNote)
            }
        }
    }

    private func title(_ decider: Decider) -> LocalizedStringKey {
        decider == .jev ? "Manina AI" : "Large Language Model"
    }

    private func label(_ decider: Decider) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title(decider)).foregroundStyle(.primary).lineLimit(1)
            HStack(spacing: Space.xs) {
                if decider == .model { connection }
                Text(verbatim: decider == .jev ? jevName : modelName).lineLimit(1).truncationMode(.middle)
                Image(systemName: "chevron.right").font(.caption.bold())
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .contentShape(.rect)
    }

    /// The last Test Connection: a green check or a red mark before the model's name; nothing before a test.
    @ViewBuilder private var connection: some View {
        switch app.modelOK {
        case true?:
            Image(systemName: "checkmark.circle.fill").foregroundStyle(Palette.ok).accessibilityLabel("Connected")
        case false?:
            Image(systemName: "xmark.octagon.fill").foregroundStyle(Palette.stop).accessibilityLabel("Not connected")
        case nil:
            EmptyView()
        }
    }

    private var jevName: String { jevOwnKey && JevConfig.ownActive ? "TypeSafe · \(JevConfig.model)" : "Manina AI" }

    private var modelName: String {
        if freeLine { return trial.keyed ? String(localized: "Manina AI Plan") : ModelProvider.handsyTrial.title }
        guard settings.isConfigured else { return String(localized: "Not set up") }
        return settings.model.isEmpty ? settings.providerName : settings.model
    }

    private func binding(_ decider: Decider) -> Binding<Bool> {
        Binding {
            deciders.isOn(decider)
        } set: { on in
            deciders.set(decider, on: on, freeLine: freeLine)
        }
    }

    private func reload() { deciders = .load(freeLine: freeLine); consentRevision += 1 }

    /// One card asks for every yes still missing (the model's host, Jev once it is on), so a first setup taps once.
    private var pendingConsent: (model: Bool, jev: Bool) {
        _ = consentRevision
        let model = AIConsent.store && settings.isConfigured && !AIConsent.granted(settings.baseURL)
        return (model, deciders.isOn(.jev) && JevConsent.needed(freeLine: freeLine))
    }

    private var footer: String { Self.footer(deciders.mode, freeLine: freeLine) }

    /// The Model page's footer for each order. Jev is retired as a name: its row and its server are Manina AI.
    static func footer(_ mode: Deciders.Mode, freeLine: Bool) -> String {
        switch mode {
        case .jevFirst: return String(localized: "Manina AI takes the plain steps in a fraction of a second and leaves the rest to the Large Language Model. Drag ≡ to change the order.")
        case .modelFirst: return String(localized: "The Large Language Model decides. Manina AI steps in only when the model doesn't answer. Drag ≡ to change the order.")
        case .jevOnly: return String(localized: "Experimental: only Manina AI decides. When it isn't sure about a step, the run stops and asks you.")
        case .modelOnly: return freeLine ? String(localized: "Only the Large Language Model decides. On Manina AI Free it stays on.")
            : String(localized: "Only your Large Language Model decides. Manina AI sends each step to its server, so it asks you first.")
        }
    }

    static let askBothNote = String(localized: "Ask Both: the model gets each step too, so no time is lost when Manina AI isn't sure. Uses more tokens.")
}

/// Which decider's sheet is up. Presented from the screen around the panel, not from its Form row: a sheet hung off
/// the row closed again about a second after the first tap on each visit to Settings › Model (2026-11-25).
@MainActor final class DecidersSheetPresenter: ObservableObject {
    static let shared = DecidersSheetPresenter()
    enum Sheet: String, Identifiable {
        case model, jev
        var id: String { rawValue }
    }
    @Published var sheet: Sheet?
}

extension View {
    /// Presents the deciders' sheets: on a stable container (a Form, a page's stack), never on a row.
    func decidersSheetHost(settings: Settings) -> some View { modifier(DecidersSheetHost(settings: settings)) }
}

private struct DecidersSheetHost: ViewModifier {
    @ObservedObject var settings: Settings
    @ObservedObject private var presenter = DecidersSheetPresenter.shared

    func body(content: Content) -> some View {
        content.sheet(item: $presenter.sheet) { sheet in
            switch sheet {
            case .model: ModelFieldsSheet(settings: settings)
            case .jev: JevFieldsSheet()
            }
        }
    }
}
