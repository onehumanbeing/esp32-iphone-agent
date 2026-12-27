import Foundation
import UIKit
import UserNotifications

#if DEBUG
/// Explicit developer input, separate from UserDefaults' temporary argument overrides.
struct ModelLaunchConfiguration {
    let baseURL: String
    let model: String
    let apiKey: String
    let extraBody: String

    enum ParseError: LocalizedError {
        case arguments, endpoint, extraBody
        var errorDescription: String? {
            switch self {
            case .arguments: return "Use -llm-base-url and -llm-model together, once each, with nonempty values. The optional -llm-extra-body must also have one value and appear only once."
            case .endpoint: return "The model endpoint must be an HTTP or HTTPS URL with a host and no credentials, query, or fragment."
            case .extraBody: return "The extra request body must be a valid JSON object."
            }
        }
    }

    static func parse(_ args: [String], environment: [String: String] = [:]) throws -> Self? {
        let flags = ["-llm-base-url", "-llm-model"]
        let extraFlag = "-llm-extra-body"
        guard (flags + [extraFlag]).contains(where: args.contains) else { return nil }
        func value(_ flag: String) throws -> String {
            let positions = args.indices.filter { args[$0] == flag }
            guard positions.count == 1, let index = positions.first, index + 1 < args.count else {
                throw ParseError.arguments
            }
            let value = args[index + 1].trimmingCharacters(in: .whitespacesAndNewlines)
            guard !value.isEmpty, !value.hasPrefix("-") else { throw ParseError.arguments }
            return value
        }
        let baseURL = try value(flags[0]), model = try value(flags[1])
        guard let parts = URLComponents(string: baseURL), let url = parts.url,
              ["http", "https"].contains(parts.scheme?.lowercased() ?? ""),
              let host = url.host, !host.isEmpty, !host.contains(where: { $0.isWhitespace }),
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil else {
            throw ParseError.endpoint
        }
        var extraBody = "{}"
        if args.contains(extraFlag) {
            let raw = try value(extraFlag)
            guard let object = (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [String: Any],
                  let data = try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys, .withoutEscapingSlashes]) else {
                throw ParseError.extraBody
            }
            extraBody = String(decoding: data, as: UTF8.self)
        }
        return Self(baseURL: baseURL, model: model,
                    apiKey: environment["IA_LLM_API_KEY"]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "",
                    extraBody: extraBody)
    }
}
#endif

/// Drive the app without touching the phone, for development:
///   iphoneagent://run?task=<urlencoded>   iphoneagent://calibrate   iphoneagent://stop
///   iphoneagent://bench?kb=256             iphoneagent://snap
///   iphoneagent://intent?name=<n>&prompt=<p>  (adds a saved intent at the top)
///   iphoneagent://probe?label=board          (Settings › Developer › Input probe, docs/input-probe.md)
///   iphoneagent://tab?name=runs              (a tab: agent, intents, runs, files, settings)
///   iphoneagent://say?text=<urlencoded>      (words into the chat, as if typed and sent)
///   iphoneagent://display?try=1040x720,1440x1000   (Debug: advertise each size for one mirroring session, log what
///                                                  iOS streams, then go back to the default; ?reset=1 stops)
/// or launch arguments: -run "<task>", -say "<words>", -tab <name>, -calibrate, -manualcal, -bench 256, -snap, -probe [label] (Debug also -harness-ota <dir>, HarnessOTA.swift; -hid "<cmd>; …")
/// (e.g. `xcrun devicectl device process launch --device <id> <bundle id> -run "Open Clock"`).
/// Commands that need the board wait up to 30 s for it (and mirroring, for a run) before giving up.
/// The URL commands exist in Debug builds only: in a release any web page could open them.
extension AppModel {
    /// True when the URL was a debug command (iphoneagent://run/<id> from the Live Activity is not).
    @discardableResult
    func handleDebug(_ url: URL) -> Bool {
        #if !DEBUG
        return false
        #endif
        guard url.scheme == "iphoneagent", let host = url.host else { return false }
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        func arg(_ name: String) -> String? { query.first { $0.name == name }?.value }
        switch host {
        case "run":
            guard let task = arg("task"), !task.isEmpty else { return false }
            debugCommand("run", task: task)
        case "calibrate", "stop", "snap":
            debugCommand(host)
        case "status":
            say(statusSummary)
        case "probe":
            openInputProbe(label: arg("label"))
        case "intent":
            guard let prompt = arg("prompt"), !prompt.isEmpty else { return false }
            if let old = arg("replace"), !old.isEmpty {  // intents with this name, or whose words start with it, go first
                intents.items.filter { $0.name == old || $0.prompt.hasPrefix(old) }.forEach { intents.delete($0.id) }
            }
            intents.add(name: arg("name") ?? "", prompt: prompt)
        case "line":  // iphoneagent://line?free=1: runs go out on the free line (the Manina AI key kept, off); free=0: on the key
            Trial.shared.setKeyOn(arg("free") != "1")
        case "say":  // iphoneagent://say?text=…: words into the chat, as if typed and sent (filming, harness)
            guard let words = arg("text"), !words.isEmpty else { return false }
            review = nil
            tab = .agent
            Task { await chat.send(words) }
        case "tab":  // iphoneagent://tab?name=runs|files|settings|agent: a tab, for filming the app after a run
            let name = arg("name") ?? ""
            guard let tab = ["agent": AppTab.agent, "intents": .intents, "runs": self.tab, "files": .runs, "results": .runs,
                             "chats": self.tab, "settings": self.tab][name]
            else { return false }
            review = nil  // a run's review covers the tabs
            self.tab = tab
            if let part = ActivityPart(rawValue: name) { activityPart = part }
            if let part = SidebarPart(rawValue: name) { sidebarPart = part }
            showSidebar = SidebarPart(rawValue: name) != nil
            showSettings = name == "settings"
        case "callguide":  // shows the call setup guide before calls again (undoes Don't Show Again)
            CallGuide.seen = false
        case "bench":
            debugCommand("bench", kb: Int(arg("kb") ?? "") ?? 256)
        case "tree":
            guard let source = arg("source").flatMap(TreeSource.init(rawValue:)) else { return false }
            setTreeSource(source)
        #if DEBUG
        case "display":
            startDisplayTrial(arg("reset") != nil ? [] : (arg("try") ?? "").split(separator: ",").compactMap {
                let p = $0.split(separator: "x").compactMap { Int($0) }
                return p.count == 2 ? (p[0], p[1]) : nil
            })
        #endif
        default:
            return false
        }
        return true
    }

