import Foundation
import NaturalLanguage
import SwiftUI

/// The chat on the first tab: the user says what they want in words (typed or spoken), a text model asks at most one
/// question and writes the intent with its steps, and the user checks it on a card before anything runs. The plan is
/// made here, while talking, so Run starts acting at once (people wait gladly in a conversation and
/// badly after pressing Start).
@MainActor final class IntentChat: ObservableObject {
    @Published private(set) var busy = false
    private unowned let app: AppModel
    private var asking: Task<Answer, Never>?

    init(app: AppModel) { self.app = app }

    /// What came back for the user's words: an intent card, and whether the user already said to run it (they asked
    /// for a saved intent by name, so there is nothing new to check).
    /// card: the intent card shown; saved: it is a saved intent as it is, which the user has not seen in this
    /// chat yet, so it waits for Run even after "just run it".
    struct Answer { var card: ChatNote?; var saved = false }

    /// Adds the user's words and the model's answer to the thread.
    @discardableResult func send(_ words: String, image: String? = nil) async -> Answer {
        let words = words.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !words.isEmpty, !busy else { return Answer() }
        app.threads.note(ChatNote(role: .user, text: words, image: image))
        busy = true
        defer { busy = false }
        let task = Task { await answer() }
        asking = task
        return await task.value
    }

    func cancel() { asking?.cancel() }

    /// The intents the model may pick from: the user's own, runnable ones (a template's blanks are the user's to fill).
    /// The saved intents the chat may offer: the user's own, with no blank left in their words. Any [words] or
    /// 【words】 counts here, also in an older intent that keeps them as text: offered as it is, the agent would type
    /// the bracket text itself ("【日期】买【东西】" into Notes).
    nonisolated static func choices(_ items: [SavedTask]) -> [SavedTask] {
        items.filter { $0.builtin == nil && !$0.unfilled && !IntentStore.unfilled($0.prompt) }
    }

    private func answer() async -> Answer {
        do {
            let saved = Self.choices(app.intents.items)
            // the picture on the newest words goes with them; earlier ones are only mentioned ("[picture]")
            let last = app.threads.current.entries.last
            let image: Data? = { if case .note(let n) = last, n.role == .user { return ChatImages.data(n.image) } else { return nil } }()
            let said: String? = { if case .note(let n) = last, n.role == .user { return n.text } else { return nil } }()
            let writes = said.flatMap(Self.language)
            var reply = Self.parse(try await app.chatReply(system: Self.system(name: app.settings.agentName, saved: saved, writes: writes),
                                                           messages: messages(), image: image))
            guard !Task.isCancelled else { return Answer() }
            var picked = reply.use.flatMap { $0 >= 1 && $0 <= saved.count ? saved[$0 - 1] : nil }
            // a saved intent picked for words with a number it does not have is another task: asked again without the
            // saved ones (2026-12-08: "7 times 8" ran the saved "12 x 3" twice, whatever the prompt said)
            if let chosen = picked, reply.intent == nil, let said, Self.differs(said, from: chosen) {
                DebugLog.write("chat: \"\(chosen.name)\" does not fit the words; asking without saved intents")
                reply = Self.parse(try await app.chatReply(system: Self.system(name: app.settings.agentName, writes: writes),
                                                           messages: messages(), image: image))
                guard !Task.isCancelled else { return Answer() }
                picked = nil
                reply.use = nil
            }
            let card = card(reply, picked: picked)
            if !reply.say.isEmpty {
                app.threads.note(ChatNote(role: .assistant, text: reply.say, options: card == nil ? reply.options : nil))
            }
            guard var card else { return Answer() }
            card.date = Date()  // after what was said: the thread is in date order, and the card was made first
            app.threads.note(card)
            Haptics.tick()
            return Answer(card: card, saved: picked != nil && reply.intent == nil)  // waits for its Run, like a new one
        } catch {
            guard !Task.isCancelled else { return Answer() }
            DebugLog.write("chat: no answer: \(error.localizedDescription)")
            app.threads.note(ChatNote(role: .error, text: error.localizedDescription))
            return Answer()
        }
    }

