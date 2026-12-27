import SwiftUI

/// What the agent says when a run comes back, as a message under the run's card: the answer in
/// full, what it listed, where the files are, or why it stopped. Copy and Share take all of it; a file opens in a
/// sheet. Nothing when the run had nothing to say (the card says how it ended).
struct RunReply: View, Equatable {
    /// Not observed, like RunTurnCard: redrawn only when the turn or `canStart` changes (`.equatable()` where used).
    let app: AppModel
    let turn: ChatTurn
    /// A run typed in the chat: Try Again starts it over (an intent card has its own Run Again).
    let retry: Bool
    /// The run kept in memory can go on (Continue on its card instead of Try Again) / nothing is running now.
    var resumable = false
    var canStart = true

    nonisolated static func == (a: Self, b: Self) -> Bool {
        a.turn == b.turn && a.retry == b.retry && a.resumable == b.resumable && a.canStart == b.canStart
    }
    @State private var all = false
    @State private var result: Link?

    private struct Link: Identifiable {
        let url: URL
        var id: URL { url }
    }

    static let shown = 5  // listed items before "Show all"

    /// Everything the run said, as one text to copy or share.
    static func text(_ turn: ChatTurn) -> String {
        ([turn.said].compactMap { $0 } + turn.items.enumerated().map { "\($0.offset + 1). \($0.element)" }).joined(separator: "\n")
    }

    /// What the run saved: the files it wrote, and the folder its notes and screenshots are in when nothing else
    /// names it.
    private var saved: [String] { app.runs.outputs(turn) }

    var body: some View {
        let files = saved
        let text = Self.text(turn)
        let again = retry && turn.outcome != "done" && !resumable
        if !text.isEmpty || !files.isEmpty {
            HStack {
                VStack(alignment: .leading, spacing: Space.s) {
                    if let said = turn.said { Text(Self.rendered(said)).textSelection(.enabled) }
                    ForEach(Array(turn.items.prefix(all ? turn.items.count : Self.shown).enumerated()), id: \.offset) { i, item in
                        Text(verbatim: "\(i + 1). \(item)").font(.subheadline).textSelection(.enabled)
                    }
                    if !all && turn.items.count > Self.shown {
                        Button { all = true } label: { Label("Show all \(turn.items.count)", systemImage: "chevron.down") }
                            .font(.subheadline).buttonStyle(.plain).foregroundStyle(Color.accentColor)
                    }
                    ForEach(files, id: \.self) { item in file(item) }
                    HStack(spacing: Space.s) {
                        if !text.isEmpty {
                            Button {
                                UIPasteboard.general.string = text
                                Haptics.tick()
                                app.toast = AppModel.Toast(text: String(localized: "Copied"))
                            } label: { Image(systemName: "doc.on.doc").frame(width: 30, height: 28, alignment: .leading) }
                                .accessibilityLabel(Text("Copy"))
                            ShareLink(item: text) { Image(systemName: "square.and.arrow.up").frame(width: 30, height: 28, alignment: .leading) }
                                .accessibilityLabel(Text("Share"))
                        }
                        if again {
                            Button { if app.canRunNow() { app.launch(turn.ask, words: app.threads.current.said) } } label: {
                                Label("Try Again", systemImage: "arrow.clockwise")
                            }
                            .disabled(!canStart)
                        }
                    }
                    .font(.footnote).buttonStyle(.plain).foregroundStyle(.secondary)
                    .padding(.top, 2)
                }
                .font(.body)
                .padding(.horizontal, Space.m + 2).padding(.vertical, Space.s + 2)
                .background(Color(uiColor: .tertiarySystemFill), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                Spacer(minLength: 32)
            }
            .padding(.horizontal, Space.l)
            .sheet(item: $result) { link in ResultSheet(app: app, url: link.url) }
        }
    }

    /// One thing the run saved: its name opens it, the arrow sends it somewhere else.
    private func file(_ item: String) -> some View {
        let url = MemoryFiles.root.appendingPathComponent(item)
        return HStack(spacing: Space.s) {
            Button { result = Link(url: url) } label: {
                Label { Text(verbatim: url.lastPathComponent).lineLimit(1) } icon: {
                    Image(systemName: url.hasDirectoryPath || url.pathExtension.isEmpty ? "folder" : "doc.text")
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            ShareLink(item: url) { Image(systemName: "square.and.arrow.up") }
                .accessibilityLabel(Text("Share"))
        }
        .font(.subheadline.weight(.medium)).buttonStyle(.plain).foregroundStyle(Color.accentColor)
        .padding(.horizontal, Space.m).padding(.vertical, Space.s + 2)
        .background(Palette.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

extension RunReply {
    /// The answer with its inline Markdown (**bold**, `code`, links) drawn, lines kept as written; models often answer
    /// that way and the stars showed (2026-12-08). Text that does not parse stays as it is.
    static func rendered(_ answer: String) -> AttributedString {
        (try? AttributedString(markdown: answer, options: .init(interpretedSyntax: .inlineOnlyPreservingWhitespace)))
            ?? AttributedString(answer)
    }
}
