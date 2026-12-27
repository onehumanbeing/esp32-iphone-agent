import Foundation
import UserNotifications

/// Local notifications for runs: done / failed / needs help / mirroring lost / board disconnected, with
/// actions (Review, Retry, Stop, Continue, Skip, Take over). Tapping one opens the run's review.
@MainActor final class Notifier: NSObject, UNUserNotificationCenterDelegate {
    enum Kind: String { case done, failed, trouble, help, confirm, takeover, mirroring, board, wifi, locked, power, progress }
    enum Action: String { case review, retry, stop, resume, skip, takeOver, report }

    /// Called with the action (nil = the notification itself was tapped), the run id and the notification's kind.
    var onAction: ((Action?, String, Kind?) -> Void)?
    private let center = UNUserNotificationCenter.current()
    static let askedKey = "askedNotifications"

    override init() {
        super.init()
        center.delegate = self
        let review = UNNotificationAction(identifier: Action.review.rawValue, title: String(localized: "Review"),
                                          options: [.foreground])
        let retry = UNNotificationAction(identifier: Action.retry.rawValue, title: String(localized: "Retry"),
                                         options: [.foreground])
        let stop = UNNotificationAction(identifier: Action.stop.rawValue, title: String(localized: "Stop"),
                                        options: [.destructive])
        let resume = UNNotificationAction(identifier: Action.resume.rawValue, title: String(localized: "Continue"))
        let skip = UNNotificationAction(identifier: Action.skip.rawValue, title: String(localized: "Skip step"))
        let takeOver = UNNotificationAction(identifier: Action.takeOver.rawValue, title: String(localized: "Take over"))
        let report = UNNotificationAction(identifier: Action.report.rawValue, title: String(localized: "Send diagnostics"),
                                          options: [.foreground])
        center.setNotificationCategories([
            UNNotificationCategory(identifier: Kind.done.rawValue, actions: [review], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.failed.rawValue, actions: [review, retry, report], intentIdentifiers: []),
            // The run couldn't start (board, mirroring, frames): tapping it asks to send diagnostics.
            UNNotificationCategory(identifier: Kind.trouble.rawValue, actions: [report, review], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.help.rawValue, actions: [takeOver, skip, stop], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.confirm.rawValue, actions: [resume, skip, stop], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.takeover.rawValue, actions: [resume, stop], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.mirroring.rawValue, actions: [stop, review], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.board.rawValue, actions: [stop, review], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.wifi.rawValue, actions: [stop, review], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.locked.rawValue, actions: [stop, review], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.power.rawValue, actions: [stop, review], intentIdentifiers: []),
            UNNotificationCategory(identifier: Kind.progress.rawValue, actions: [stop], intentIdentifiers: []),
        ])
    }

    /// Asked once, on the first Start (with a one-line reason shown by the app first).
    static var asked: Bool { UserDefaults.standard.bool(forKey: askedKey) }

    func requestPermission() async {
        UserDefaults.standard.set(true, forKey: Self.askedKey)
        _ = try? await center.requestAuthorization(options: [.alert, .sound, .badge])
    }

    func post(_ kind: Kind, title: String, body: String, run: String) {
        let ends = kind == .done || kind == .failed  // Settings > Notifications: on, sound off by default
        let defaults = UserDefaults.standard
        if ends, defaults.object(forKey: Settings.runEndNotificationsKey) as? Bool == false {
            return DebugLog.write("notify: \(kind.rawValue) off in Settings")
        }
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        content.categoryIdentifier = kind.rawValue
        content.userInfo = ["run": run]
        let urgent: Set<Kind> = [.help, .confirm, .mirroring, .board, .wifi, .locked, .power]  // the run waits for the user
        content.sound = urgent.contains(kind) || (ends && defaults.bool(forKey: Settings.runEndSoundKey)) ? .default : nil
        content.interruptionLevel = urgent.contains(kind) ? .timeSensitive : .active
        center.removeDeliveredNotifications(withIdentifiers: [Kind.help.rawValue, Kind.confirm.rawValue, Kind.takeover.rawValue])
        let level = "\(kind.rawValue) \(content.interruptionLevel == .timeSensitive ? "time-sensitive" : "active")"
        center.add(UNNotificationRequest(identifier: kind.rawValue, content: content, trigger: nil)) { error in
            DebugLog.write("notify: \(level)"
                           + (error.map { " failed: \($0.localizedDescription)" } ?? ""))
        }
        Task { [center] in  // why one may not show: off, summary, focus (only time-sensitive ones pass a Focus)
            let s = await center.notificationSettings()
            let shown = await center.deliveredNotifications().map(\.request.identifier)
            DebugLog.write("notify: in Notification Center now: \(shown.isEmpty ? "none" : shown.joined(separator: ", "))")
            DebugLog.write("notify: auth \(s.authorizationStatus.rawValue) alert \(s.alertSetting.rawValue) "
                           + "summary \(s.scheduledDeliverySetting.rawValue) time-sensitive \(s.timeSensitiveSetting.rawValue)")
        }
    }