    /// The card for an answer: a new intent; a saved one as it is (its kept plan as the steps); or a saved one changed,
    /// as a new card.
    private func card(_ reply: Reply, picked: SavedTask?) -> ChatNote? {
        guard var draft = reply.intent else {
            guard let picked else { return nil }
            let plan = app.planCache.entry(for: picked)?.plan ?? ""
            let steps = plan.split(separator: "\n").map { Self.unnumbered(String($0)) }.filter { !$0.isEmpty }
            return ChatNote(role: .draft, draft: IntentDraft(name: picked.name, prompt: picked.prompt, steps: steps,
                                                             icon: picked.icon, color: picked.color, saved: picked.id))
        }
        // A saved intent changed in the chat comes back as a new card (bookmark to keep it), not saved over the old
        // one: its recorded steps and hints would run with the new words. Editing a saved intent's words, with the
        // check of its steps, is on its page (IntentDetailView.savePrompt).
        if let picked {
            draft.icon = draft.icon ?? picked.icon
            draft.color = draft.color ?? picked.color
        }
        return ChatNote(role: .draft, draft: draft)
    }

    /// The last lines of the thread as the model's conversation: cards as their JSON, runs as one "[run]" line.
    private func messages() -> [[String: String]] {
        var out: [[String: String]] = []
        for entry in app.threads.current.entries.suffix(Self.memory) {
            let (role, text): (String, String)
            switch entry {
            case .note(let n):
                switch n.role {
                case .user: (role, text) = ("user", n.text + (n.image == nil ? "" : "\n[picture attached]"))
                case .assistant: (role, text) = ("assistant", n.text)
                case .draft: (role, text) = ("assistant", n.draft.map(Self.json) ?? "")
                case .error: continue
                }
            case .run(let t):
                (role, text) = ("user", "[run] \(t.ask) → \(t.outcome)" + (t.answer.isEmpty ? "" : ": \(t.answer)"))
            }
            guard !text.isEmpty else { continue }
            if out.last?["role"] == role { out[out.count - 1]["content"]! += "\n" + text } else { out.append(["role": role, "content": text]) }
        }
        if out.first?["role"] == "assistant" { out.removeFirst() }
        return out
    }
    /// Lines of the thread the model reads. Not a cap on the chat: older lines stay on screen.
    nonisolated static let memory = 24

    // MARK: - the model's words

    nonisolated static let icons = ["bolt.fill", "message.fill", "phone.fill", "envelope.fill", "cart.fill", "car.fill", "airplane",
                                    "map.fill", "magnifyingglass", "music.note", "play.rectangle.fill", "camera.fill", "photo.fill",
                                    "calendar", "alarm.fill", "note.text", "doc.text.fill", "creditcard.fill", "bag.fill",
                                    "fork.knife", "heart.fill", "flame.fill", "gearshape.fill", "book.fill", "gamecontroller.fill"]

