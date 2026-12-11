import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

@main
struct AgentActivityBundle: WidgetBundle {
    var body: some Widget {
        AgentLiveActivity()
        AgentStatusWidget()
        if #available(iOS 18.0, *) {
            RunLastIntentControl()
            QuickTaskControl()
            StopAgentControl()
        }
    }
}

/// The Live Activity and Dynamic Island: running (eyes, "3/12", current step, Stop), needs help
/// (Continue / Skip / Stop), the 3-2-1 before a recording, and recording a demonstration (red dot, timer, Stop).
struct AgentLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: AgentActivityAttributes.self) { context in
            LockScreenView(context: context)
                .activityBackgroundTint(Color.black.opacity(0.85))
                .activitySystemActionForegroundColor(.white)
                .widgetURL(link(context))
        } dynamicIsland: { context in
            let s = context.state, stuck = s.stuck(context.isStale)
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Eyes(state: s, stuck: stuck).padding(4).frame(width: 44, height: 44).padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Counter(state: s).font(.headline).lineLimit(1).minimumScaleFactor(0.6).padding(.trailing, 4)
                }
                DynamicIslandExpandedRegion(.center) {
                    if s.phase == .standby { Text("Ready for a task").font(.headline) }
                    else { Text(verbatim: context.attributes.task).font(.headline).lineLimit(1) }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    // The expanded island has a fixed height: a waiting timer replaces the progress bar, and the
                    // buttons are small (2026-11-13: board lost mid-run, the buttons were cut off at the bottom).
                    VStack(alignment: .leading, spacing: 6) {
                        Says(state: s, full: true, stuck: stuck).font(.subheadline.weight(.semibold))
                        if let since = s.waitingSince, !s.finished {
                            Text(since, style: .timer).monospacedDigit().font(.footnote)
                                .timerAccessibility("Waiting time")
                        }
                        if s.line != s.labelFull && (s.phase != .running || s.finished) {
                            Text(verbatim: s.line).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
                        }
                        if s.phase == .running && (s.waitingSince == nil || s.finished) {
                            StepBar(state: s)
                        }
                        if !s.finished { Buttons(state: s, run: context.attributes.runID).controlSize(.small) }
                        if s.asksVerdict && !context.isStale { VerdictButtons(run: context.attributes.runID) }
                    }
                }
            } compactLeading: {
                if s.phase == .recording {
                    Image(systemName: "record.circle.fill").foregroundStyle(.red)
                } else if s.phase == .countdown {
                    Image(systemName: "record.circle").foregroundStyle(.white)
                } else {
                    Eyes(state: s, stuck: stuck).padding(CountRing.shown(s) ? 5 : 3).frame(width: 24, height: 24).overlay { CountRing(state: s) }
                }
            } compactTrailing: {
                if (s.phase == .recording || s.phase.countsDown) && !s.finished {
                    Counter(state: s).font(.caption).frame(maxWidth: 44)
                } else {
                    Says(state: s, full: false, stuck: stuck).font(.caption.bold()).frame(width: 92, alignment: .trailing)
                }
            } minimal: {
                if s.phase == .recording {
                    Image(systemName: "record.circle.fill").foregroundStyle(.red)
                } else if s.phase.countsDown && !s.finished {
                    Counter(state: s).font(.caption2)
                } else {
                    // Screen Mirroring shares the island during a run and leaves only this bubble: the face.
                    AgentMinimalStatus(state: s, stuck: stuck).scaleEffect(CountRing.shown(s) ? 0.8 : 1).overlay { CountRing(state: s) }
                }
            }
            .widgetURL(link(context))
            .keylineTint(s.phase == .help ? .orange : s.phase == .recording ? .red : .white)
        }
    }
}

/// The task's own count when the agent gave one (green, done of total), else the steps of the step limit.
private struct StepBar: View {
    let state: AgentActivityAttributes.ContentState
    var body: some View {
        if let share = state.countShare {
            ProgressView(value: share).tint(.green)
        } else {
            ProgressView(value: Double(min(state.step, state.limit)), total: Double(max(state.limit, 1))).tint(.white)
        }
    }
}

/// A green ring around the face for the task's count (Henry 2026-11-17: steps without an estimate are useless).
/// With the ring on, the face and its words inside shrink a little so they clear it (Henry 2026-11-18).
private struct CountRing: View {
    let state: AgentActivityAttributes.ContentState
    static func shown(_ state: AgentActivityAttributes.ContentState) -> Bool { state.countShare != nil && !state.finished }
    var body: some View {
        if let share = state.countShare, !state.finished {
            ZStack {
                Circle().stroke(Color.green.opacity(0.25), lineWidth: 2)
                Circle().trim(from: 0, to: share).stroke(Color.green, style: StrokeStyle(lineWidth: 2, lineCap: .round))
                    .rotationEffect(.degrees(-90))
            }
        }
    }
}

