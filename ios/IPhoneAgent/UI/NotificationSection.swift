import SwiftUI
import UIKit

/// Settings > Notifications: whether a run's end notifies and with a sound (off by default, Henry 2026-11-28),
/// and the way to the system's own settings for this app (banners, Focus, summary).
struct NotificationSection: View {
    @ObservedObject var settings: Settings

    var body: some View {
        Section {
            Toggle(isOn: $settings.runEndNotifications) {
                SettingsLabel(title: "When a run ends", symbol: "bell.badge.fill", color: .red)
            }
            Toggle(isOn: $settings.runEndSound) {
                SettingsLabel(title: "Sound", symbol: "speaker.wave.2.fill", color: .pink)
            }
            .disabled(!settings.runEndNotifications)
            Button {
                if let url = URL(string: UIApplication.openNotificationSettingsURLString) { UIApplication.shared.open(url) }
            } label: {
                HStack {
                    SettingsLabel(title: "iPhone Notification Settings", symbol: "gearshape.fill", color: .gray)
                    Spacer()
                    Image(systemName: "arrow.up.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                }
            }
            .tint(.primary)
        } header: {
            Text("Notifications")
        } footer: {
            Text("When a run ends: a notification with the answer when it is done, or why it did not finish. Questions during a run always notify with a sound, so a run never waits for you unseen.")
        }
    }
}