    /// A line from the Mac harness, relayed by the board: "run <task>", "calibrate", "stop", "bench <kb>",
    /// "snap", "status", "log <n>", "mode <m>", "audio", "audiotest <lang>", "ota [dir]" or "probe [label|save|close]".
    func handleAppCommand(_ line: String) {
        let parts = line.split(separator: " ", maxSplits: 1).map(String.init)
        let name = parts.first ?? "", rest = parts.count > 1 ? parts[1] : ""
        switch name {
        case "run" where !rest.isEmpty: debugCommand("run", task: rest)
        case "calibrate", "stop", "snap", "manualcal": debugCommand(name)
        case "bench": debugCommand("bench", kb: Int(rest) ?? 256)
        case "status": say(statusSummary)
        case "audio": say(audio.summary + (audio.heard().isEmpty ? "" : "\n" + audio.heard()))  // the phone audio the agent hears
        case "audiotest":  // says a phrase twice over mirroring, then reports what the app heard
            let language = AudioTest.phrases[rest] != nil ? rest : "en-US"
            homeHint = AudioTest.phrases[language]  // on screen, for Second language › Automatic
            Task { [weak self] in
                let streaming = self?.feed.streamOn ?? false  // idle on Home, no frames come: the screen can't be read
                if !streaming { try? await self?.feed.stream(true) }
                for _ in 0..<3 where SpeechLanguages.second != language {  // a frame showing the phrase (the first may be old)
                    _ = await self?.feed.fresh(since: now() + 0.5, timeout: 2)
                    await self?.audio.followScreen(verbose: true)
                }
                await AudioTest.run(language)
                if !streaming { try? await self?.feed.stream(false) }
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                guard let self else { return }
                self.homeHint = nil
                self.say(self.audio.summary + "\n" + self.audio.heard(within: 60))
            }
        case "log": relayHistory(Int(rest) ?? 50)
        #if DEBUG
        case "kbtest":  // "kbtest <after s> <count> <text>": text into the focused field through the Manina keyboard
            let args = rest.split(separator: " ", maxSplits: 2).map(String.init)
            guard args.count == 3, let after = Double(args[0]), let count = Int(args[1]) else { return say("kbtest <after> <count> <text>") }
            ManinaKeyboardLink.test(text: args[2], after: after, count: count) { [weak self] in self?.say($0) }
        #endif
        case "probe": inputProbeCommand(rest)
        case "ota":  // a test build staged in Documents/<rest or firmware>, sent over Wi-Fi like Update Board does
            if !rest.isEmpty { Firmware.localDir = rest }
            Task { [weak self] in
                guard let self else { return }
                await self.firmware.check()
                if let blocker = self.firmware.blocker { return self.say("ota: \(blocker)") }
                guard let release = self.firmware.release else { return self.say("ota: no release found") }
                self.say("ota: installing \(release.version)")
                self.firmware.install()
            }
        #if DEBUG
        case "treebench": treeBench(Int(rest) ?? 30)
        #endif
        case "mode":
            if let mode = FrameMode(rawValue: rest) { setFrameMode(mode) } else { say("frame mode: \(FrameMode.current.rawValue)") }
        default: say("debug: unknown app command \"\(line.prefix(40))\"")
        }
    }

