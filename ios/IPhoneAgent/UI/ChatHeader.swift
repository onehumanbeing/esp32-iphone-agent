import SwiftUI
import UIKit

/// The header's one status line.
struct ChatStatus {
    enum Tone { case ok, warn, busy }
    var text: LocalizedStringKey
    var tone: Tone
}

/// The top of Chat and Activity: the menu, the character, its name and one status line, and the page's own buttons.
/// The five readiness chips sit around the name card (StatusChips' ring). They are out whenever
/// something is not ready (on arrival too) and go back in once all is; a tap on the status brings them out (and
/// reads the board again), a second tap opens the page that fixes what is missing. The character is large on an
/// empty page.
struct AgentHeader<Trailing: View>: View {
    @ObservedObject var app: AppModel
    @ObservedObject var agent: AgentLoop
    @ObservedObject var settings: Settings
    let mood: Mood
    var look: CGPoint = .zero
    let status: ChatStatus
    var large = false
    var rename: () -> Void = {}
    var ground = Palette.grouped  // the page's background, which the header fades out of
    var autoOpen = true  // out by themselves while something is missing (the empty Chat); else not (a chat with words, Activity)
    @Binding var open: Bool  // the chips are out
    @ViewBuilder var trailing: Trailing

    private var big: Bool { large }  // not with the chips out: they float, nothing grows or moves
    private var face: CGSize { big ? CGSize(width: 112, height: 125) : CGSize(width: 54, height: 60) }

    var body: some View {
        ZStack(alignment: .top) {
            HStack(alignment: .top) {
                SidebarButton(app: app).glassCircle()
                Spacer()
                trailing
            }
            .padding(.horizontal, Space.l)
            VStack(spacing: -6) {
                PokeableFace(mood: mood, look: look, busy: agent.running,
                             onInteract: { Task { await app.refreshHomeStatus() } })
                    .frame(width: face.width, height: face.height)
                    .zIndex(1)
                Button(action: tap) {
                    VStack(spacing: 1) {
                        Text(verbatim: settings.agentName).font(.subheadline.weight(.semibold)).foregroundStyle(Color(uiColor: .label))
                        HStack(spacing: 5) {
                            if status.tone != .warn { Circle().fill(status.tone == .ok ? Palette.ok : Color.accentColor).frame(width: 7, height: 7) }
                            Text(status.text).font(.caption.weight(status.tone == .warn ? .semibold : .regular))
                                .foregroundStyle(status.tone == .warn ? Palette.warning : Color(uiColor: .secondaryLabel))
                                .lineLimit(1)
                            if open && app.blocker != nil {  // the next tap goes to the fix
                                Image(systemName: "chevron.right").font(.caption2.weight(.bold)).foregroundStyle(Palette.warning)
                            }
                        }
                    }
                    .padding(.horizontal, Space.l).padding(.top, 10).padding(.bottom, 7)
                    .frame(minWidth: 132)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .shadow(color: .black.opacity(0.08), radius: 8, y: 2)
                }
                .buttonStyle(.plain)
                .contextMenu { Button(action: rename) { Label("Rename", systemImage: "pencil") } }
                .accessibilityHint(open && app.blocker != nil ? Text("Opens setup") : Text("Shows what is ready"))
                .accessibilityIdentifier("chat-status")
                // after the identifier, or every chip would be "chat-status" too
                .overlay {
                    GeometryReader { card in
                        StatusChips(app: app, board: app.board, pointer: app.pointer, calibrator: app.calibrator, ring: true,
                                    out: open, card: card.size)
                            .frame(width: card.size.width, height: card.size.height)
                    }
                }
            }
        }
        .padding(.top, Space.xs).padding(.bottom, Space.s)
        .frame(maxWidth: .infinity)
        .background(ReadyWatch(app: app, board: app.board, calibrator: app.calibrator) { ready in
            if ready { withAnimation { open = false } }
            else if autoOpen && !agent.running { withAnimation { open = true } }
        })
        .background(LinearGradient(stops: [.init(color: ground, location: 0), .init(color: ground, location: 0.82),
                                           .init(color: ground.opacity(0), location: 1)],
                                   startPoint: .top, endPoint: .bottom).ignoresSafeArea(edges: .top))
        .animation(.spring(response: 0.4, dampingFraction: 0.85), value: large)
        // opened by hand with all ready: back in by themselves
        .task(id: open) {
            guard open, !autoOpen || app.blocker == nil else { return }
            try? await Task.sleep(nanoseconds: 30_000_000_000)
            if !Task.isCancelled { open = false }
        }
        .onValueChange(of: agent.running) { _, running in if running { open = false } }
        .onValueChange(of: app.tab) { _, _ in open = false }
        .onValueChange(of: autoOpen) { _, auto in if !auto { open = false } }
    }

    /// In: out, and the board read again. Out with something missing: its page. Out with all ready: back in.
    private func tap() {
        // not out by themselves (a chat with words in it, Activity): the line under the name leads to what is
        // missing, one step at a time, without the chips over the page
        if open || !autoOpen, let page = app.blocker?.page {
            Haptics.tick()
            Keyboard.hide()
            app.setupPage = page
            return
        }
        fold(!open)
    }

