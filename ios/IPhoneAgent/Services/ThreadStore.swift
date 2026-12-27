import Foundation

/// One run in a chat: what the user asked and how it ended.
struct ChatTurn: Codable, Identifiable, Equatable {
    var id = UUID()
    var date = Date()
    var ask: String
    var run: String  // trace folder name (Runs tab)
    var outcome: String  // done / failed / stopped / error
    var answer: String
    var items: [String] = []  // the notebook's items and notes
    var folder: String?  // where the run kept its notes and files (from Documents)
    var summary = ""  // what was done and what is left (ChatContext.stopSummary)
    var stats: String?  // steps · time · AI calls · tokens
    var title: String?  // a few words for a long ask (ThreadStore.namer)

    /// What the run said back, unless it only repeats the task ("Done: <task>").
    var said: String? {
        let a = answer.trimmingCharacters(in: .whitespacesAndNewlines)
        return a.isEmpty || [ask, "Done: " + ask, String(localized: "Done: \(ask)")].contains(a) ? nil : a
    }
}

/// A chat line that is not a run: what the user said, what the planner answered, an intent it drafted (IntentChat).
struct ChatNote: Codable, Identifiable, Equatable {
    enum Role: String, Codable { case user, assistant, draft, error }
    var id = UUID()
    var date = Date()
    var role: Role
    var text = ""
    var options: [String]?  // an assistant's question: answers to tap
    var draft: IntentDraft?
    var image: String?  // a picture attached to the user's words (ChatImages)
}

/// An intent written in the chat, before it runs: checked and edited on its card, kept as a SavedTask once bookmarked.
struct IntentDraft: Codable, Equatable {
    var name: String
    var prompt: String
    var steps: [String]
    var minutes: Int?
    var readOnly: Bool?
    var icon: String?
    var color: String?
    var saved: UUID?  // the SavedTask it was bookmarked as

    /// The run's plan (AgentLoop.cachedPlan): the steps as a numbered list.
    var plan: String {
        steps.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
            .enumerated().map { "\($0.offset + 1). \($0.element)" }.joined(separator: "\n")
    }
}

struct ChatThread: Codable, Identifiable, Equatable {
    var id = UUID()
    var title: String?  // a few words from the line's model; without it, the first words (ThreadStore.title)
    var turns: [ChatTurn] = []
    var notes: [ChatNote]?  // nil in threads from before the chat

    /// Notes and runs in the order they happened.
    enum Entry: Identifiable, Equatable {
        case note(ChatNote), run(ChatTurn)
        var id: UUID { switch self { case .note(let n): return n.id; case .run(let t): return t.id } }
        var date: Date { switch self { case .note(let n): return n.date; case .run(let t): return t.date } }
    }
    var entries: [Entry] { ((notes ?? []).map(Entry.note) + turns.map(Entry.run)).sorted { $0.date < $1.date } }
    /// What the user wrote in this chat: a run started here takes only these as the user's own words
    /// (AgentLoop.userWords), not the task the chat's model wrote from them.
    var said: String { (notes ?? []).filter { $0.role == .user }.map(\.text).joined(separator: "\n") }
}

/// The current chat on the Agent tab: each run is one turn, and the next task sees the earlier turns
/// (ChatContext), so "now do the second one too" works. Chats are saved in Documents/threads/<id>.json.
@MainActor final class ThreadStore: ObservableObject {
    @Published private(set) var current = ChatThread() { didSet { if current != oldValue { entries = current.entries } } }
    /// current.entries, merged and sorted once per change: the chat reads it several times a redraw (2026-12-08).
    private(set) var entries: [ChatThread.Entry] = []
    let folder: URL

    /// A chat left this long ago is not opened again at launch: the app starts on a new one (it stays in the
    /// sidebar). The old Home kept adding every run to one chat, and Chat opened on a month of cards.
    static let freshAfter: TimeInterval = 6 * 3600

    init(folder: URL? = nil, now: Date = Date()) {
        self.folder = folder ?? FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("threads")
        if let latest = try? FileManager.default.contentsOfDirectory(at: self.folder, includingPropertiesForKeys: [.contentModificationDateKey])
            .filter({ $0.pathExtension == "json" })
            .max(by: { Self.modified($0) < Self.modified($1) }),
           let data = try? Data(contentsOf: latest), let thread = try? JSONDecoder().decode(ChatThread.self, from: data),
           now.timeIntervalSince(thread.entries.last?.date ?? Self.modified(latest)) < Self.freshAfter {
            current = thread
        }
        entries = current.entries  // didSet does not run in init
    }

    /// Back in front after `freshAfter` with nothing going: a new chat, as at launch.
    func freshIfIdle(now: Date = Date()) {
        guard let last = current.entries.last?.date, now.timeIntervalSince(last) >= Self.freshAfter else { return }
        newChat()
    }