/// Standby opens the quick task sheet; anything else its run.
private func link(_ context: ActivityViewContext<AgentActivityAttributes>) -> URL {
    if context.state.opensApp == true { return AgentActivityAttributes.openURL }  // the agent opening an app through it
    return context.state.phase == .standby ? AgentActivityAttributes.quickURL : AgentActivityAttributes.url(run: context.attributes.runID)
}

/// "3/12" while running, 3-2-1 before a recording, the elapsed time while recording.
private struct Counter: View {
    let state: AgentActivityAttributes.ContentState
    var body: some View {
        if state.phase.countsDown && !state.finished {
            // The system counts down on its own; the app switches to recording when it ends.
            Text(timerInterval: state.since.addingTimeInterval(-10)...state.since, countsDown: true)
                .monospacedDigit().foregroundStyle(.white).multilineTextAlignment(.trailing)
                .timerAccessibility("Countdown")
        } else if state.phase == .recording && !state.finished {
            Text(state.since, style: .timer)
                .monospacedDigit().foregroundStyle(.red).multilineTextAlignment(.trailing)
                .timerAccessibility("Recording time")
        } else if state.phase != .standby {
            if let done = state.done, let total = state.total {
                Text(verbatim: "\(done)/\(total)").monospacedDigit().foregroundStyle(.green)
            } else {
                Text(verbatim: "\(state.step)/\(state.limit)").monospacedDigit().foregroundStyle(.secondary)
            }
        }
    }
}

private extension View {
    /// A fixed label instead of the live timer text. Archiving the Live Activity encodes a timer's accessibility
    /// text, and SwiftUI aborts there (NSRangeException in ResolvableTextSegmentAttribute, TestFlight 1.0.1 (9)).
    func timerAccessibility(_ label: LocalizedStringKey) -> some View {
        accessibilityElement(children: .ignore).accessibilityLabel(Text(label))
    }
}

/// A run that says it is done: was it right? (RunVerdictIntent; shown until the state goes stale.)
private struct VerdictButtons: View {
    let run: String
    var body: some View {
        HStack(spacing: 8) {
            IntentButton(intent: RunVerdictIntent(run: run, correct: true), fallback: AgentActivityAttributes.url(run: run)) {
                Label("Correct", systemImage: "hand.thumbsup.fill").frame(maxWidth: .infinity)
            }
            .tint(.green)
            IntentButton(intent: RunVerdictIntent(run: run, correct: false), fallback: AgentActivityAttributes.url(run: run)) {
                Label("Wrong", systemImage: "hand.thumbsdown.fill").frame(maxWidth: .infinity)
            }
            .tint(.gray)
        }
        .buttonStyle(.borderedProminent)
    }
}

private struct Buttons: View {
    let state: AgentActivityAttributes.ContentState
    let run: String
    /// iOS 16 can't run an intent from here: the buttons open the run (Stop and Pause are on its page).
    private var open: URL { AgentActivityAttributes.url(run: run) }
    var body: some View {
        HStack(spacing: 8) {
            switch state.phase {
            case .help:
                IntentButton(intent: ContinueAgentIntent(), fallback: open) { Label("Continue", systemImage: "play.fill").frame(maxWidth: .infinity) }
                    .tint(.green)
                IntentButton(intent: SkipStepIntent(), fallback: open) { Label("Skip", systemImage: "forward.fill").frame(maxWidth: .infinity) }
                    .tint(.gray)
                IntentButton(intent: StopAgentIntent(), fallback: open) { Image(systemName: "stop.fill") }.tint(.red)
            case .countdown, .recording:
                IntentButton(intent: StopRecordingIntent(), fallback: open) {
                    Label("Finish Recording", systemImage: "stop.fill").frame(maxWidth: .infinity)
                }
                .tint(.red)
            case .standby:
                ForEach(state.picks ?? [], id: \.self) { pick in
                    IntentButton(intent: RunSavedIntentIntent(intent: SavedIntentEntity(pick)), fallback: AgentActivityAttributes.quickURL) {
                        Label { Text(verbatim: pick.name).lineLimit(1) } icon: { Image(systemName: pick.symbol) }
                            .frame(maxWidth: .infinity)
                    }
                    .tint(.gray)
                }
                Link(destination: AgentActivityAttributes.quickURL) {
                    Label("New Task", systemImage: "plus").frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent).tint(.blue)
            case .running:
                IntentButton(intent: PauseAgentIntent(), fallback: open) { Label("Pause", systemImage: "pause.fill").frame(maxWidth: .infinity) }
                    .tint(.gray)
                Link(destination: AgentActivityAttributes.quickURL) { Image(systemName: "text.bubble") }
                    .buttonStyle(.borderedProminent).tint(.blue)
                    .accessibilityLabel(Text("Add to the task"))
                IntentButton(intent: StopAgentIntent(), fallback: open) { Label("Stop", systemImage: "stop.fill").frame(maxWidth: .infinity) }
                    .tint(.red)
            case .resuming:
                IntentButton(intent: StopAgentIntent(), fallback: open) { Label("Stop", systemImage: "stop.fill").frame(maxWidth: .infinity) }
                    .tint(.red)
            case .paused:
                IntentButton(intent: UnpauseAgentIntent(), fallback: open) { Label("Continue", systemImage: "play.fill").frame(maxWidth: .infinity) }
                    .tint(.green)
                IntentButton(intent: StopAgentIntent(), fallback: open) { Label("Stop", systemImage: "stop.fill").frame(maxWidth: .infinity) }
                    .tint(.red)
            }
        }
        .buttonStyle(.borderedProminent)
    }
}

