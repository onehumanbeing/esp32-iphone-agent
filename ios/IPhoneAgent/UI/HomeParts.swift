import SwiftUI
import UIKit

/// The character takes off before a run: "See you later!" and it shrinks up toward the island while the
/// board sends the app home at once (a fade under Reduce Motion). Only a problem (board slow, swipe up yourself)
/// brings back words and Cancel; the overlay stays until the app is really in the background.
struct DepartureOverlay: View {
    let problem: String?
    let cancel: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var gone = false

    var body: some View {
        ZStack {
            Color(uiColor: .systemBackground).ignoresSafeArea()  // plain, no blur: the app is flicked away at once
            VStack(spacing: Space.l) {
                AgentFace(mood: .acting)
                    .frame(width: 140, height: 157)
                    .scaleEffect(gone && !reduceMotion ? 0.15 : 1, anchor: .top)
                    .offset(y: gone && !reduceMotion ? -360 : 0)
                    .opacity(gone ? 0 : 1)
                    .accessibilityHidden(true)
                Text("See you later!").font(.title2.bold()).opacity(gone ? 0 : 1)
                if let problem {
                    VStack(spacing: Space.m) {
                        Text(verbatim: problem)
                            .font(.headline)
                            .multilineTextAlignment(.center)
                        Button("Cancel", role: .cancel, action: cancel)
                            .buttonStyle(.bordered)
                            .controlSize(.large)
                            .frame(minHeight: 44)
                    }
                    .padding(Space.l)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                }
            }
            .padding(Space.xl)
            .frame(maxWidth: .infinity)
            .animation(.easeOut(duration: 0.25), value: problem)
        }
        .transition(.opacity)
        .onAppear {
            withAnimation(.easeIn(duration: 0.3).delay(0.1)) { gone = true }  // with the board's flick
        }
        .accessibilityLabel(Text("Starting"))
    }
}

/// "Needs your help": why, in words, and two actions, the likely one filled (HIG: one prominent action). Stop is the
/// run bar's below. The run's own limits read as sentences, not reasons ("step limit reached", 2026-11-06).
struct HelpPanel: View {
    @ObservedObject var app: AppModel

    private var reason: String { app.help ?? "" }
    private var limit: Bool { reason == AgentLoop.stepLimitReason }
    private var stalled: Bool { reason.hasPrefix(AgentLoop.stallReason) }
    private var touchless: Bool { reason == TouchCheck.reason }
    private var repeating: Bool { reason == NoProgress.reason }  // a stall too (its prefix): the same buttons
    private var stillRepeat: Bool { reason == StillRepeat.reason }  // a stall too
    /// Model rounds failed in a row: "3 errors in a row" said nothing to users (2026-11-20); the agent words it.
    private var erring: Bool { reason.hasSuffix(AgentLoop.errorsReason) }
    @State private var sawDot: Bool?  // PointerQuestion's answer while the TouchCheck holds the run
    private var cause: TouchCheck.Cause {
        TouchCheck.cause(assistiveTouch: UIAccessibility.isAssistiveTouchRunning, status: app.board.status)
    }
    /// The TouchCheck stop asks first when its cause is a guess (PointerHelp.asks).
    private var asksDot: Bool { touchless && sawDot == nil && cause.guess }

    var body: some View {
        HeaderSection {
            VStack(alignment: .leading, spacing: Space.m) {
                Label { title } icon: { Image(systemName: "hand.raised.fill").foregroundStyle(Palette.warning) }
                    .font(.headline)
                if let detail {
                    Text(detail).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                } else if erring, let words = app.agent.helpMessage {  // already in the user's language
                    Text(verbatim: words).font(.subheadline).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                }
                if let since = app.helpSince {
                    // waited a minute or more, the user comes back: the banner may have been hidden by iOS
                    TimelineView(.periodic(from: since, by: 15)) { t in
                        if t.date.timeIntervalSince(since) >= 60 { MirroringNotificationsHint() }
                    }
                }
                if asksDot {
                    PointerQuestion { seen in
                        sawDot = seen
                        app.calibrator.userSeesPointer(seen)
                    }
                }
                HStack(spacing: Space.s) {
                    if touchless && sawDot == true && !app.takingOver && !app.pointer.absolute {  // nothing to calibrate
                        Button { stopAndCalibrate() } label: { Label("Stop and Calibrate", systemImage: "scope") }
                            .buttonStyle(BigButton())
                        Button("Keep Going") { app.answerHelp(.resume) }.buttonStyle(BigButton.tinted)
                    } else if app.takingOver {
                        Button { app.answerHelp(.resume) } label: { Label("Continue", systemImage: "play.fill") }
                            .buttonStyle(BigButton())
                        Button("Skip Step") { app.answerHelp(.skip) }.buttonStyle(BigButton.tinted)
                    } else if limit || touchless || erring {
                        Button { app.answerHelp(.resume) } label: {
                            Label(erring ? LocalizedStringKey("Continue") : "Keep Going", systemImage: "play.fill")
                        }
                        .buttonStyle(BigButton())
                        Button("Take Over") { app.takeOver() }.buttonStyle(BigButton.tinted)
                    } else {
                        Button { app.takeOver() } label: { Label("Take Over", systemImage: "hand.point.up.left.fill") }
                            .buttonStyle(BigButton())
                        Button(stalled ? "Keep Going" : "Skip Step") { app.answerHelp(stalled ? .resume : .skip) }
                            .buttonStyle(BigButton.tinted)
                    }
                }
            }
            .padding(.vertical, Space.xs)
        } header: {
            Text("Needs your help")
        }
        .onValueChange(of: app.help) { sawDot = nil }
    }