    /// "app log <n>": the last n debug.log lines to the harness, paced under the relay's rate limit; a line
    /// is retried while the link is busy.
    func relayHistory(_ n: Int) {
        let lines = DebugLog.tail(min(n, 2000))
        Task { [weak self] in
            for line in lines {
                for _ in 0..<20 {
                    guard let self, self.board.connected else { return }
                    if self.board.commands.relayLog("hist " + line) { break }
                    try? await Task.sleep(nanoseconds: 60_000_000)
                }
                try? await Task.sleep(nanoseconds: 110_000_000)
            }
        }
    }

    /// One line: board, mirroring, calibration, model and run.
    var statusSummary: String {
        let s = board.status
        let boardText = board.connected ? "connected input \(s?.inputState ?? "-") ap \(s?.ap ?? "-") sta \(s?.sta.map(String.init) ?? "-")"
            : "not connected"
        let mirror = feed.live ? String(format: "live %.2f", feed.aspect) : "off"
        let cal = pointer.absolute ? "absolute" : pointer.span.map { "\($0.w)x\($0.h) " + (pointer.quality.map { String(format: "±%.1f%%", $0 * 100) } ?? "?") }
            ?? "none"
        let model = settings.isConfigured ? (settings.currentModel ?? "auto") : "not set"
        let run = agent.running ? "running step \(agent.steps.count)" : "idle"
        return "status: frames \(FrameMode.current.rawValue); board \(boardText); mirroring \(mirror); calibration \(cal) (\(calibrator.phase)); "
            + "model \(model); run \(run); screen \(Int(DeviceScreen.size.width))x\(Int(DeviceScreen.size.height))"
    }

    /// Debug: -tree-source device|server, iphoneagent://tree?source=device (Settings › Developer › Tree source).
    func setTreeSource(_ source: TreeSource) {
        TreeSource.set(source)
        say("debug: tree source \(source.rawValue) (next run)")
    }

