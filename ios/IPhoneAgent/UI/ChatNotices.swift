import SwiftUI

/// Something the agent says in the chat that is not kept in the thread: its opening line, and what used to be
/// banners above the page (the page is a chat, so every notice comes as a message).
struct AgentBubble<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: Space.s) { content }
                .font(.body)
                .padding(.horizontal, Space.m + 2).padding(.vertical, Space.s + 2)
                .background(Color(uiColor: .tertiarySystemFill), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
            Spacer(minLength: 32)
        }
        .padding(.horizontal, Space.l)
    }
}

/// An answer to tap under an agent's line, as under its questions (ChatBubble).
struct BubbleOption: View {
    let title: Text
    var symbol: String?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: Space.s) {
                if let symbol { Image(systemName: symbol).font(.footnote.weight(.semibold)) }
                title.font(.subheadline).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .foregroundStyle(.primary)
            .padding(.horizontal, Space.m).padding(.vertical, Space.s + 2)
            .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(Color.secondary.opacity(0.5), style: StrokeStyle(lineWidth: 1, dash: [4, 3])))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

/// The notices of the old Home (demo data, a slow phone, old firmware, a newer app, stuck mirroring, Check Up), each
/// as a line from the agent with its answers under it. Same conditions and actions as the banners they were.
struct ChatNotices: View {
    @ObservedObject var app: AppModel
    @ObservedObject var firmware: FirmwareUpdater
    @ObservedObject var check: HealthCheck
    let busy: Bool  // a run starting or going: the mirroring tip waits
    /// Standing notices (demo data, a slow phone, updates) were true before the conversation, so they sit above it;
    /// what came up just now (stuck mirroring, Check Up) is the newest line, under it.
    let now: Bool
    @ObservedObject private var update = AppUpdate.shared
    @ObservedObject private var phoneLoad = PhoneLoad.shared
    @State private var details = false

    var body: some View {
        Group {
            if !now { standing } else { fresh }
        }
        .chatRow()
    }

    @ViewBuilder private var standing: some View {
            if MockMode.on {
                AgentBubble { Text("Demo data is on: no board, no model, nothing is tapped or sent. Turn it off in Settings.").font(.subheadline) }
            }
            if phoneLoad.slow {
                AgentBubble { Text(verbatim: phoneLoad.tip).font(.subheadline) }
            }
            if firmware.showsWarning {
                AgentBubble {
                    Text("Board firmware \(firmware.current.description) is out of date").font(.subheadline)
                    BubbleOption(title: Text("Update"), symbol: "arrow.down.circle") { firmware.presented = true }
                }
            }
            if update.outdated || firmware.needsNewerApp {
                AgentBubble {
                    Text(firmware.needsNewerApp ? "New board firmware needs the latest app" : "A new version of the app is out")
                        .font(.subheadline)
                    BubbleOption(title: Text("Update"), symbol: "arrow.down.app", action: update.open)
                }
            }
    }

    @ViewBuilder private var fresh: some View {
            if app.mirrorHintShown && !busy {
                AgentBubble {
                    Text("Picture stuck? In Control Center tap Screen Mirroring › Stop Mirroring, then choose \(BoardName.current) again.")
                        .font(.subheadline)
                    BubbleOption(title: Text("OK")) { app.dismissMirrorHint(forever: false) }
                    BubbleOption(title: Text("Don't Show Again")) { app.dismissMirrorHint(forever: true) }
                }
            }
            if check.offered, let verdict = check.verdict {
                AgentBubble {
                    Text(verbatim: verdict.text).font(.subheadline).fixedSize(horizontal: false, vertical: true)
                    if let fix = verdict.fix {
                        BubbleOption(title: Text(HealthCheckView.fixTitle(fix)), symbol: HealthCheckView.fixIcon(fix)) {
                            check.offered = false
                            check.apply(fix)
                        }
                    }
                    BubbleOption(title: Text("Details"), symbol: "list.bullet") { details = true }
                    BubbleOption(title: Text("OK")) { check.offered = false }
                }
                .sheet(isPresented: $details) {
                    NavigationStack { HealthCheckView(check: check, autoStart: false) }
                }
            }
    }
}
