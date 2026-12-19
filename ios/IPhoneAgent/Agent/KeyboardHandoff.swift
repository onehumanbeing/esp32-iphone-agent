import SwiftUI
import UIKit

/// The app's end of KeyboardBridge (experimental, exp/manina-keyboard): text for the field goes to the Manina
/// keyboard, which inserts it. nil from `insert` = the keyboard is not loaded, has no Full Access, or is not the
/// keyboard in use: the caller types instead.
@MainActor enum ManinaKeyboardLink {
    struct Sent { var ms: Double, visible: Bool, before: String? }

    /// Whether the keyboard answers a ping within `timeout`: it is loaded (shown, or kept by iOS) with Full Access.
    static func ping(timeout: Double = 0.5) async -> KeyboardBridge.State? {
        let asked = KeyboardBridge.now()
        KeyboardBridge.post(KeyboardBridge.pingName)
        return await poll(timeout) {
            guard let state = KeyboardBridge.read(KeyboardBridge.State.self, KeyboardBridge.stateKey), state.at >= asked else { return nil }
            return state
        }
    }

    /// Puts `text` into the focused field through the keyboard; the time from post to the keyboard's ack.
    static func insert(_ text: String, timeout: Double = 1.5) async -> Sent? {
        let request = KeyboardBridge.Request(id: UUID().uuidString, text: text, sent: KeyboardBridge.now())
        KeyboardBridge.write(request, KeyboardBridge.requestKey)
        KeyboardBridge.post(KeyboardBridge.insertName)
        return await poll(timeout) {
            guard let ack = KeyboardBridge.read(KeyboardBridge.Ack.self, KeyboardBridge.ackKey), ack.id == request.id else { return nil }
            // only text that now ends the field counts. Not proof: on our test phone a field that had just lost
            // focus acked too (its context held only the new text, nothing on screen), so the agent still looks
            guard ack.before?.hasSuffix(text) == true else { return Sent(ms: -1, visible: ack.visible, before: ack.before) }
            return Sent(ms: (ack.at - request.sent) * 1000, visible: ack.visible, before: ack.before)
        }
    }

    private static func poll<T>(_ timeout: Double, _ check: () -> T?) async -> T? {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if let value = check() { return value }
            try? await Task.sleep(nanoseconds: 5_000_000)
        }
        return nil
    }

    /// Harness: "app kbtest 8 4 <text>" — the app goes to the background (the tester opens a field
    /// with the Manina keyboard up), then sends `text` `count` times, 3 s apart, and logs each result.
    static func test(text: String, after: Double, count: Int, report: @escaping (String) -> Void = { _ in }) {
        var task = UIBackgroundTaskIdentifier.invalid
        task = UIApplication.shared.beginBackgroundTask { UIApplication.shared.endBackgroundTask(task) }
        Task { @MainActor in
            defer { UIApplication.shared.endBackgroundTask(task) }
            try? await Task.sleep(nanoseconds: UInt64(after * 1e9))
            for index in 1...max(1, count) {
                let state = await ping()
                let pinged = state.map { "pong visible=\($0.visible) fullAccess=\($0.fullAccess) pid=\($0.pid)" } ?? "no pong"
                let sent = await insert(text)
                let line = sent.map { String(format: "inserted in %.1f ms visible=%@ ctx=%d", $0.ms, $0.visible ? "y" : "n", $0.before?.count ?? -1) }
                    ?? "no ack"
                DebugLog.write("kbtest \(index)/\(count): \(pinged); \(line)")
                KeyboardBridge.event("app kbtest \(index): \(pinged); \(line)")
                report("kbtest \(index)/\(count): \(pinged); \(line)")
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
            let events = KeyboardBridge.defaults?.stringArray(forKey: KeyboardBridge.eventsKey) ?? []
            DebugLog.write("kbtest events:\n" + events.suffix(30).joined(separator: "\n"))
            events.suffix(12).forEach(report)
        }
    }
}
