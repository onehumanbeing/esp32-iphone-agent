import Foundation
import UIKit

#if DEBUG || HARNESS
/// Harness commands for a development build (Debug, or a dev IPA built with the HARNESS condition; never in a
/// TestFlight or App Store build). They come like the others through `Documents/developer/harness-inbox/<n>.json`
/// (a JSON array of launch arguments, readHarnessInbox) that `harness/ios-afc.sh` copies into the app's container
/// over USB, so a test phone can be set up and tested with nobody tapping it, also while the app holds the board.
///   -setup PAGE                 a setup page: connect, see, act, brain
///   -pair NAME                  pair the board whose name has NAME, as its Pair button does
///   -finish-setup               setup done, as after its last page
///   -typing-test [TEXT]         Settings › Developer › Typing test (with TEXT in place of its sentence)
///   -tap X Y                    a tap through the board, 0-1000 of the screen
///   -key COMBO                  a key through the board ("enter", "cmd+n")
///   -send LETTERS               ASCII typed through the board as is, unchecked ("jintian": a look at the candidates)
///   -manina-keyboard on|off     off: the agent types the old way although the Manina keyboard is on (A/B runs)
///   -offer-keyboard             Settings shows "Not English? Try this" on an English phone too
///   -hid "CMD; wait MS; CMD"   raw board commands in order (press, release, click, abs X Y, key enter…), a probe
///   -slide                      one press with a slide where the pointer is (Pointer.slideClick, the agent's re-press)
///   -freeze-video SECONDS [MODE] decoded frames are dropped for SECONDS, as if the video stalled (the link check);
///                               MODE frozen: the first snap then gets "video frozen" and the feed stays frozen
///                               (FrameLag's frozen ask); black: a black frame first, frozen at once (BlackStall)
///   -video-reconnect [SECONDS]  the Wi-Fi video session dropped and opened again (the board resends from its last
///                               keyframe); the frames shown in the next SECONDS (6) are compared with the screen
///                               before: how many showed something else (an older frame shown as the screen now)
///   -alert                      a test alert in the app (UIAlertController, OK and Cancel); the report says which was hit
///   -report NAME                developer/harness-out/NAME.json (status, setup, the last run) and NAME.jpg (the screen)
///   -quit                       the app ends and lets the board go (the CLI can then restart Screen Mirroring)
/// with the existing -run, -say, -calibrate, -stop and -answer.
/// `-video-reconnect`'s finding: of the frames shown after the reconnect, how many showed something other than the
/// still screen before it (on a still screen, each one is an older frame from the board's resend, shown as now).
enum HarnessReconnect {
    static func summary(before: Data, shown: [Data], changed: (Data, Data) -> Bool) -> String {
        let other = shown.filter { changed(before, $0) }.count
        return "\(shown.count) frames shown, \(other) of them not the screen before"
    }
}

