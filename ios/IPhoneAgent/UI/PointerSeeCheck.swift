import SwiftUI
import UIKit

/// "Can you see the pointer?": the board circles its pointer around Manina on a gray card (Manina's eyes follow it)
/// and the user answers. The earliest point the pointer can show, before any calibration, so a phone that never shows
/// it (AssistiveTouch off, the mouse on another device, a USB board on a charger) is caught on the spot with the fix,
/// instead of a calibration that fails without saying why. Onboarding (ActPage) and Settings › Board.
struct PointerSeeCheck: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink
    @ObservedObject var calibrator: AutoCalibrator
    @ObservedObject var pointer: Pointer
    var onSeen: (() -> Void)? = nil
    @State private var assistiveTouch = UIAccessibility.isAssistiveTouchRunning
    @State var answer: Bool?  // internal: tests draw each answer
    @State private var circling = false
    @State private var look = CGPoint.zero
    @State private var cardFrame = CGRect.zero
    @State private var failed: String?

    /// Calibrated: where the card is, in 20 pt steps, so the circle follows it when the card moves (a scroll, or the
    /// push from Settings › Board: the frame read at appear was ~90 pt low while the navigation bar settled, 13 Pro
    /// 2026-11-30).
    private var placeKey: String {
        pointer.calibrated ? "\(Int(cardFrame.midX / 20)) \(Int(cardFrame.midY / 20))" : "-"
    }
    private var wireless: Bool { board.status?.isWirelessHID == true }
    private var ready: Bool { board.connected && !calibrator.busy }  // not on isAssistiveTouchRunning: false with it on (iOS 27)

    var body: some View {
        VStack(alignment: .leading, spacing: Space.m) {
            Text("Can you see the pointer?").font(.headline)
            stage
            if answer == false {
                notSeen(TouchCheck.diagnosis(assistiveTouch: true, status: board.status))
                RelativePointerOffer(calibrator: calibrator)
            } else if answer == true {
                Label("Great, the board's pointer reaches this iPhone.", systemImage: "checkmark.circle.fill")
                    .font(.subheadline).foregroundStyle(Palette.ok)
            } else {
                Text(pointer.calibrated
                     ? "I'm circling the pointer around me. Do you see a round gray dot moving?"
                     : "I'm moving the pointer in small circles. Do you see a round gray dot moving anywhere on the screen?")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            if let failed { Text(verbatim: failed).font(.footnote).foregroundStyle(.secondary) }
            buttons
        }
        .frame(maxWidth: .infinity, alignment: .leading)  // no card of its own (Henry 2026-11-30): the page is the card
        .onReceive(NotificationCenter.default.publisher(for: UIAccessibility.assistiveTouchStatusDidChangeNotification)) { _ in
            assistiveTouch = UIAccessibility.isAssistiveTouchRunning
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
            assistiveTouch = UIAccessibility.isAssistiveTouchRunning  // back from Settings
        }
        .task(id: "\(ready) \(answer.map(String.init) ?? "-") \(placeKey)") {
            guard ready, answer == nil else { return }
            await circle()
        }
    }

    /// Manina on a gray card; the pointer goes around it.
    private var stage: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 16, style: .continuous).fill(Color(uiColor: .systemGray5))
            PokeableFace(mood: answer == true ? .success : answer == false ? .failure : .idle, look: look)
                .frame(width: 84, height: 94)
        }
        .frame(height: 200)
        .background(GeometryReader { g in
            Color.clear.onAppear { cardFrame = g.frame(in: .global) }
                .onValueChange(of: g.frame(in: .global)) { _, f in cardFrame = f }
        })
        .accessibilityHidden(true)
    }

    /// One row, each with its icon (Henry 2026-11-30: Check Again and Pair Again on two lines, no icons).
    private var buttons: some View {
        HStack(spacing: Space.s) {
            if answer == nil {
                Button { reply(true) } label: { Label("Yes, I see it", systemImage: "eye") }.buttonStyle(.borderedProminent)
                Button { reply(false) } label: { Label("No dot", systemImage: "eye.slash") }.buttonStyle(.bordered)
                    .disabled(!board.connected)
            } else {
                Button { answer = nil; failed = nil } label: { Label("Check Again", systemImage: "arrow.clockwise") }
                    .buttonStyle(.bordered)
                if answer == false && wireless {
                    Button { app.setupPage = .act } label: { Label("Pair Again", systemImage: "link") }
                        .buttonStyle(.borderedProminent).tint(Palette.warning)
                }
            }
        }
        .controlSize(.small).buttonBorderShape(.capsule)
        .disabled(answer == nil && !board.connected)
    }

    /// "No dot": what is likely wrong, as a plain line with a mark (no tinted box).
    private func notSeen(_ text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: Space.s) {
            Image(systemName: "exclamationmark.circle.fill").foregroundStyle(Palette.warning)
            VStack(alignment: .leading, spacing: 2) {
                Text("The pointer isn't reaching this iPhone").font(.subheadline.weight(.semibold))
                Text(verbatim: text).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func reply(_ seen: Bool) {
        answer = seen
        circling = false
        look = .zero
        Analytics.capture("pointer_see_check", ["seen": seen, "assistive_touch": assistiveTouch, "wireless": wireless,
                                                "calibrated": pointer.calibrated])
        DebugLog.write("pointer see check: user says \(seen ? "seen" : "not seen") (wireless \(wireless), calibrated \(pointer.calibrated))")
        if seen { calibrator.pointerWorks("the user sees it"); Haptics.success(); onSeen?() }
        else { calibrator.pointerNotSeen("the user doesn't see it") }
    }

    /// Calibrated: put the pointer at Manina first. Then circles of relative moves, Manina's eyes in step, until the
    /// user answers or leaves (the task is cancelled). A send error just ends the circling; the buttons stay.
    private func circle() async {
        // Let the layout settle (a push, the bar's title) first: a frame change in this time starts over (placeKey).
        guard (try? await Task.sleep(for: .milliseconds(400))) != nil else { return }
        circling = true
        defer { circling = false }
        let device = pointer.device
        if pointer.calibrated, cardFrame.width > 0 {
            let screen = UIScreen.main.bounds
            try? await pointer.point(cardFrame.midX / screen.width, cardFrame.midY / screen.height)
        }
        let n = 12, r = 40.0  // mouse units: a circle about the card's size at the usual tracking speed
        var at = CGPoint(x: r, y: 0)
        do {
            try await device.send("move \(Int(r)) 0")  // onto the circle's edge
            while !Task.isCancelled && answer == nil {
                for i in 1...n {
                    let a = Double(i) / Double(n) * 2 * .pi
                    let next = CGPoint(x: r * cos(a), y: r * sin(a))
                    try await device.send("move \(Int((next.x - at.x).rounded())) \(Int((next.y - at.y).rounded()))")
                    at = CGPoint(x: at.x + (next.x - at.x).rounded(), y: at.y + (next.y - at.y).rounded())
                    withAnimation(.easeInOut(duration: 0.12)) { look = CGPoint(x: cos(a), y: sin(a)) }
                    try await Task.sleep(for: .milliseconds(120))
                }
            }
        } catch is CancellationError {
        } catch {
            failed = error.localizedDescription
        }
    }
}

/// Settings › Board › Can You See the Pointer?
struct PointerSeeCheckPage: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink

    var body: some View {
        ScrollView {
            PointerSeeCheck(app: app, board: board, calibrator: app.calibrator, pointer: app.pointer)
                .padding(Space.l)
        }
        .background(Palette.surface)
        .navigationTitle("Pointer Check")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// The absolute pointer was not seen `AutoCalibrator.relativeOfferAfter` times in a row: one line and a one-tap
/// switch to the relative pointer (`ptrmode rel`, then a calibration). Never switched without the user's tap.
struct RelativePointerOffer: View {
    @ObservedObject var calibrator: AutoCalibrator

    var body: some View {
        if calibrator.offersRelative || calibrator.switchingToRelative {
            VStack(alignment: .leading, spacing: Space.s) {
                Text("The pointer still isn't showing. The relative pointer may work better.")
                    .font(.footnote).fixedSize(horizontal: false, vertical: true)
                Button { calibrator.switchToRelative() } label: {
                    Label(calibrator.switchingToRelative ? "Switching to the relative pointer…" : "Use Relative Pointer",
                          systemImage: "cursorarrow.motionlines")
                }
                .buttonStyle(.borderedProminent).controlSize(.small).buttonBorderShape(.capsule)
                .disabled(calibrator.switchingToRelative)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}