    /// Launch arguments, once at startup.
    func handleLaunchArguments(_ args: [String] = ProcessInfo.processInfo.arguments) {
        func value(after flag: String) -> String? {
            guard let i = args.firstIndex(of: flag), i + 1 < args.count else { return nil }
            return args[i + 1]
        }
        #if DEBUG
        do {
            if try settings.importLaunchConfiguration(arguments: args, environment: ProcessInfo.processInfo.environment) {
                say("debug: model configuration imported")
            }
        } catch {
            say("debug: model configuration rejected: \(error.localizedDescription)")
            return  // never run a requested test against a stale endpoint after an invalid import
        }
        // -free-line: back to the free line after an imported endpoint (release suites compare free-line runs)
        if args.contains("-free-line") {
            settings.selectProvider(.handsyTrial)
            say("debug: free line selected")
        }
        // Provider keys for a test phone: IA_KEY_<provider rawValue> in the launch environment, stored under
        // that provider's endpoint like a key typed in Settings. Values are never logged.
        let env = ProcessInfo.processInfo.environment
        let keyed = ModelProvider.allCases.filter { p in
            guard !p.baseURL.isEmpty, let key = env["IA_KEY_" + p.rawValue]?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !key.isEmpty else { return false }
            Keychain.set(key, for: "llm-endpoint-" + p.baseURL)
            return true
        }
        if !keyed.isEmpty { say("debug: keys stored for " + keyed.map(\.title).joined(separator: ", ")) }
        // -import-intents <file>: a .intent file copied into Documents (devicectl), imported like an opened file
        if let name = value(after: "-import-intents"), !name.contains("/"),
           let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first {
            importIntents(docs.appendingPathComponent(name))
        }
        if args.contains("-delete-intent") {
            guard args.filter({ $0 == "-delete-intent" }).count == 1,
                  let raw = value(after: "-delete-intent"), let id = UUID(uuidString: raw) else {
                say("debug: intent deletion rejected; provide one valid saved intent UUID")
                return
            }
            if intents.item(id) != nil {
                intents.delete(id)
                say("debug: saved intent deleted")
            } else {
                say("debug: saved intent already absent")
            }
        }
        // -free-traces-through <run>: trace folders up to that run name (inclusive) go, once the harness has archived
        // them (Debug builds never prune, and the 13 Pro filled up: 2026-12-02). The newest run always stays.
        if let last = value(after: "-free-traces-through"), last.count == 15 {
            let fm = FileManager.default
            let folders = ((try? fm.contentsOfDirectory(at: traces.root, includingPropertiesForKeys: nil)) ?? [])
                .filter(\.hasDirectoryPath).sorted { $0.lastPathComponent > $1.lastPathComponent }
            let gone = folders.dropFirst().filter { $0.lastPathComponent <= last }
                .filter { (try? fm.removeItem(at: $0)) != nil }
            say("debug: freed \(gone.count) trace folders through \(last)")
            runs.reload()
        }
        if let requested = value(after: "-setup"),
           let page = ["connect": SetupPage.connect, "act": .act, "brain": .brain][requested] { setupPage = page }
        if args.contains("-test-model") { Task { await pingLLM() } }
        if let dir = value(after: "-harness-ota") { harnessOTA(dir) }  // harness/fw.sh
        if let commands = value(after: "-hid") { harnessHID(commands) }  // harness/hid.sh
        if let spec = value(after: "-kbtest") { handleAppCommand("kbtest " + spec) }  // "-kbtest '8 4 text'" (exp keyboard)
        if let source = value(after: "-tree-source").flatMap(TreeSource.init(rawValue:)) { setTreeSource(source) }
        if args.contains("-treebench") { treeBench(Int(value(after: "-treebench") ?? "") ?? 30) }
        #endif
        #if DEBUG || HARNESS
        handleHarnessArguments(args)
        #endif
        if let task = value(after: "-run") { debugCommand("run", task: task) }
        if args.contains("-calibrate") { debugCommand("calibrate") }
        if let words = value(after: "-say") { tab = .agent; Task { await chat.send(words) } }  // the chat, as if typed and sent
        if let name = value(after: "-tab"), let url = URL(string: "iphoneagent://tab?name=\(name)") { handleDebug(url) }
        if args.contains("-manualcal") { debugCommand("manualcal") }  // "Tap the pointer yourself" on the board
        if args.contains("-stop") { debugCommand("stop") }
        // harness/answer.sh: the run's question (confirm or help) answered as a tap on Yes / No / Stop would, the app
        // left in the background (a debug URL brings it to the front, over the screen the question is about)
        if let word = value(after: "-answer"), let choice = ["yes": AgentLoop.HelpChoice.resume, "no": .skip, "stop": .stop][word] {
            say(helpWait == nil ? "debug: answer \(word): no question waiting" : "debug: answer \(word)")
            answerHelp(choice)
        }
        if args.contains("-pause") || args.contains("-continue") {  // harness/ctl.sh: hold the run while the Mac looks into a step
            if !agent.running { DebugLog.write("run: not running") }
            args.contains("-pause") ? pause() : unpause()
        }
        if args.contains("-bench") { debugCommand("bench", kb: Int(value(after: "-bench") ?? "") ?? 256) }
        if args.contains("-snap") { debugCommand("snap") }
        if args.contains("-probe") {
            let label = value(after: "-probe")
            openInputProbe(label: label?.hasPrefix("-") == false ? label : nil)
        }
        if let v = value(after: "-listen") {  // harness: Settings › Listen to phone audio
            UserDefaults.standard.set(v == "on", forKey: ListenSetting.key)
            setListening(v == "on")
            say("harness: listen \(v == "on" ? "on" : "off")")
        }
        #if DEBUG
        if let host = value(after: "-harness-host") { HarnessLink.shared.use(host: host) }  // harness/live.py's address
        // harness: a notification banner now, to test reading the screen under one (HanTyper.waitOutBanner)
        if args.contains("-test-banner") {
            let content = UNMutableNotificationContent()
            content.title = "Harness"
            content.body = "A test banner over the top of the screen"
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "harness-banner-\(UUID())", content: content, trigger: nil))
            say("debug: test banner posted")
        }
        #endif
        // harness: a saved plan for an intent, from Documents/<file> {"intent": "<name>", "plan": "..."}, read back
        if let name = value(after: "-save-plan"), !name.contains("/"),
           let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first,
           let data = try? Data(contentsOf: docs.appendingPathComponent(name)),
           let json = try? JSONSerialization.jsonObject(with: data) as? [String: String],
           let plan = json["plan"], let intent = intents.items.first(where: { $0.name == json["intent"] }) {
            planCache.save(plan, for: intent, run: "harness")
            say("harness: plan for \"\(intent.name)\" " + (planCache.entry(for: intent) != nil ? "saved" : "not saved"))
        }
        // harness: drop an intent's learned steps (by name); the next run goes to the model and learns them again
        if let name = value(after: "-forget-steps"), var item = intents.items.first(where: { $0.name == name }) {
            (item.steps, item.previousSteps, item.learnedFrom) = (nil, nil, nil)
            intents.upsert(item)
            say("harness: steps of \"\(name)\" " + ((intents.item(item.id)?.steps ?? []).isEmpty ? "forgotten" : "still there"))
        }
        if let v = value(after: "-ask") {  // harness: Settings › Ask before (payments / risky / never), read back
            if let mode = AskMode(rawValue: v) { UserDefaults.standard.set(mode.rawValue, forKey: AskMode.key) }
            say("harness: ask mode \(AskMode.current.rawValue)")
        }
        if let lang = value(after: "-audiotest") { handleAppCommand("audiotest " + lang) }  // harness: Settings › Developer › Audio test
        if args.contains("-audio") { say(audio.summary + (audio.heard().isEmpty ? "" : "\n" + audio.heard())) }
    }

    private func debugCommand(_ name: String, task: String = "", kb: Int = 256) {
        say("debug: \(name)\(task.isEmpty ? "" : " \"\(task)\"")\(name == "bench" ? " \(kb) KB" : "")")
        Task { [weak self] in
            guard let self else { return }
            switch name {
            case "stop":
                await stopAgent(by: "debug")
                // harness/run.sh starts the next task on this line: the stopped run's late "finished:" ended the next one
                let deadline = now() + 15
                while (agent.running || startingAgent), now() < deadline { try? await Task.sleep(nanoseconds: 200_000_000) }
                say("debug: stopped")
            case "run":
                guard await waitReady(mirroring: true) else { return say("debug: run not started, board/mirroring not ready in 30 s") }
                guard !agent.running else { return say("debug: a run is already going") }
                tab = .agent
                // the intent with these words, so a harness run reuses its plan and learned steps like a tap on it
                let intent = intents.items.first { $0.prompt == task }
                if let intent { say("debug: run as the intent \"\(intent.name)\"") }
                await run(task, intent: intent)
            case "calibrate":
                guard await waitReady(mirroring: false) else { return say("debug: board not ready in 30 s") }
                calibrator.calibrate()
            case "manualcal":
                guard await waitReady(mirroring: false) else { return say("debug: board not ready in 30 s") }
                calibrator.debugManual()
            case "bench":
                guard await waitReady(mirroring: false) else { return say("debug: board not ready in 30 s") }
                await bench(kb: kb)
            case "snap":
                guard await waitReady(mirroring: true) else { return say("debug: mirroring not ready in 30 s") }
                await snapTest()
            default:
                break
            }
        }
    }

    #if DEBUG || HARNESS
    /// harness/lib.sh drops `Documents/developer/harness-inbox/<time>.json` = ["-run", "<task>"] (launch arguments): iOS
    /// often restores the app for Bluetooth first, and devicectl's launch then only brings it to the front, without
    /// the arguments. Checked every second; each file is handled once and removed.
    func readHarnessInbox() {
        let dir = FilesLayout.developer.appendingPathComponent("harness-inbox")
        guard let names = try? FileManager.default.contentsOfDirectory(atPath: dir.path) else { return }
        for name in names.sorted() where name.hasSuffix(".json") {
            let file = dir.appendingPathComponent(name)
            let args = (try? Data(contentsOf: file)).flatMap { try? JSONDecoder().decode([String].self, from: $0) }
            // half written (the Mac's copy still going): read it again next second, not drop it (2026-11-26: a
            // -run read mid-copy was "unreadable" and removed, and the run waited 10 minutes for nothing)
            let written = (try? FileManager.default.attributesOfItem(atPath: file.path))?[.modificationDate] as? Date
            if args == nil, let written, Date().timeIntervalSince(written) < 10 { continue }
            try? FileManager.default.removeItem(at: file)
            guard let args else { say("harness: unreadable \(name)"); continue }
            say("harness: \(name)")
            handleLaunchArguments(["harness"] + args)
        }
    }
    #endif

    #if DEBUG
    /// harness/live.py on the Mac: the same commands as the inbox, over the network (HarnessLink).
    func startHarnessLink() {
        HarnessLink.shared.onCommand = { [weak self] args in
            self?.say("harness: live \(args.first ?? "")")
            self?.handleLaunchArguments(["harness"] + args)
        }
        HarnessLink.shared.start()
    }

    /// "-treebench n" / app command "treebench n": the on-device tree (UITree) of the mirrored frame n times
    /// ~1 s apart, at the model's 540-wide copy and at the full stream frame, then p50/p90 of total/ocr/cv ms
    /// into debug.log. No run, no taps. Without mirroring it uses Documents/treebench/*.jpg (still frames
    /// copied in with devicectl) and says so. cpu = the app's CPU time during a build (all its threads).
    func treeBench(_ n: Int) {
        Task { [weak self] in
            guard let self else { return }
            let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("treebench")
            let live = await waitReady(mirroring: true, timeout: 10)
            let streaming = feed.streamOn
            if live && !streaming { try? await feed.stream(true) }
            if live { _ = await feed.fresh(since: now(), timeout: 3) }
            let stills = live ? [] : ((try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [])
                .filter { $0.pathExtension == "jpg" }.sorted { $0.path < $1.path }.compactMap { try? Data(contentsOf: $0) }
            guard live || !stills.isEmpty else { return say("treebench: no mirroring and no Documents/treebench/*.jpg") }
            UIApplication.shared.isIdleTimerDisabled = true  // auto-lock suspends the app mid-bench
            defer { UIApplication.shared.isIdleTimerDisabled = false }
            say("treebench: \(n) builds on \(live ? "live mirrored frames" : "\(stills.count) still frames (no mirroring)"), "
                + "thermal \(ProcessInfo.processInfo.thermalState.rawValue)")
            var stats: [String: [(tree: UITree, cpu: Double)]] = [:]
            var idle: [Double] = []
            for i in 0..<n {
                guard let frame = live ? feed.frame : stills[i % stills.count] else { continue }
                let small = ModelImage.shrink(frame)
                for (name, jpeg) in [("model", small), ("full", frame)] where name == "model" || small != frame {
                    let c0 = Self.cpuSeconds()
                    let made = await Task.detached(priority: .userInitiated) { await UITree.build(jpeg: jpeg, cache: nil) }.value  // every build runs Vision
                    let cpu = Self.cpuSeconds() - c0
                    guard let tree = made else { continue }
                    stats[name, default: []].append((tree, cpu))
                    DebugLog.write("treebench \(i + 1)/\(n) \(name) " + tree.timingLine
                                   + String(format: ", cpu %.0f ms (%.0f%% of one core)", cpu * 1000, cpu / max(tree.totalSeconds, 1e-6) * 100))
                }
                let c0 = Self.cpuSeconds(), t0 = now()
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                idle.append((Self.cpuSeconds() - c0) / max(now() - t0, 1e-6))
            }
            if live && !streaming { try? await feed.stream(false) }
            func pct(_ xs: [Double]) -> String {
                let s = xs.sorted()
                guard !s.isEmpty else { return "-" }
                return String(format: "p50 %.0f p90 %.0f max %.0f", s[s.count / 2], s[min(s.count - 1, s.count * 9 / 10)], s.last!)
            }
            for name in ["model", "full"] {
                guard let r = stats[name], let t = r.first?.tree else { continue }
                say("treebench \(name) \(t.w)x\(t.h), \(r.count) builds: total \(pct(r.map { $0.tree.totalSeconds * 1000 })) ms; "
                    + "ocr \(pct(r.map { $0.tree.ocrSeconds * 1000 })); cv \(pct(r.map { $0.tree.cvSeconds * 1000 })); "
                    + "elements \(pct(r.map { Double($0.tree.elements.count) })); "
                    + "compact \(pct(r.map { Double($0.tree.candidates.filter { $0.role != "container" }.count) })); "
                    + "cpu ms \(pct(r.map { $0.cpu * 1000 }))")
            }
            say("treebench: done; idle app cpu between builds \(pct(idle.map { $0 * 100 }))% of one core, "
                + "thermal \(ProcessInfo.processInfo.thermalState.rawValue)")
        }
    }

    /// The app's CPU time so far (user + system, all threads).
    nonisolated static func cpuSeconds() -> Double {
        var u = rusage()
        getrusage(RUSAGE_SELF, &u)
        return Double(u.ru_utime.tv_sec + u.ru_stime.tv_sec) + Double(u.ru_utime.tv_usec + u.ru_stime.tv_usec) / 1e6
    }

    /// Raw board commands ("key ctrl+space; type abc"), one after another, each reply logged: harness experiments.
    private func harnessHID(_ commands: String) {
        Task { [weak self] in
            guard let self else { return }
            // `hidmode` (a --dual-hid board) needs only the link: in BLE mode before the pointer pairs, the input
            // is never ready, and this is how it goes back to USB.
            if commands.hasPrefix("hidmode") {
                let deadline = now() + 30
                while !board.connected && now() < deadline { try? await Task.sleep(nanoseconds: 500_000_000) }
                guard board.connected else { return say("harness hid: board not ready in 30 s") }
            } else {
                guard await waitReady(mirroring: false) else { return say("harness hid: board not ready in 30 s") }
            }
            var moved = false
            for command in commands.split(separator: ";").map({ $0.trimmingCharacters(in: .whitespaces) }) where !command.isEmpty {
                let reply: String
                if command == "stay" {  // leave the pointer where these moves put it (harness/tapcv.py finds it on a screenshot)
                    reply = "ok"
                } else if command.hasPrefix("wait "), let s = Double(command.dropFirst(5)) {  // "wait 1.2": seconds
                    try? await Task.sleep(nanoseconds: UInt64(s * 1e9))
                    reply = "ok"
                } else if command == "homeup" || command.hasPrefix("homeup ") {  // HomeTuning for this orientation
                    let landscape = DeviceScreen.size.width > DeviceScreen.size.height
                    if let n = Int(command.dropFirst(7)) { HomeTuning.store(n, landscape: landscape) }
                    reply = "home pushes up \(HomeTuning.value(landscape: landscape)) (\(landscape ? "landscape" : "portrait"))"
                } else if command == "gop" {  // the board's GOP buffer: bytes, overflows, frozen for us
                    let st = board.status
                    reply = "gop \(st?.gop.map(String.init) ?? "?") B, overflows \(st?.ovf.map(String.init) ?? "?"), frozen \(st?.fz.map(String.init) ?? "?")"
                } else if command == "video" {  // a picture arrives now: what harness/run.sh and tapcv.py check
                    // (not `snap`: the board sends its whole GOP for one, 15 s+ once it is MBs, 2026-11-26)
                    // the board's AirPlay state, not the frame's age: a still screen sends no new frames
                    // (2026-11-26: an idle Clock read "no picture" and the harness reopened Control Center)
                    let st = board.status
                    reply = board.connected && st?.ap == "streaming" && st?.fz != 1 && feed.frame != nil
                        ? "live" : "err ap \(st?.ap ?? "?") fz \(st?.fz.map(String.init) ?? "?")"
                } else if command == "video-reconnect" {  // drop the Wi-Fi video session: it must come back resuming
                    wifiVideo.stop()
                    wifiVideo.update(ip: board.net?.ip, token: board.net?.vtok)
                    reply = "reconnecting, resume at \(feed.resumeMs.map(String.init) ?? "none")"
                } else if command == "forget" {  // the next point starts from a corner, as after a swipe or a run's start
                    pointer.forgetPosition()
                    reply = "ok"
                } else if command == "corner on" || command == "corner off" {  // Pointer.nearCornerHome, for A/B runs
                    UserDefaults.standard.set(command == "corner on", forKey: "nearCornerHome")
                    reply = "near-corner home \(Pointer.nearCornerHome ? "on" : "off")"
                } else if command.hasPrefix("point ") {  // "point 500 620": move there (no click), report the landing
                    let xy = command.split(separator: " ").dropFirst().compactMap { Double($0) }
                    if xy.count == 2, (try? await pointer.point(xy[0] / 1000, xy[1] / 1000)) != nil,
                       let p = await pointer.landing(xy[0] / 1000, xy[1] / 1000) {
                        reply = String(format: "landed %.0f %.0f", p.x * 1000, p.y * 1000)
                    } else { reply = "err not found" }
                } else if command == "shot" {  // the run's screen now (mirrored or captured), for harness/hid.sh to pull
                    await screen.settled(most: 1.5)
                    let name = "harness-shots/\(Int(Date().timeIntervalSince1970)).jpg"  // in Documents/developer
                    let url = FilesLayout.developer.appendingPathComponent(name)
                    try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                    reply = (try? screen.frame?.write(to: url)) != nil ? "saved " + name : "err no frame"
                    if let jpeg = screen.frame { HarnessLink.shared.sendFile(name, jpeg) }  // harness/live.py saves it
                } else {
                    do { reply = try await board.commands.send(command) } catch { reply = "err " + error.localizedDescription }
                    if command == "home" || command.hasPrefix("move") { moved = true }
                }
                say("harness hid: \(command) → \(reply)")
                try? await Task.sleep(nanoseconds: 400_000_000)
            }
            // raw moves leave the pointer where the app doesn't think it is: the next run's home-bar flick pressed
            // mid-screen and never left the app (2026-11-06). Once at the end, so "home; move …; move …" composes.
            if moved && !commands.contains("stay") { try? await pointer.reset() }
            say("harness hid: done")
        }
    }
    #endif

    /// Board connected (and USB up), plus mirroring streaming when asked; waits up to `timeout` s.
    func waitReady(mirroring: Bool, timeout: Double = 30) async -> Bool {
        if MockMode.on { return true }
        let deadline = now() + timeout
        while now() < deadline {
            let s = board.status
            if board.connected && s?.inputReady == true && (!mirroring || onDeviceCapture || s?.ap == "streaming") { return true }
            try? await Task.sleep(nanoseconds: 500_000_000)
        }
        return false
    }
}

