import SwiftUI
import UIKit

/// Settings › "Not English? Try this": the optional Manina keyboard. With it on, the agent puts Chinese and other
/// languages into a field whole (no pinyin keys). Nothing changes without it: the agent types the old way. The user
/// turns it on in Settings themselves; the app only shows the way and the state.
struct KeyboardSetupRow: View {
    @State private var open = false
    @State private var state = KeyboardSetupState.now()

    /// Offered on iPhones whose first language is not English, and kept while the keyboard is on.
    static var offered: Bool {
        Locale.preferredLanguages.first.map { !$0.hasPrefix("en") } ?? false || KeyboardAvailability.listed() == true || harnessOffer
    }

    /// Harness builds only (-offer-keyboard): the row on an English test phone too.
    static let harnessOfferKey = "harnessOfferKeyboard"
    static var harnessOffer: Bool {
        #if DEBUG || HARNESS
        return UserDefaults.standard.bool(forKey: harnessOfferKey)
        #else
        return false
        #endif
    }

    var body: some View {
        Button { open = true } label: {
            HStack {
                SettingsLabel(title: "Manina Keyboard", symbol: "keyboard", color: .orange)
                Spacer()
                Text(state.ready ? String(localized: "On") : String(localized: "Not English? Try this")).foregroundStyle(.secondary)
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
            }
        }
        .tint(.primary)
        .sheet(isPresented: $open, onDismiss: { state = .now() }) { KeyboardSetupView() }
        .onAppear { state = .now() }
    }
}

/// What the app can tell about the keyboard: on in Settings (iOS's keyboard list) and Full Access (the keyboard
/// reported it once it was shown).
struct KeyboardSetupState: Equatable {
    var added: Bool?  // nil: iOS did not say
    var fullAccess: Bool
    var ready: Bool { added != false && fullAccess }

    static func now() -> Self {
        let state = KeyboardBridge.read(KeyboardBridge.State.self, KeyboardBridge.stateKey)
        let added = KeyboardAvailability.listed()
        // turned off or removed since it last reported: its old Full Access counts for nothing
        return Self(added: added, fullAccess: added != false && state?.fullAccess == true)
    }
}

struct KeyboardSetupView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scene
    @State private var state = KeyboardSetupState.now()

    var body: some View {
        NavigationStack {
            List {
                Section {
                    Text("The Manina keyboard lets the agent put Chinese and other languages into a field in one go, instead of typing pinyin key by key.")
                    Text("It's optional. Without it the agent types the way it does now. Your own keyboard stays as it is: the agent switches to Manina only while it types, then switches back.")
                        .foregroundStyle(.secondary)
                }
                Section {
                    step(1, done: state.added == true, "In Settings › General › Keyboard › Keyboards, tap Add New Keyboard and pick Manina AI.")
                    step(2, done: state.fullAccess, "Tap Manina there and turn on Allow Full Access. The agent's text needs it: the keyboard doesn't keep or send what you type.")
                    step(3, done: state.fullAccess, "In any text field, hold 🌐 and pick Manina once, so this page can see it's on.")
                    Button("Open Settings") { UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!) }
                } header: {
                    Text("Turn it on")
                } footer: {
                    Text(state.ready ? "Manina is on. The agent uses it for text that isn't plain English letters."
                                     : "You can turn it off any time in Settings › General › Keyboard.")
                }
            }
            .navigationTitle("Manina Keyboard")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .onValueChange(of: scene) { _, new in if new == .active { state = .now() } }
        }
    }

    private func step(_ n: Int, done: Bool, _ text: LocalizedStringKey) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: done ? "checkmark.circle.fill" : "\(n).circle")
                .foregroundStyle(done ? Color.green : Color.secondary)
                .font(.title3)
            Text(text)
        }
    }
}
