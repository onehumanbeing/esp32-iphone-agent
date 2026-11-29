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
    @State private var answer: Bool?
    @State private var circling = false
    @State private var look = CGPoint.zero
    @State private var cardFrame = CGRect.zero
    @State private var failed: String?

    private var wireless: Bool { board.status?.isWirelessHID == true }
    private var ready: Bool { board.connected && assistiveTouch && !calibrator.busy }

    var body: some View {
        VStack(alignment: .leading, spacing: Space.m) {
            Text("Can you see the pointer?").font(.headline)
            stage
            if !assistiveTouch {
                warning(TouchCheck.assistiveTouchOff)
            } else if answer == false {
                warning(TouchCheck.diagnosis(assistiveTouch: true, wireless: wireless))
                if wireless {
                    Button("Pair Again") { app.setupPage = .act }.buttonStyle(.bordered).controlSize(.small)
                }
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
        .padding(Space.l)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Palette.surface))
        .onReceive(NotificationCenter.default.publisher(for: UIAccessibility.assistiveTouchStatusDidChangeNotification)) { _ in
            assistiveTouch = UIAccessibility.isAssistiveTouchRunning
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
            assistiveTouch = UIAccessibility.isAssistiveTouchRunning  // back from Settings
        }
        .task(id: "\(ready) \(answer.map(String.init) ?? "-")") {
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

    @ViewBuilder private var buttons: some View {
        if !assistiveTouch {
            Button {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            } label: { Label("Open Settings", systemImage: "gear") }
                .buttonStyle(.borderedProminent).controlSize(.small).buttonBorderShape(.capsule)
        } else if answer == nil {
            HStack(spacing: Space.s) {
                Button { reply(true) } label: { Text("Yes, I see it") }.buttonStyle(.borderedProminent)
                Button { reply(false) } label: { Text("No dot") }.buttonStyle(.bordered)
            }
            .controlSize(.small).buttonBorderShape(.capsule).disabled(!board.connected)
        } else {
            Button { answer = nil; failed = nil } label: { Text("Check Again") }
                .buttonStyle(.bordered).controlSize(.small).buttonBorderShape(.capsule)
        }
    }

    private func warning(_ text: String) -> some View {
        Label(text, systemImage: "exclamationmark.triangle.fill")
            .font(.footnote).foregroundStyle(.primary)
            .padding(Space.m)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(Palette.warning.opacity(0.15)))
    }

    private func reply(_ seen: Bool) {
        answer = seen
        circling = false
        look = .zero
        Analytics.capture("pointer_see_check", ["seen": seen, "assistive_touch": assistiveTouch, "wireless": wireless,
                                                "calibrated": pointer.calibrated])
        DebugLog.write("pointer see check: user says \(seen ? "seen" : "not seen") (wireless \(wireless), calibrated \(pointer.calibrated))")
        if seen { Haptics.success(); onSeen?() }
    }

    /// Calibrated: put the pointer at Manina first. Then circles of relative moves, Manina's eyes in step, until the
    /// user answers or leaves (the task is cancelled). A send error just ends the circling; the buttons stay.
    private func circle() async {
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
        .background(Palette.grouped)
        .navigationTitle("Pointer Check")
        .navigationBarTitleDisplayMode(.inline)
    }
}
