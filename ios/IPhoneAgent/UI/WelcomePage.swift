import SwiftUI

/// Only the last frame contains setup controls. Moving through the illustration never grants consent.
struct WelcomePage: View {
    let accepted: Bool
    let boardQuestion: BoardQuestionPanel?
    let primaryTitle: LocalizedStringKey
    let primaryEnabled: Bool
    let primary: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.colorScheme) private var scheme
    @Environment(\.scenePhase) private var phase
    @State private var lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled
    @State private var page = 0
    @GestureState private var dragging = false
    @State private var drag: Double = 0

    private static let frames: [(title: LocalizedStringKey, detail: LocalizedStringKey)] = [
        ("Meet Manina", "You start the task. Manina uses an ESP32 board to tap on your behalf."),
        ("Your ESP32 board", "The board pairs over Bluetooth and works as a USB or Bluetooth mouse."),
        ("What the AI sees", "With your permission, your AI provider receives your task and a screenshot at each step."),
        ("Set up Manina", "Connect your board, then set up screen sharing, the pointer and your AI model.")
    ]
    private var last: Int { Self.frames.count - 1 }
    private var handoff: Bool { page == last }
    private var still: Bool { reduceMotion || lowPower }
    private var progress: Double { min(Double(last), max(0, Double(page) + (still ? 0 : drag))) }
    private var spring: Animation? { still ? nil : .interactiveSpring(response: 0.52, dampingFraction: 0.86) }

    var body: some View {
        GeometryReader { proxy in
            VStack(spacing: 0) {
                header
                ScrollView {
                    VStack(spacing: 0) {
                        WelcomeStage(progress: progress, moving: !still && phase == .active)
                            .frame(height: stageHeight(proxy.size))
                            .accessibilityHidden(true)
                        indicator
                        if handoff {
                            setup
                        } else {
                            ZStack {
                                ForEach(0..<last, id: \.self) { index in
                                    caption(index)
                                        .opacity(max(0, 1 - 2 * abs(progress - Double(index))))
                                        .accessibilityHidden(index != page)
                                }
                            }
                        }
                    }
                    .padding(.bottom, Space.l)
                    .frame(maxWidth: .infinity, minHeight: max(0, proxy.size.height - 148))
                    .contentShape(Rectangle())
                }
                .scrollBounceBehavior(.basedOnSize)
                .simultaneousGesture(swipe(width: proxy.size.width))
                .onValueChange(of: dragging) { _, active in
                    if !active && drag != 0 { withAnimation(spring) { drag = 0 } }
                }
                if !handoff || primaryEnabled {
                    Button {
                        if handoff { primary() } else { select(page + 1) }
                    } label: {
                        HStack(spacing: Space.s) {
                            Text(handoff ? primaryTitle : "Continue")
                            if !handoff && !typeSize.isAccessibilitySize {
                                Image(systemName: "arrow.right").accessibilityHidden(true)
                            }
                        }
                        .padding(.vertical, Space.xs)
                    }
                    .buttonStyle(BigButton(tint: Palette.ink, ink: Palette.background))
                    .accessibilityIdentifier(handoff ? "welcome-start" : "welcome-next")
                    .padding(.top, Space.s)
                    .padding(.bottom, Space.l)
                }
            }
            .padding(.horizontal, Space.xl)
            .padWidth(560)
        }
        .tint(Palette.ink)
        .background((scheme == .dark ? Color(white: 0.08) : Color(red: 0.967, green: 0.963, blue: 0.95)).ignoresSafeArea())
        .onReceive(NotificationCenter.default.publisher(for: .NSProcessInfoPowerStateDidChange)) { _ in
            lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled
        }
    }

    private func stageHeight(_ size: CGSize) -> CGFloat {
        let fraction = typeSize.isAccessibilitySize ? 0.2 : handoff ? 0.37 : 0.51
        return min(size.width * 1.1, min(510, max(160, size.height * fraction)))
    }

    private var header: some View {
        HStack(spacing: Space.s) {
            if page > 0 {
                Button { select(page - 1) } label: {
                    Label("Back", systemImage: "chevron.left").labelStyle(.iconOnly)
                        .frame(width: 44, height: 44)
                }
                .padding(.leading, -Space.m)
            }
            if !typeSize.isAccessibilitySize {
                Text(verbatim: "Manina").font(.title2.bold()).tracking(-0.8)
            }
            Spacer()
            if !handoff {
                Button("Skip intro") { select(last) }
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.secondary)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("welcome-skip")
            }
        }
        .buttonStyle(.plain)
        .frame(minHeight: 52)
    }

    private var indicator: some View {
        HStack(spacing: 6) {
            ForEach(Self.frames.indices, id: \.self) { index in
                Capsule()
                    .fill(Palette.ink.opacity(index == page ? 1 : 0.18))
                    .frame(width: index == page ? 22 : 6, height: 6)
            }
        }
        .frame(height: 44)
        .accessibilityElement()
        .accessibilityLabel(Text("Step \(page + 1) of \(Self.frames.count)"))
        .accessibilityAdjustableAction { direction in
            select(page + (direction == .increment ? 1 : -1))
        }
    }

    private func caption(_ index: Int) -> some View {
        VStack(spacing: Space.m) {
            Text(Self.frames[index].title)
                .font(.largeTitle.bold())
                .tracking(-0.9)
                .accessibilityAddTraits(.isHeader)
            Text(Self.frames[index].detail)
                .font(.body)
                .foregroundStyle(.secondary)
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: 350)
        .fixedSize(horizontal: false, vertical: true)
        .padding(.horizontal, Space.s)
    }

    private var setup: some View {
        VStack(spacing: Space.l) {
            if let boardQuestion { boardQuestion } else { caption(last) }
            Panel {
                if accepted {
                    DisclosureGroup {
                        risks
                    } label: { riskTitle }
                } else {
                    riskTitle
                    risks
                }
            }
        }
    }

    private var riskTitle: some View {
        Label("Privacy and risks", systemImage: "exclamationmark.shield").font(.body.weight(.semibold))
    }

    private var risks: some View {
        Text(Disclaimer.text).font(.footnote).foregroundStyle(.secondary).padding(.top, Space.s)
    }

    private func swipe(width: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 16)
            .updating($dragging) { _, active, _ in active = true }
            .onChanged { value in
                guard abs(value.translation.width) > abs(value.translation.height) else { return }
                drag = min(1, max(-1, -value.translation.width / max(1, width * 0.8)))
            }
            .onEnded { value in
                guard abs(value.translation.width) > abs(value.translation.height),
                      abs(value.predictedEndTranslation.width) > width * 0.24 else { return }
                select(page + (value.translation.width < 0 ? 1 : -1))
            }
    }

    private func select(_ index: Int) {
        guard Self.frames.indices.contains(index), index != page else { return }
        withAnimation(spring) {
            drag = 0
            page = index
        }
        Haptics.tick()
    }
}