    /// The user sees the pointer: the taps land in the wrong place. End the run, then calibrate once it has ended.
    private func stopAndCalibrate() {
        app.answerHelp(.stop)
        Task {
            for _ in 0..<50 where app.agent.running { try? await Task.sleep(for: .milliseconds(200)) }
            guard !app.agent.running else { return }  // still ending: Calibrate on Home does it
            app.calibrator.calibrate(why: String(localized: "you can see the pointer"))
        }
    }

    private var title: Text {
        if limit { return Text("That's \(app.agent.stepLimit) steps") }
        if repeating { return Text("I keep repeating the same step") }
        if stillRepeat { return Text("The same step did nothing three times") }
        if stalled { return Text("The screen hasn't changed in a while") }
        if touchless { return Text("My taps aren't reaching the iPhone") }
        if erring { return Text("The AI service isn't answering") }
        return Text(verbatim: reason)
    }

    private var detail: LocalizedStringKey? {
        if app.takingOver { return "Do the step yourself, then tap Continue." }
        if touchless && sawDot == true {
            return app.pointer.absolute
                ? "The pointer is there, so my taps are landing in the wrong place. Do this step yourself, or keep going."
                : "The pointer is there, so my taps are landing in the wrong place. Stop and calibrate again, or keep going."
        }
        if asksDot { return nil }
        if touchless {  // the panel shows with the app in front: AssistiveTouch's state can be read
            let why = TouchCheck.diagnosis(assistiveTouch: UIAccessibility.isAssistiveTouchRunning,
                                           status: app.board.status)
            return "\(why) Then tap Keep Going."
        }
        if repeating { return "\(NoProgress.advice) Then tap Keep Going." }
        if stillRepeat { return "Do this step yourself, or let me try another way." }
        if limit { return "A safety limit. If the run is still getting somewhere, keep going." }
        if stalled { return "My taps may be missing. Do this step yourself, or let me try again." }
        return nil
    }
}

/// The run is paused for a lost link: what is missing, how long, and what (if anything) the user should do.
struct RecoveryPanel: View {
    @ObservedObject var app: AppModel
    let stage: Recovery.Stage

    var body: some View {
        HeaderSection {
            // Henry 2026-11-18: a blue icon on a red Stop beside a three-line bold title looked off; the big Stop
            // at the bottom already stops the run, so the card only says what is missing and for how long.
            HStack(alignment: .firstTextBaseline, spacing: Space.m) {
                if stage.ask {
                    Image(systemName: "hand.raised.fill").foregroundStyle(Palette.warning)
                } else {
                    ProgressView()
                }
                VStack(alignment: .leading, spacing: 4) {
                    Text(verbatim: app.recoveryStatus(stage).full).font(.body)
                    if app.recoveryLine(stage) != app.recoveryStatus(stage).full {
                        Text(verbatim: app.recoveryLine(stage)).font(.subheadline).foregroundStyle(.secondary)
                    }
                    Text(timerInterval: app.recoverySince...Date.distantFuture, countsDown: false)
                        .font(.footnote.monospacedDigit()).foregroundStyle(.secondary)
                }
            }
            // a frozen picture or mirroring gone: where to tap, as in setup (a new session sends a fresh keyframe)
            if stage.ask, stage.part == .frames || stage.part == .mirroring {
                MiniPhoneDemo(kind: stage.part == .frames ? .restartMirroring : .controlCenter)
                    .padding(.vertical, Space.s)
            }
        } header: {
            if stage.part == .frames {
                Text("Waiting for a screen image")
            } else {
                Text("Connection lost, run paused")
            }
        }
    }
}

/// Above the face on Home in Bluetooth mode after a long mirroring session or frozen video (MirrorHint): a quiet
/// one-line tip in grey, not a box (Henry 2026-11-20: the blue card was too loud). × hides it until mirroring
/// restarts; Don't Show Again sits in the long-press / × menu, not on a second line.
struct MirrorHintBanner: View {
    @ObservedObject var app: AppModel
    let busy: Bool  // a run starting or going: the tip waits

    var body: some View {
        if app.mirrorHintShown && !busy {
            HStack(spacing: Space.xs) {
                Text("Picture stuck? In Control Center tap Screen Mirroring › Stop Mirroring, then choose \(BoardName.current) again.")
                    .lineLimit(2)
                    .multilineTextAlignment(.center)
                    .contextMenu { Button("Don't Show Again") { app.dismissMirrorHint(forever: true) } }
                Menu {  // tap: hide for now; long press: for good
                    Button("Don't Show Again") { app.dismissMirrorHint(forever: true) }
                } label: {
                    Image(systemName: "xmark.circle.fill").imageScale(.small).frame(width: 28, height: 28)
                        .contentShape(Rectangle())
                } primaryAction: {
                    app.dismissMirrorHint(forever: false)
                }
                .tint(Color.secondary)
                .accessibilityLabel(Text("Close"))
            }
            .font(.caption)
            .foregroundStyle(.secondary)
            .padding(.horizontal, Space.l)
            .transition(.opacity)
        }
    }
}

/// While Screen Mirroring is on, iOS hides every notification unless Settings › Notifications › Screen Sharing ›
/// Allow Notifications is on (off by default), and a run always mirrors: a confirm waited unseen and unheard on the
/// 13 Pro, delivered but never shown (2026-11-30, #1395). The app can't read that switch, so it says where it is.
struct MirroringNotificationsHint: View {
    var body: some View {
        Label {
            Text("Didn't get a notification? While Screen Mirroring is on, iOS hides notifications: turn on Settings › Notifications › Screen Sharing › Allow Notifications. A Focus such as Sleep holds them too, unless it allows Time Sensitive notifications.")
                .fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: "bell.slash.fill").foregroundStyle(Palette.warning)
        }
        .font(.footnote)
    }
}
