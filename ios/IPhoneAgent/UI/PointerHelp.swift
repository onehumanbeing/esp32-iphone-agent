import SwiftUI
import UIKit

/// Home, under the status chips: why the board's pointer is not on this iPhone and how to fix it (PointerProof red),
/// or a quiet line while AssistiveTouch is off. Also checks the pointer once per board link while Home is open, so
/// the Pointer chip turns green on evidence and Start rarely has to look (2026-11-29: a user had every chip green,
/// the board's mouse on his Mac, and no pointer on the iPhone).
struct PointerHelp: View {
    @ObservedObject var app: AppModel
    @ObservedObject var calibrator: AutoCalibrator
    @ObservedObject var board: BoardLink
    let busy: Bool  // a run starting or going: no look, no panel
    @State private var assistiveTouch = UIAccessibility.isAssistiveTouchRunning
    @State private var switching = false
    @State private var error: String?
    @State private var sawDot: Bool?  // PointerQuestion's answer for this red verdict

    /// Ask "Can you see this gray dot?" first when the cause is a guess (the board reports nothing wrong); a cause the
    /// board or iOS reports (USB on a power bank, Bluetooth mouse not connected, AssistiveTouch off) is said at once.
    private var asks: Bool { sawDot == nil && cause.guess }

    private var cause: TouchCheck.Cause { TouchCheck.cause(assistiveTouch: assistiveTouch, status: board.status) }
    /// What the look needs; a change (a new link, mirroring back, a new calibration) looks again.
    private var lookKey: String {
        "\(board.connected) \(board.status?.ap ?? "") \(board.commands.links) \(calibrator.hasValidCalibration) \(busy) \(app.yieldsToCLI)"
    }

    var body: some View {
        // A VStack with a zero-size anchor, not a Group: an empty Group runs no `.task`, so the pointer look below
        // never ran once the AssistiveTouch card was gone and the chip stayed yellow (2026-11-29).
        VStack(spacing: 0) {
            Color.clear.frame(width: 0, height: 0)
            if calibrator.pointerMissing && !busy {
                panel
            }
        }
        .readsAssistiveTouch($assistiveTouch)
        .onValueChange(of: calibrator.pointerMissing) { _, red in if red { sawDot = nil } }  // a new red verdict asks again
        .task(id: lookKey) {
            // a computer CLI has the board: the look's `stream on`, `release` and `home` would end its session
            guard board.connected, board.status?.ap == "streaming", calibrator.hasValidCalibration, !busy, !app.yieldsToCLI else { return }
            // the stream's first frames after mirroring or a reconnect; "can't tell" (no fresh frame yet: 0.8 s after
            // `stream on` on 2026-11-29) looks again a little later instead of leaving the chip yellow
            for wait in [1.5, 3, 5, 10, 20] {  // the video link may still be switching ble -> wifi
                try? await Task.sleep(for: .seconds(wait))
                guard !Task.isCancelled else { return }
                if await calibrator.prove() != nil { return }
            }
        }
    }

    private var panel: some View {
        Panel {
            VStack(alignment: .leading, spacing: Space.s) {
                Label("I can't see the pointer on this iPhone", systemImage: "cursorarrow.slash")
                    .font(.subheadline.weight(.semibold)).foregroundStyle(Palette.warning)
                if asks {
                    PointerQuestion { seen in
                        sawDot = seen
                        calibrator.userSeesPointer(seen)
                    }
                } else {
                switch cause {
                case .otherHost:
                    Text("The board's Bluetooth mouse may be connected to another device, such as a Mac or iPad.")
                    step(1, "Turn Bluetooth off on that Mac or iPad, or forget \(BoardName.current) there.")
                    step(2, "On this iPhone, open Settings › Bluetooth, tap (i) next to \(BoardName.current) and choose Forget This Device.")
                    step(3, "Unplug the board's power for 5 seconds, then plug it back in.")
                    step(4, "Tap Pair Again and pair it under AssistiveTouch › Devices › Bluetooth Devices.")
                default:
                    Text(TouchCheck.diagnosis(assistiveTouch: assistiveTouch, status: board.status))
                }
                if let error { Text(error).foregroundStyle(.red) }
                HStack(spacing: Space.s) {
                    Button {
                        Task { await calibrator.prove() }
                    } label: {
                        if calibrator.proving { ProgressView().controlSize(.mini) } else { Label("Check Again", systemImage: "arrow.clockwise") }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(calibrator.proving || switching)
                    if cause.pairs {
                        Button { app.setupPage = .act } label: { Label("Pair Again", systemImage: "link") }.buttonStyle(.bordered)
                    } else if cause == .usbNotOnPhone && board.status?.hidm != nil {  // a --dual-hid board can switch
                        Button("Switch the Board to Bluetooth") { switchToBluetooth() }
                            .buttonStyle(.bordered).disabled(switching)
                    }
                }
                .controlSize(.small).buttonBorderShape(.capsule).padding(.top, Space.xs)
                }
            }
            .font(.footnote)
        }
        .padding(.horizontal, Space.l)
    }

    /// USB input on a power bank: the board becomes a Bluetooth mouse (it restarts), then pairs on the setup page.
    private func switchToBluetooth() {
        switching = true
        error = nil
        Task {
            do {
                try await BluetoothSteps.switchInput(to: "ble", on: board)
                app.setupPage = .act
            } catch {
                self.error = String(localized: "The board did not switch: \(error.localizedDescription)")
            }
            switching = false
        }
    }

    private func step(_ n: Int, _ text: LocalizedStringKey) -> some View {
        Label { Text(text) } icon: { Image(systemName: "\(n).circle") }
    }
}

/// AssistiveTouch is off: iOS shows no pointer for the board's mouse. A warning-tinted card (Henry 2026-11-29: the
/// orange caption under the chips looked broken), the Settings path and a way there.
struct AssistiveTouchOffCard: View {
    var body: some View {
        VStack(alignment: .leading, spacing: Space.s) {
            Label("AssistiveTouch is off", systemImage: "hand.point.up.left.fill")
                .font(.subheadline.weight(.semibold)).foregroundStyle(Palette.warning)
            Text("iOS shows no pointer without it. Turn it on: Settings › Accessibility › Touch › AssistiveTouch.")
                .font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            Button("Open Settings") {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            }
            .buttonStyle(.borderedProminent).tint(Palette.warning)
            .controlSize(.small).buttonBorderShape(.capsule).padding(.top, Space.xs)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(Space.m)
        .background(Palette.warning.opacity(0.12), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
    }
}

extension View {
    /// Keeps `value` on UIAccessibility.isAssistiveTouchRunning: on its change and when the app comes back (Settings).
    func readsAssistiveTouch(_ value: Binding<Bool>) -> some View {
        self
            .onReceive(NotificationCenter.default.publisher(for: UIAccessibility.assistiveTouchStatusDidChangeNotification)) { _ in
                value.wrappedValue = UIAccessibility.isAssistiveTouchRunning
            }
            .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
                value.wrappedValue = UIAccessibility.isAssistiveTouchRunning
            }
    }
}
