import Foundation

/// The app and the Manina keyboard (ManinaKeyboard/, a keyboard extension) talk through the App Group: the app
/// writes a request into the group's defaults and posts a Darwin notification; the keyboard, when iOS has it
/// loaded, inserts the text with its textDocumentProxy and writes an ack. No keys are pressed and nothing goes
/// through the clipboard. The keyboard reads the group only with Full Access on (iOS keeps the shared container
/// from a keyboard without it), so `ack` never comes then and the app falls back to typing.
///
enum KeyboardBridge {
    static let group = Bundle.main.object(forInfoDictionaryKey: "IAAppGroup") as? String ?? "group.com.example.esp32agent"
    static var defaults: UserDefaults? { UserDefaults(suiteName: group) }

    // Darwin notification names (process-wide, no payload: the payload is in the defaults)
    static var insertName: String { group + ".kb.insert" }  // app -> keyboard: a request is waiting
    static var ackName: String { group + ".kb.ack" }  // keyboard -> app: the request was handled
    static var pingName: String { group + ".kb.ping" }  // app -> keyboard: are you loaded?
    static var pongName: String { group + ".kb.pong" }  // keyboard -> app: yes (state in `stateKey`)

    static let requestKey = "kb.request"  // Request
    static let ackKey = "kb.ack"  // Ack
    static let stateKey = "kb.state"  // State, written by the keyboard on every lifecycle change
    static let eventsKey = "kb.events"  // [String], the keyboard's last lifecycle lines (prototype log)

    struct Request: Codable, Equatable { var id: String, text: String, sent: Double }
    struct Ack: Codable, Equatable {
        var id: String, inserted: Bool, at: Double, visible: Bool
        var before: String?  // documentContextBeforeInput after the insert (prototype check; never logged)
    }
    struct State: Codable, Equatable { var visible: Bool, fullAccess: Bool, at: Double, pid: Int32 }

    static func now() -> Double { Date().timeIntervalSince1970 }

    /// Seconds a request stays good: one from a suspended app went in a second time when the keyboard came back
    /// 30 s later (our test iPhone X).
    static let requestLife = 3.0

    /// A request the keyboard has not taken yet, and recent.
    static func fresh(_ request: Request, last: String?, now: Double = now()) -> Bool {
        request.id != last && now - request.sent < requestLife && request.sent - now < 1
    }

    static func write<T: Encodable>(_ value: T, _ key: String) {
        guard let data = try? JSONEncoder().encode(value) else { return }
        defaults?.set(data, forKey: key)
    }

    static func read<T: Decodable>(_ type: T.Type, _ key: String) -> T? {
        guard let data = defaults?.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(type, from: data)
    }

    static func event(_ line: String) {
        guard let defaults else { return }
        let stamp = String(format: "%.3f", now())
        let lines = ((defaults.stringArray(forKey: eventsKey) ?? []) + ["\(stamp) \(line)"]).suffix(60)
        defaults.set(Array(lines), forKey: eventsKey)
    }

    /// The keyboard's lines since the last call, taken out (the app writes them to its own log).
    static func takeEvents() -> [String] {
        guard let defaults, let lines = defaults.stringArray(forKey: eventsKey), !lines.isEmpty else { return [] }
        defaults.removeObject(forKey: eventsKey)
        return lines
    }

    // MARK: Darwin notifications

    static func post(_ name: String) {
        CFNotificationCenterPostNotification(CFNotificationCenterGetDarwinNotifyCenter(),
                                             CFNotificationName(name as CFString), nil, nil, true)
    }

    private static var handlers: [String: () -> Void] = [:]
    private static let lock = NSLock()

    /// Calls `handler` on the main queue each time `name` is posted by any process.
    static func observe(_ name: String, _ handler: @escaping () -> Void) {
        lock.lock(); handlers[name] = handler; lock.unlock()
        CFNotificationCenterAddObserver(CFNotificationCenterGetDarwinNotifyCenter(), nil, { _, _, cfName, _, _ in
            guard let raw = cfName?.rawValue as String? else { return }
            KeyboardBridge.lock.lock(); let handler = KeyboardBridge.handlers[raw]; KeyboardBridge.lock.unlock()
            DispatchQueue.main.async { handler?() }
        }, name as CFString, nil, .deliverImmediately)
    }
}
