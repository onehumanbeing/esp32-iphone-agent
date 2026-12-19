import SwiftUI

/// An empty chat's quick intents: the ones used last and most as small capsules under a greeting, each one
/// tap from running. They are gone once the conversation starts.
struct ChatStarters: View {
    @ObservedObject var app: AppModel
    @ObservedObject var intents: IntentStore
    @ObservedObject var agent: AgentLoop
    var pulled: () -> Bool = { false }  // the tap ends a pull to refresh (IntentsView.pullTapped)
    var fill: (String) -> Void = { _ in }  // an example's words go into the field
    var open: (UUID) -> Void = { _ in }  // the intent's page
    @State private var filling: SavedTask?  // a template's blanks for one run (FillBlanksSheet)

    /// The last used, then the most used (the next most used when they are the same); without runs, the first two.
    static func quick(_ items: [SavedTask]) -> [SavedTask] {
        let runnable = items.filter { !$0.unfilled && $0.builtin == nil }
        let used = runnable.filter { !$0.runs.isEmpty }
        guard let last = used.max(by: { ($0.runs.last?.date ?? .distantPast) < ($1.runs.last?.date ?? .distantPast) })
        else { return Array(runnable.prefix(2)) }
        let most = used.filter { $0.id != last.id }.max { $0.runs.count < $1.runs.count }
        return [last] + (most.map { [$0] } ?? Array(runnable.filter { $0.id != last.id }.prefix(1)))
    }

    /// The cards: `quick` first, then the other used ones by how often, then the rest; five at most.
    static func cards(_ items: [SavedTask]) -> [SavedTask] {
        let first = quick(items)
        let rest = items.filter { i in !i.unfilled && i.builtin == nil && !first.contains { $0.id == i.id } }
            .sorted { $0.runs.count > $1.runs.count }
        return Array((first + rest).prefix(5))
    }

    /// Good morning / afternoon / evening, by the hour here.
    static func hello(_ date: Date = Date()) -> LocalizedStringKey {
        switch Calendar.current.component(.hour, from: date) {
        case 5..<12: return "Good morning"
        case 12..<18: return "Good afternoon"
        default: return "Good evening"
        }
    }

    var body: some View {
        let cards = Self.cards(intents.items)
        VStack(spacing: Space.l) {
            VStack(spacing: Space.xs) {
                Text(Self.hello()).font(.title.weight(.bold))
                Text("Hi, I'm \(app.settings.agentName). Tell me what to do on this iPhone.")
                    .font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            FlowLayout(spacing: Space.s) {  // wraps to more lines, each centered
                ForEach(cards) { item in chip(item) }
                // nothing saved yet (a first visit): tasks to try, which go into the field
                if cards.isEmpty {
                    ForEach(IntentStore.examples.filter { $0.builtin == nil }.prefix(3)) { e in
                        pill(symbol: e.symbol, tint: IntentTint.color(e.color), title: e.name) { fill(e.prompt) }
                    }
                }
            }
        }
        .padding(.horizontal, Space.l)
        .frame(maxWidth: .infinity)
        .padding(.top, Space.xl)  // clear of the status chips above
        .chatRow()
        .sheet(item: $filling) { item in FillBlanksSheet(item: item) { app.launch($0, intent: item) } }
    }

    /// One saved intent: a tap runs it, a long press opens it.
    private func chip(_ item: SavedTask) -> some View {
        pill(symbol: item.symbol, tint: IntentTint.color(item.color), title: item.name) {
            // iOS 27: a pull to refresh that began on the button ran the intent when the finger lifted (2026-11-25)
            guard !pulled() else { return DebugLog.write("chat: play tapped during a pull to refresh; not run") }
            app.play(item) { filling = $0 }
        }
        .opacity(app.notNow == nil ? 1 : 0.5)
        .contextMenu {
            Button { open(item.id) } label: { Label("Open", systemImage: "bookmark") }
        }
        .accessibilityLabel(Text("Run \(item.name)"))
    }

    private func pill(symbol: String, tint: Color, title: String, action: @escaping () -> Void) -> some View {
        Button { Haptics.tick(); action() } label: {
            HStack(spacing: 6) {
                Image(systemName: symbol).font(.system(size: 14, weight: .semibold)).foregroundStyle(tint)
                Text(verbatim: title).font(.subheadline.weight(.medium)).foregroundStyle(Color(uiColor: .label)).lineLimit(1)
            }
            .padding(.horizontal, Space.m).padding(.vertical, 9)
            .background(Palette.background, in: Capsule())
            .overlay(Capsule().strokeBorder(Color(uiColor: .separator).opacity(0.5), lineWidth: 0.5))
        }
        .buttonStyle(.borderless)
    }
}