    /// A few words for a chat or a long ask, from the line's model. Nil (no line, not agreed,
    /// busy, offline) leaves the first words, as before.
    var namer: ((_ text: String, _ kind: String) async -> String?)?
    /// Words this short are a title already.
    static let wordy = 24
    private var naming: Set<UUID> = []

    func append(_ turn: ChatTurn) {
        current.turns.append(turn)
        save()
        nameChat()
        // a run from an intent card is shown under the card's name
        let onCard = current.notes?.contains { $0.draft?.prompt == turn.ask } ?? false
        if !onCard { name(turn.id, turn.ask, "run") { thread, title in
            if let i = thread.turns.firstIndex(where: { $0.id == turn.id }) { thread.turns[i].title = title }
        } }
    }

    func note(_ note: ChatNote) {
        current.notes = (current.notes ?? []) + [note]
        save()
        nameChat()
    }

    private func nameChat() {
        guard current.title == nil, let seed = Self.title(current) else { return }
        name(current.id, seed, "chat") { thread, title in thread.title = title }
    }

    /// Asks once at a time per chat or run; the answer is kept when that chat is still the open one.
    private func name(_ id: UUID, _ text: String, _ kind: String, set: @escaping (inout ChatThread, String) -> Void) {
        guard let namer, text.count > Self.wordy, !naming.contains(id) else { return }
        let chat = current.id
        naming.insert(id)
        Task {
            let title = await namer(text, kind)
            naming.remove(id)
            guard let title, !title.isEmpty, chat == current.id else { return }
            set(&current, title)
            save()
        }
    }

    /// A card edited in place (its steps, its bookmark).
    func update(_ note: ChatNote) {
        guard let i = current.notes?.firstIndex(where: { $0.id == note.id }), current.notes?[i] != note else { return }
        current.notes?[i] = note
        save()
    }

    func newChat() { current = ChatThread() }

    /// One saved chat in the history list.
    struct Summary: Identifiable, Equatable {
        let id: UUID
        let title: String
        let date: Date
        let runs: Int
        let lastOutcome: String?
    }

    /// Every saved chat with something in it, newest first.
    func history() -> [Summary] {
        let files = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        return files.filter { $0.pathExtension == "json" }.compactMap { url -> Summary? in
            guard let data = try? Data(contentsOf: url), let thread = try? JSONDecoder().decode(ChatThread.self, from: data),
                  let title = Self.title(thread) else { return nil }
            return Summary(id: thread.id, title: title, date: thread.entries.last?.date ?? Self.modified(url),
                           runs: thread.turns.count, lastOutcome: thread.turns.last?.outcome)
        }.sorted { $0.date > $1.date }
    }

    /// What a chat is called: its name from the line's model, else the first thing the user said or ran. Nil for an
    /// empty one.
    static func title(_ thread: ChatThread) -> String? {
        if let title = thread.title, !title.isEmpty { return title }
        for entry in thread.entries {
            switch entry {
            case .note(let n) where n.role == .user && !n.text.isEmpty: return n.text
            case .note(let n) where n.role == .draft: if let name = n.draft?.name, !name.isEmpty { return name }
            case .run(let t) where !t.ask.isEmpty: return t.ask
            default: continue
            }
        }
        return nil
    }

    /// The user's own name for a chat (the sidebar's Rename); an empty one goes back to the first words. A chat
    /// that is not the open one keeps its file date: the newest file is the chat the app opens on.
    func rename(_ id: UUID, to title: String) {
        let title = title.trimmingCharacters(in: .whitespacesAndNewlines)
        if id == current.id {
            current.title = title.isEmpty ? nil : title
            return save()
        }
        let url = file(id), date = Self.modified(url)
        guard let data = try? Data(contentsOf: url), var thread = try? JSONDecoder().decode(ChatThread.self, from: data) else { return }
        thread.title = title.isEmpty ? nil : title
        guard let out = try? JSONEncoder().encode(thread), (try? out.write(to: url, options: .atomic)) != nil else { return }
        try? FileManager.default.setAttributes([.modificationDate: date], ofItemAtPath: url.path)
    }

    /// Goes back to a saved chat. False when its file is gone.
    @discardableResult func open(_ id: UUID) -> Bool {
        guard id != current.id else { return true }
        guard let data = try? Data(contentsOf: file(id)), let thread = try? JSONDecoder().decode(ChatThread.self, from: data) else { return false }
        current = thread
        return true
    }

    func delete(_ id: UUID) {
        try? FileManager.default.removeItem(at: file(id))
        if id == current.id { current = ChatThread() }
    }

    private func file(_ id: UUID) -> URL { folder.appendingPathComponent(id.uuidString + ".json") }

    private func save() {
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        if let data = try? JSONEncoder().encode(current) {
            try? data.write(to: file(current.id), options: .atomic)
        }
    }

    private static func modified(_ url: URL) -> Date {
        (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
    }
}