/// The character's face without the USB tab. Widgets do not animate on their own, but between updates a
/// new `look` springs toward the gesture's target and a new mood morphs the expression. Stuck: "×" eyes.
private struct Eyes: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let state: AgentActivityAttributes.ContentState
    var stuck = false
    var body: some View {
        AgentFace(mood: state.mood, look: state.look, lookRange: 2.4, animated: false, showsTab: false, crossed: stuck)
            .animation(reduceMotion ? nil : .easeInOut(duration: 0.3), value: state)
    }
}

/// What the character says ("Thinking…", "Tapping Clock", "Done!"), colored by how things stand.
/// Stuck (iOS suspended the app): "Paused by iOS — tap to continue" instead.
private struct Says: View {
    let state: AgentActivityAttributes.ContentState
    let full: Bool
    var stuck = false
    var body: some View {
        let text = stuck ? (full ? StuckText.full : StuckText.short) : full ? state.labelFull : state.label
        Text(verbatim: text.isEmpty ? state.line : text)
            .lineLimit(1)
            .minimumScaleFactor(0.75)
            .foregroundStyle(color)
            .contentTransition(.opacity)
            .animation(.easeInOut(duration: 0.3), value: state)  // the same beat as the face
    }

    private var color: Color {
        if state.phase == .help { return .orange }
        if state.finished { return state.mood == .success ? .green : state.mood == .failure ? .orange : .secondary }
        return .white
    }
}

private struct LockScreenView: View {
    let context: ActivityViewContext<AgentActivityAttributes>

    var body: some View {
        let s = context.state, stuck = s.stuck(context.isStale)
        HStack(alignment: .top, spacing: 14) {
            if (s.phase == .recording || s.phase == .countdown) && !s.finished {
                Image(systemName: s.phase == .recording ? "record.circle.fill" : "record.circle")
                    .font(.system(size: 40)).foregroundStyle(s.phase == .recording ? .red : .white).frame(width: 52)
            } else {
                Eyes(state: s, stuck: stuck).frame(width: 52, height: 52)
            }
            VStack(alignment: .leading, spacing: 6) {
                if let name = context.attributes.name {
                    Text(verbatim: name).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                }
                HStack {
                    if s.phase == .standby { Text("Ready for a task").font(.headline) }
                    else { Text(verbatim: context.attributes.task).font(.headline).lineLimit(1) }
                    Spacer()
                    Counter(state: s).font(.subheadline)
                }
                if !s.finished && (stuck || !s.labelFull.isEmpty) {
                    Says(state: s, full: true, stuck: stuck).font(.subheadline.weight(.semibold))
                }
                if s.phase != .running || s.finished {
                    Text(verbatim: s.line).font(.subheadline).foregroundStyle(.secondary).lineLimit(2)
                }
                if s.finished {
                    Label(s.mood == .success ? "Done · tap to review" : "Ended · tap to review",
                          systemImage: s.mood == .success ? "checkmark.circle.fill" : "play.circle")
                        .font(.footnote.weight(.semibold))
                    if s.asksVerdict && !context.isStale { VerdictButtons(run: context.attributes.runID).controlSize(.small) }
                } else {
                    if s.phase == .running {
                        StepBar(state: s)
                    }
                    Buttons(state: s, run: context.attributes.runID).controlSize(.small)
                }
            }
        }
        .foregroundStyle(.white)
        .padding(16)
    }
}