#if DEBUG
extension AppModel {
    /// Which stream iOS sends for an advertised AirPlay display: the board's size is set now, and each new mirroring
    /// session logs what arrived (frames, AirPlay rate, the board's GOP and heap) after 12 s, then moves on to the next
    /// size; after the last, back to the default. The display applies from the next Screen Mirroring start.
    func startDisplayTrial(_ sizes: [(w: Int, h: Int)]) {
        displayTrials = Array(sizes.dropFirst())
        DeviceCaps.mirrorDisplayOverride = sizes.first
        let want = DeviceCaps.mirrorDisplay
        DebugLog.write(sizes.isEmpty ? "display test: off, back to \(want.w)x\(want.h)"
                       : "display test: advertising \(want.w)x\(want.h); restart Screen Mirroring (\(sizes.count) size(s) to go)")
        mirrorDisplayAsked = false
        if let s = board.status {
            if sizes.isEmpty, !DeviceKind.isPad, s.w != want.w || s.h != want.h {  // an iPhone back to its default
                Task { _ = try? await board.commands.send("res \(want.w) \(want.h)") }
            } else {
                matchMirrorDisplay(s)
            }
        }
    }

    /// A mirroring session started: during a test, report it once the stream has run a while, then go on.
    func displayTrialSession() {
        guard let tried = DeviceCaps.mirrorDisplayOverride else { return }
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 12_000_000_000)
            guard let self, DeviceCaps.mirrorDisplayOverride.map({ $0 == tried }) == true else { return }
            let s = self.board.status
            DebugLog.write("display test: advertised \(tried.w)x\(tried.h) -> frames \(Int(self.feed.size.width))x\(Int(self.feed.size.height)), "
                + String(format: "AirPlay %.0f kbps %.1f fps, GOP %d KB, heap %d KB, overflows %d", s?.kbps ?? 0, s?.fps ?? 0,
                         (s?.gop ?? 0) / 1024, (s?.heap ?? 0) / 1024, s?.ovf ?? 0)
                + ", screen \(Int(DeviceScreen.size.width))x\(Int(DeviceScreen.size.height)) pt")
            self.startDisplayTrial(self.displayTrials)
        }
    }
}
#endif

extension AppModel {
    /// Opens the input probe (docs/input-probe.md), with the label the next taps get when one is given.
    func openInputProbe(label: String?) {
        if let label, !label.isEmpty { InputProbeLog.shared.label = label }
        inputProbe = true
    }

    /// "app probe [label]" opens the probe; "app probe save" writes Documents/input-probe.json and reports the counts;
    /// "app probe close" dismisses it.
    func inputProbeCommand(_ rest: String) {
        let log = InputProbeLog.shared
        switch rest {
        case "save":
            do {
                try log.save()
                let types = Dictionary(log.samples.map { ($0.type, 1) }, uniquingKeysWith: +).map { "\($0.key) \($0.value)" }
                say("probe: wrote \(log.samples.count) samples (\(types.sorted().joined(separator: ", "))) to Documents/\(InputProbe.fileName)")
            } catch { say("probe: write failed: \(error.localizedDescription)") }
        case "close": inputProbe = false
        default:
            openInputProbe(label: rest)
            say("probe: open, label \"\(log.label)\"")
        }
    }
}