    /// `phone`: the iPhone's language, as its apps show their labels. Without it the model guessed (Chinese labels
    /// and a Chinese search on an English iPhone).
    /// `writes`: the language of the user's newest words, named in English. Without it a fresh English request came
    /// back in Chinese on a phone whose saved intents are Chinese.
    nonisolated static func system(name: String, saved: [SavedTask] = [],
                                   phone: String = Locale.preferredLanguages.first ?? "en", writes: String? = nil) -> String {
        let language = writes.map { "- The user's newest message is in \($0): write \"say\", \"options\", \"name\", \"prompt\" and \"steps\" in \($0), whatever language the saved intents or earlier messages are in." }
            ?? "- Write \"say\", \"options\", \"name\", \"prompt\" and \"steps\" in the language the user writes in."
        let list = saved.isEmpty ? "" : "\n\nSaved intents:\n" + saved.enumerated().map { "\($0 + 1). \($1.name): \($1.prompt)" }.joined(separator: "\n")
        return """
        You are the planning voice of \(name), an agent that operates the user's iPhone by looking at its screen and \
        tapping, typing and swiping like a person. In this chat you do not touch the phone. You turn what the user \
        wants into an intent the agent runs after the user approves it. The user may attach a picture (a screenshot, \
        a photo): read it, and write what the task needs from it into the intent's prompt, because the agent that \
        runs the intent does not see the picture.

        Reply with one JSON object and nothing else:
        {"say": string, "options": [string], "use": number, "intent": {"name": string, "prompt": string, \
        "steps": [string], "minutes": number, "read_only": boolean, "icon": string, "color": string}}

        First decide what the user wants, then answer in that one way:
        - Run something they already saved: when the request is what one of the saved intents below does (by its \
        name, or the same task in other words), give "use" with its number and no "intent". Its card is shown and \
        the user taps Run; "say" is a few words such as "Here it is.". Do this even when they did not say its exact \
        name. When a detail differs (another number, name, place, date or app), it is not that intent: give a new \
        "intent" without "use" (2026-12-08: "7 times 8" ran the saved "12 x 3").
        - Change a saved intent: give "use" with its number and the whole changed "intent". It replaces the saved one.
        - Something new: give "intent" without "use".
        - Not a task: answer in "say" only.

        - When the request is clear enough to act on, give "intent" and one short sentence in "say". Prefer this.
        - Ask only when a wrong guess would do something the user did not want (who to message, which dates, whether \
        to pay). Then leave "intent" out, put one question in "say" and 2 or 3 short answers in "options", worded as \
        the user would say them. Never ask twice in a row, and never ask what the screen will show the agent anyway.
        - When the user says to just run it or to decide yourself, give the intent with sensible choices.
        - When the user asks to change the intent, give the whole intent again with the change.
        - A question the phone's apps can answer (the weather, a price, a train time, the latest message) is something \
        to do: give the intent that finds it on the phone; never say you cannot look it up.
        - When the message is not something to do on the phone (a greeting, a question about you), answer in "say" \
        in a sentence or two, without "intent".
        - "name": a title of at most 30 characters. "prompt": the whole task as one instruction to the agent, complete \
        without this chat, with every detail agreed here. Say what the user wants to have at the end; never add \
        limits the user did not ask for (such as "do not open the details" or "only look at the list"): you have not \
        seen the screen, and the agent may need to open an item, another tab or another page to get it. "steps": 2 \
        to 6 short lines, a likely way there, naming apps and on-screen labels in the iPhone's language (\(phone)); \
        words to search for or type stay in the language the user writes in. No coordinates. They are a sketch: the agent checks them against the screen and changes them. "minutes": an honest \
        estimate. "read_only": true when nothing is sent, paid, posted, deleted or changed. "icon": one of \
        \(icons.joined(separator: ", ")). "color": one of \(IntentTint.names.joined(separator: ", ")).
        - Lines starting with "[run]" are runs the agent already did in this chat, with their result.
        \(language)\(list)
        """
    }

    /// Words with a number the saved intent's name and instruction do not have ("7 times 8" against "12 x 3").
    /// The words cannot be this saved intent: they have a number it does not, or name another app than its words
    /// do ("打开设置，查一下存储空间" is not "打开备忘录记…").
    nonisolated static func differs(_ words: String, from saved: SavedTask) -> Bool {
        let digit = { (c: Character) in c.unicodeScalars.allSatisfy(CharacterSet.decimalDigits.contains) }  // not 一 in 一次
        let numbers = { (text: String) in Set(text.split { !digit($0) }.map(String.init)) }
        if !numbers(words).isSubset(of: numbers(saved.name + " " + saved.prompt)) { return true }
        let app = { (text: String) in AppNames.only(in: text, opened: true) }
        guard let asked = app(words), let its = app(saved.prompt) ?? app(saved.name)
        else { return false }
        return !AppNames.same(asked, its)
    }