extension AppModel {
    func handleHarnessArguments(_ args: [String]) {
        func value(after flag: String, _ k: Int = 1) -> [String]? {
            guard let i = args.firstIndex(of: flag), i + k < args.count else { return nil }
            return Array(args[(i + 1)...(i + k)])
        }
        if let page = value(after: "-setup")?.first.flatMap({ ["connect": SetupPage.connect, "see": .see, "act": .act,
                                                             "brain": .brain][$0] }) {
            setupPage = page
        }
        if let name = value(after: "-pair")?.first {  // the named board, as a tap on its Pair button
            Task { [weak self] in
                guard let self else { return }
                board.scan()
                for _ in 0..<60 {
                    if let f = board.found.first(where: { $0.name.localizedCaseInsensitiveContains(name) }) {
                        board.pair(f.id)
                        return say("harness: pairing \(f.name)")
                    }
                    try? await Task.sleep(nanoseconds: 500_000_000)
                }
                say("harness: no board named \(name) found in 30 s")
            }
        }
        if args.contains("-finish-setup") {
            settings.acceptedDisclaimer = true
            settings.onboarded = true
            setupPage = nil
            say("harness: setup finished")
        }
        if args.contains("-typing-test") {
            Task { [weak self] in
                guard let self else { return }
                guard await waitReady(mirroring: true) else { return say("harness: typing test not started, board/mirroring not ready in 30 s") }
                guard !agent.running else { return say("harness: a run is already going") }
                tab = .agent
                let test = value(after: "-typing-test")?.first.flatMap { $0.hasPrefix("-") ? nil : TypingTest.task($0) } ?? TypingTest.task
                await run(test.prompt, intent: test)
            }
        }
        if let xy = value(after: "-tap", 2)?.compactMap(Double.init), xy.count == 2 {
            Task { [weak self] in
                guard let self, await waitReady(mirroring: false) else { return }
                do { try await pointer.tap(xy[0] / 1000, xy[1] / 1000) } catch { return say("harness: tap: \(error.localizedDescription)") }
                say("harness: tapped \(Int(xy[0])) \(Int(xy[1]))")
            }
        }
        if let combo = value(after: "-key")?.first {
            Task { [weak self] in
                guard let self, await waitReady(mirroring: false) else { return }
                do { try await pointer.key(combo) } catch { return say("harness: key: \(error.localizedDescription)") }
                say("harness: key \(combo)")
            }
        }
        if let letters = value(after: "-send")?.first {  // ASCII as the board types it, unchecked (a probe)
            Task { [weak self] in
                guard let self, await waitReady(mirroring: false) else { return }
                do { _ = try await pointer.device.send("type \(letters)") } catch { return say("harness: send: \(error.localizedDescription)") }
                say("harness: sent \(letters)")
            }
        }
        if let line = value(after: "-hid")?.first {  // raw board commands, a probe ("press; wait 150; release")
            Task { [weak self] in
                guard let self, await waitReady(mirroring: false) else { return }
                for part in line.split(separator: ";").map({ $0.trimmingCharacters(in: .whitespaces) }) where !part.isEmpty {
                    if part.hasPrefix("wait "), let ms = Double(part.dropFirst(5)) {
                        try? await Task.sleep(nanoseconds: UInt64(ms * 1e6))
                        continue
                    }
                    do { _ = try await pointer.device.send(part) } catch { return say("harness: hid \(part): \(error.localizedDescription)") }
                }
                say("harness: hid \(line)")
            }
        }
        if let seconds = value(after: "-freeze-video")?.first.flatMap(Double.init) {
            let mode = value(after: "-freeze-video", 2)?.last.flatMap(VideoFeed.HarnessFreeze.Mode.init) ?? .stall
            feed.harnessFreeze(seconds, mode: mode)
            say("harness: video frozen for \(Int(seconds)) s (\(mode.rawValue))")
        }
        if args.contains("-video-reconnect") {
            let seconds = value(after: "-video-reconnect")?.first.flatMap(Double.init) ?? 6
            Task { [weak self] in
                guard let self else { return }
                guard let before = feed.frame else { return say("harness: video-reconnect: no frame yet") }
                let ip = board.net?.ip, token = board.net?.vtok
                wifiVideo.stop()
                try? await Task.sleep(nanoseconds: 300_000_000)
                wifiVideo.update(ip: ip, token: token)
                var shown: [Data] = [], last = before
                let until = now() + seconds
                while now() < until {
                    if let frame = feed.frame, frame != last { shown.append(frame); last = frame }
                    try? await Task.sleep(nanoseconds: 30_000_000)
                }
                let summary = HarnessReconnect.summary(before: before, shown: shown) { Vision.changed($0, $1) }
                say("harness: video-reconnect: \(summary)")
            }
        }
        if args.contains("-alert") { HarnessAlert.show() }
        if args.contains("-slide") {
            Task { [weak self] in
                guard let self, await waitReady(mirroring: false) else { return }
                do { try await pointer.slideClick() } catch { return say("harness: slide: \(error.localizedDescription)") }
                say("harness: slide")
            }
        }
        if let state = value(after: "-manina-keyboard")?.first {  // off: the old typing with the keyboard on (A/B runs)
            UserDefaults.standard.set(state == "off", forKey: KeyboardAvailability.harnessOffKey)
            say("harness: Manina keyboard \(state == "off" ? "off" : "on") for the agent")
        }
        if args.contains("-offer-keyboard") {  // Settings › "Not English? Try this" on an English phone
            UserDefaults.standard.set(true, forKey: KeyboardSetupRow.harnessOfferKey)
        }
        if let name = value(after: "-report")?.first, !name.contains("/") { Task { await harnessReport(name) } }
        if args.contains("-quit") {
            Task {
                try? await Task.sleep(nanoseconds: 500_000_000)  // the inbox file is gone first
                exit(0)
            }
        }
    }

    /// What the harness reads back: the app's state, the newest run (its task, last step and answer or reason) and the
    /// mirrored screen now.
    private func harnessReport(_ name: String) async {
        let dir = FilesLayout.developer.appendingPathComponent("harness-out", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        await screen.settled(most: 1.5)
        let frame = screen.frame
        if let frame { try? frame.write(to: dir.appendingPathComponent(name + ".jpg")) }
        runs.reload()
        var report: [String: Any] = ["alert": HarnessAlert.result, "status": statusSummary, "onboarded": settings.onboarded,
                                     "setup": setupPage.map { "\($0)" } ?? "", "running": agent.running,
                                     "screen": frame == nil ? "" : name + ".jpg"]
        if let run = runs.runs.first {
            let last = run.steps.last?.action
            report["run"] = ["folder": run.folder.lastPathComponent, "task": run.task, "last": run.steps.last?.name ?? "",
                             "answer": last?["answer"]?.str ?? "", "reason": last?["reason"]?.str ?? "",
                             "steps": run.steps.count]
        }
        if let data = try? JSONSerialization.data(withJSONObject: report, options: [.prettyPrinted, .sortedKeys]) {
            try? data.write(to: dir.appendingPathComponent(name + ".json"))
        }
        say("harness: report \(name)")
    }
}

/// `-alert`: a plain system alert over the app, the kind iOS 16 ignored pointer clicks on (1.0.21 gate).
@MainActor enum HarnessAlert {
    static var result = ""

    static func show() {
        guard let root = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow?.rootViewController }).first
        else { return }
        var top = root
        while let next = top.presentedViewController { top = next }
        result = "shown"
        let alert = UIAlertController(title: "Harness", message: "Check the on-screen keyboard before typing.", preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "Cancel", style: .cancel) { _ in result = "cancel" })
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in result = "ok" })
        alert.preferredAction = alert.actions.last
        top.present(alert, animated: true)
    }
}
#endif