    /// An iPhone without a Dynamic Island shows nothing of a run in another app: one notification stands in for it.
    /// The first comes as a banner; each step then replaces it quietly in Notification Center (no banner, no sound).
    func progress(title: String, body: String, run: String, first: Bool) {
        let content = UNMutableNotificationContent()
        (content.title, content.body, content.categoryIdentifier) = (title, body, Kind.progress.rawValue)
        content.userInfo = ["run": run]
        content.interruptionLevel = first ? .active : .passive
        center.add(UNNotificationRequest(identifier: Kind.progress.rawValue, content: content, trigger: nil))
    }

    func clearProgress() {
        center.removeDeliveredNotifications(withIdentifiers: [Kind.progress.rawValue])
        center.removePendingNotificationRequests(withIdentifiers: [Kind.progress.rawValue])
    }

    /// Notifications can be shown (allowed, or not asked yet).
    func allowed() async -> Bool { await center.notificationSettings().authorizationStatus != .denied }

    func clearHelp() {
        center.removeDeliveredNotifications(withIdentifiers: [Kind.help.rawValue, Kind.confirm.rawValue, Kind.takeover.rawValue]
                                            + Self.reminderIDs)
        center.removePendingNotificationRequests(withIdentifiers: Self.reminderIDs)
    }

    /// While the run waits for the user, the same ask again after each delay (seconds): one banner was easy to miss,
    /// and a confirm at midnight held a free run for its whole 90 minutes (#1395). Scheduled with iOS, so they come
    /// with the app in the background too; an answer or the run's end clears them (clearHelp).
    func remind(_ asks: [(after: TimeInterval, title: String, body: String)], kind: Kind, run: String) {
        center.removePendingNotificationRequests(withIdentifiers: Self.reminderIDs)
        for (i, ask) in asks.prefix(Self.reminderIDs.count).enumerated() where ask.after > 0 {
            let content = UNMutableNotificationContent()
            (content.title, content.body, content.categoryIdentifier) = (ask.title, ask.body, kind.rawValue)
            content.userInfo = ["run": run]
            content.sound = .default
            content.interruptionLevel = .timeSensitive
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: ask.after, repeats: false)
            center.add(UNNotificationRequest(identifier: Self.reminderIDs[i], content: content, trigger: trigger))
        }
        DebugLog.write("notify: \(kind.rawValue) reminders at " + asks.map { "\(Int($0.after)) s" }.joined(separator: ", "))
    }
    private static let reminderIDs = (0..<6).map { "remind-\($0)" }

    /// The link is back: the "start mirroring / check the board / join Wi-Fi" asks are stale.
    func clearLinkAsks() {
        center.removeDeliveredNotifications(withIdentifiers: [Kind.mirroring.rawValue, Kind.board.rawValue, Kind.wifi.rawValue, Kind.locked.rawValue])
    }

    // The completion-handler forms, each handler called on the main thread: with the async forms the system's
    // completion ran on a background thread, and UIKit stopped the app there with an exception when a notification
    // was tapped (crash reports 2026-11-25 and 2026-12-02, Notifier.userNotificationCenter(_:didReceive:)).
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                            withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        // the run's progress stands in for a Dynamic Island in other apps: over this app, which shows the run, no banner
        let progress = notification.request.content.categoryIdentifier == Kind.progress.rawValue
        DispatchQueue.main.async { completionHandler(progress ? [.list] : [.banner, .list, .sound]) }
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                            withCompletionHandler completionHandler: @escaping () -> Void) {
        let run = response.notification.request.content.userInfo["run"] as? String ?? ""
        let id = response.actionIdentifier
        let action = id == UNNotificationDefaultActionIdentifier ? nil : Action(rawValue: id)
        let kind = Kind(rawValue: response.notification.request.content.categoryIdentifier)
        DispatchQueue.main.async {
            MainActor.assumeIsolated { self.onAction?(action, run, kind) }
            completionHandler()
        }
    }
}