    /// The language of a message, named in English ("English", "Chinese"); nil when it is too short to tell.
    nonisolated static func language(_ text: String) -> String? {
        let recognizer = NLLanguageRecognizer()
        recognizer.processString(text)
        guard let found = recognizer.dominantLanguage, found != .undetermined,
              (recognizer.languageHypotheses(withMaximum: 1)[found] ?? 0) >= 0.6 else { return nil }
        return Locale(identifier: "en").localizedString(forLanguageCode: found.rawValue)
    }

    /// `use`: the number of a saved intent (1-based, in the prompt's list) to run as it is, or to change with `intent`.
    struct Reply: Equatable { var say = ""; var options: [String] = []; var intent: IntentDraft?; var use: Int? }

    /// The model's JSON, read leniently: words around it are dropped; no JSON at all is a plain answer.
    nonisolated static func parse(_ text: String) -> Reply {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let open = trimmed.firstIndex(of: "{"), let close = trimmed.lastIndex(of: "}"), open < close,
              let object = try? JSONSerialization.jsonObject(with: Data(trimmed[open...close].utf8)) as? [String: Any]
        else { return Reply(say: trimmed) }
        var reply = Reply(say: (object["say"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines))
        reply.use = (object["use"] as? NSNumber)?.intValue
        reply.options = (object["options"] as? [String] ?? []).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        if let i = object["intent"] as? [String: Any], let prompt = (i["prompt"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
           !prompt.isEmpty {
            let steps = (i["steps"] as? [String] ?? []).map(Self.unnumbered).filter { !$0.isEmpty }
            let name = (i["name"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let icon = i["icon"] as? String, color = i["color"] as? String
            reply.intent = IntentDraft(name: name.isEmpty ? String(prompt.prefix(30)) : name, prompt: prompt, steps: steps,
                                       minutes: (i["minutes"] as? NSNumber)?.intValue, readOnly: i["read_only"] as? Bool,
                                       icon: icon.flatMap { icons.contains($0) ? $0 : nil },
                                       color: color.flatMap { IntentTint.names.contains($0) ? $0 : nil })
        }
        return reply
    }

    /// "1. Open Maps" → "Open Maps": the card numbers the steps itself.
    nonisolated static func unnumbered(_ step: String) -> String {
        let s = step.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let r = s.range(of: #"^\d+[.)、]\s*"#, options: .regularExpression) else { return s }
        return String(s[r.upperBound...])
    }

    nonisolated static func json(_ d: IntentDraft) -> String {
        let object: [String: Any] = ["say": "", "intent": ["name": d.name, "prompt": d.prompt, "steps": d.steps]]
        return (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])).flatMap { String(data: $0, encoding: .utf8) } ?? ""
    }
}

enum LaunchAsk: String, Identifiable {
    case first  // the first run: may I notify you?
    case off    // no Dynamic Island and notifications are off: the run would show nothing
    var id: String { rawValue }
}

extension AppModel {
    /// The chat's model: the free line's own chat (a Manina AI key pays with its plan), else the user's own model
    /// with their key, like every other text call (Settings.client).
    func chatReply(system: String, messages: [[String: String]], image: Data? = nil) async throws -> String {
        if MockMode.on {
            try await Task.sleep(nanoseconds: 900_000_000)
            return #"{"say":"Here is the plan.","intent":{"name":"7 AM daily alarm","prompt":"Set an alarm for 7:00 AM that repeats every day, then save it","steps":["Open Clock › Alarms","Tap + and type 0700","Set Repeat to every day","Tap Save"],"minutes":1,"read_only":false,"icon":"alarm.fill","color":"blue"}}"#
        }
        if settings.provider == .handsyTrial { return try await Trial.shared.chat(system: system, messages: messages, image: image) }
        let transcript = messages.map { ($0["role"] == "user" ? "User: " : "You: ") + ($0["content"] ?? "") }.joined(separator: "\n\n")
        return try await settings.client("planner").chat(system: system, text: transcript, image: image, maxTokens: 1200,
                                                         temperature: 0.3).text
    }

    /// The first thing missing before a run, and the setup page that fixes it.
    var blocker: (text: LocalizedStringKey, page: SetupPage)? {
        if !board.connected { return ("Connect the board", .connect) }
        if board.status?.needsWirelessPointer == true { return ("Pair the Bluetooth pointer", .act) }
        if let status = board.status, status.board != nil, status.inputState == nil { return ("Waiting for the mouse…", .act) }
        if !onDeviceCapture && board.status?.ap != "streaming" { return ("Start Screen Mirroring", .see) }
        if !calibrator.hasValidCalibration { return ("Calibrate the pointer", .act) }
        if !modelReady { return ("Set up the model", .brain) }
        return nil
    }

    /// Run from a button (an intent's ▶, a card's Run): asks about notifications when it must, then starts.
    /// words: what the user wrote, when the task is not their own words (a chat's card: AgentLoop.userWords).
    func launch(_ task: String, intent: SavedTask? = nil, plan: String? = nil, words: String? = nil) {
        Haptics.start()
        pendingLaunch = (task, intent, plan, words)
        Task {
            if !Notifier.asked { launchAsk = .first }
            // asked once: after that a run with notifications off just starts
            else if DeviceScreen.island == nil, intent?.builtin == nil, !UserDefaults.standard.bool(forKey: Self.offAskedKey),
                    await !notifier.allowed() {
                UserDefaults.standard.set(true, forKey: Self.offAskedKey)
                launchAsk = .off
            }
            else { go() }
        }
    }

    /// Why an intent's ▶ cannot run now, for its toast; nil when it can. As on the old Home (2026-12-07): a ▶ that
    /// cannot run says why instead of dimming and doing nothing.
    var notNow: String? {
        if agent.running || startingAgent { return String(localized: "A task is running. Stop it first.") }
        if recorder.busy { return String(localized: "A recording is going. Finish it first.") }
        guard let blocker else { return nil }
        switch blocker.page {
        case .connect: return String(localized: "Connect the board")
        case .see: return String(localized: "Start Screen Mirroring")
        case .brain: return String(localized: "Set up the model")
        default:
            if board.status?.needsWirelessPointer == true { return String(localized: "Pair the Bluetooth pointer") }
            if !calibrator.hasValidCalibration { return String(localized: "Calibrate the pointer") }
            return String(localized: "Waiting for the mouse…")
        }
    }

    /// An intent's ▶ (Intents, Chat's starters), the old Home's rules: a built-in runs at once (it needs no setup), one
    /// that cannot run now says why, a template asks for its blanks for this run only (FillBlanksSheet).
    func play(_ item: SavedTask, fill: (SavedTask) -> Void) {
        if item.builtin != nil { return launch(item.prompt, intent: item) }
        guard canRunNow() else { return }
        if item.unfilled { return fill(item) }
        launch(item.prompt, intent: item)
    }

    /// Whether a run can start now; if not, a toast says why (the old Start button was disabled then).
    func canRunNow() -> Bool {
        guard let why = notNow else { return true }
        Haptics.failure()
        toast = Toast(text: why)
        return false
    }

    /// "Notifications are off" was shown once on this iPhone.
    static let offAskedKey = "askedNotificationsOff"

    func go() {
        guard let (task, intent, plan, words) = pendingLaunch else { return }
        pendingLaunch = nil
        Task { await run(task, intent: intent, plan: plan, words: words) }
    }

    /// The run's one notification on an iPhone without a Dynamic Island (Notifier.progress).
    func progressNote(_ line: String, first: Bool = false) {
        if first { islandless = DeviceScreen.island == nil }
        guard islandless, agent.running || first else { return }
        notifier.progress(title: String(localized: "Working: \(agent.task.isEmpty ? lastTask : agent.task)"),
                          body: first ? String(localized: "Press and hold this for Stop. I'll tell you here when I'm done or need you.")
                                      : String(localized: "Step \(moveCount) · \(line)"),
                          run: runID, first: first)
    }
}
