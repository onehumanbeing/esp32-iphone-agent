import SwiftUI
import UIKit

/// Settings > Notifications: whether a run's end notifies and with a sound (off by default, Henry 2026-11-28),
/// and the way to the iPhone's own settings for this app (banners, Focus, summary).
struct NotificationSettingsView: View {
    @ObservedObject var settings: Settings

    var body: some View {
        Form {
            Section { MirroringNotificationsHint() }
            HeaderSection {
                Toggle(isOn: $settings.runEndNotifications) {
                    SettingsLabel(title: "When a run ends", symbol: "bell.badge.fill", color: .red)
                }
                Toggle(isOn: $settings.runEndSound) {
                    SettingsLabel(title: "Sound", symbol: "speaker.wave.2.fill", color: .pink)
                }
                .disabled(!settings.runEndNotifications)
            } footer: {
                Text("When a run ends: a notification with the answer when it is done, or why it did not finish. Questions during a run always notify with a sound, so a run never waits for you unseen.")
            }
            HeaderSection {
                Button {
                    if let url = URL(string: UIApplication.openNotificationSettingsURLString) { UIApplication.shared.open(url) }
                } label: {
                    HStack {
                        SettingsLabel(title: "iPhone Notification Settings", symbol: "gearshape.fill", color: .gray)
                        Spacer()
                        Image(systemName: "arrow.up.forward.app").foregroundStyle(.tertiary)
                    }
                }
                .tint(.primary)
            } footer: {
                Text("Banners, Focus and Scheduled Summary for this app are set there.")
            }
        }
        .navigationTitle("Notifications")
        .navigationBarTitleDisplayMode(.inline)
    }
}