    private func fold(_ on: Bool) {
        Haptics.tick()
        Keyboard.hide()
        open = on
        guard on else { return }
        Task { await app.refreshHomeStatus() }
    }
}

/// Tells the header when setup becomes ready or stops being ready (on arrival too). Watches the board and the
/// calibrator itself: the header observes only the app model, which does not republish their changes.
private struct ReadyWatch: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink
    @ObservedObject var calibrator: AutoCalibrator
    let changed: (Bool) -> Void

    var body: some View {
        Color.clear
            .onAppear { changed(app.blocker == nil) }
            .onValueChange(of: app.blocker == nil) { _, ready in changed(ready) }
    }
}

extension AppModel {
    /// What the agent is up to, in a few words: a run's state first, then what setup still misses.
    var statusLine: ChatStatus {
        if help != nil { return .init(text: "I need your help", tone: .warn) }
        if recovering != nil { return .init(text: "Connection dropped", tone: .warn) }
        if recorder.recording { return .init(text: "Recording", tone: .busy) }
        if stopping { return .init(text: "Stopping…", tone: .busy) }
        if agent.running { return .init(text: "Working · step \(moveCount)", tone: .busy) }
        if startingAgent { return .init(text: "Starting…", tone: .busy) }
        switch runMood {
        case .success: return .init(text: "Done", tone: .ok)
        case .failure: return .init(text: "Not finished", tone: .warn)
        default: break
        }
        if refreshingStatus { return .init(text: "Checking…", tone: .busy) }
        if let blocker { return .init(text: blocker.text, tone: .warn) }
        return .init(text: "Ready", tone: .ok)
    }
}

/// Two pages of one tab, as a capsule under the header.
struct SegmentCapsule<Value: Hashable>: View {
    @Binding var selection: Value
    let items: [(value: Value, title: LocalizedStringKey, symbol: String, id: String)]
    @Namespace private var space

    var body: some View {
        HStack(spacing: 0) {
            ForEach(items, id: \.value) { item in
                Button { Haptics.tick(); withAnimation(.easeOut(duration: 0.2)) { selection = item.value } } label: {
                    HStack(spacing: 6) {  // a word with its icon
                        Image(systemName: item.symbol).font(.subheadline.weight(.medium))
                        Text(item.title)
                    }
                    .font(.body.weight(.medium))
                        .foregroundStyle(Color(uiColor: .label))
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .background { if selection == item.value { Capsule().fill(Color(uiColor: .tertiarySystemFill)).matchedGeometryEffect(id: "pick", in: space) } }
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier(item.id)
                .accessibilityAddTraits(selection == item.value ? .isSelected : [])
            }
        }
        .padding(5)
        .background(Palette.background, in: Capsule())
        .overlay(Capsule().strokeBorder(Palette.line.opacity(0.6)))
        .padWidth(520)
    }
}

/// A header's own buttons, in one capsule at its right.
struct HeaderCapsule<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        HStack(spacing: Space.l) { content }
            .font(.system(size: 19, weight: .medium))
            .foregroundStyle(.primary)
            .padding(.horizontal, Space.l)
            .frame(height: 44)
            .background(.regularMaterial, in: Capsule())
            .shadow(color: .black.opacity(0.08), radius: 8, y: 2)
    }
}

/// The three lines at a page's top left: the sidebar (chats, runs, model, Settings).
struct SidebarButton: View {
    @ObservedObject var app: AppModel

    var body: some View {
        Button { Haptics.tick(); Keyboard.hide(); app.showSidebar = true } label: { Image(systemName: "line.3.horizontal") }
            .accessibilityLabel(Text("Menu"))
            .accessibilityIdentifier("open-sidebar")
    }
}

/// Puts the keyboard away, whichever field has it.
enum Keyboard {
    static func hide() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
    }
}

extension View {
    /// A round floating button, like the tab bar's material.
    func glassCircle() -> some View {
        font(.system(size: 19, weight: .medium))
            .foregroundStyle(.primary)
            .frame(width: 44, height: 44)
            .background(.regularMaterial, in: Circle())
            .shadow(color: .black.opacity(0.08), radius: 8, y: 2)
    }
}

/// Rename the agent (title, greeting, Live Activity).
struct RenameSheet: View {
    @ObservedObject var settings: Settings
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""

    var body: some View {
        NavigationStack {
            Form {
                HeaderSection {
                    TextField("Name", text: $name).submitLabel(.done).onSubmit(save)
                } footer: {
                    Text("Shown on the Chat tab, in greetings and in the Live Activity.")
                }
            }
            .navigationTitle("Rename Agent")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Save", action: save) }
            }
            .onAppear { name = settings.agentName }
        }
        .presentationDetents([.height(240)])
    }

    private func save() {
        settings.agentName = name
        dismiss()
    }
}
