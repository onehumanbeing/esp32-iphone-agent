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

    private var cause: TouchCheck.Cause { TouchCheck.cause(assistiveTouch: assistiveTouch, status: board.status) }
    /// What the look needs; a change (a new link, mirroring back, a new calibration) looks again.
    private var lookKey: String {
        "\(board.connected) \(board.status?.ap ?? "") \(board.commands.links) \(calibrator.hasValidCalibration) \(busy)"
    }

    var body: some View {
        Group {
            if calibrator.pointerMissing && !busy {
                panel
            } else if !assistiveTouch && board.connected && !busy {
                Label(TouchCheck.assistiveTouchOff, systemImage: "hand.point.up.left")
                    .font(.caption).foregroundStyle(Palette.warning)
                    .multilineTextAlignment(.leading).padding(.horizontal, Space.l)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIAccessibility.assistiveTouchStatusDidChangeNotification)) { _ in
            assistiveTouch = UIAccessibility.isAssistiveTouchRunning
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
            assistiveTouch = UIAccessibility.isAssistiveTouchRunning  // back from Settings
        }
        .task(id: lookKey) {
            guard board.connected, board.status?.ap == "streaming", calibrator.hasValidCalibration, !busy else { return }
            try? await Task.sleep(for: .seconds(1.5))  // the stream's first frames after mirroring or a reconnect
            guard !Task.isCancelled else { return }
            await calibrator.prove()
        }
    }

    private var panel: some View {
        Panel {
            VStack(alignment: .leading, spacing: Space.s) {
                Label("I can't see the pointer on this iPhone", systemImage: "cursorarrow.slash")
                    .font(.subheadline.weight(.semibold)).foregroundStyle(Color.red)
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
                        if calibrator.proving { ProgressView().controlSize(.mini) } else { Text("Check Again") }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(calibrator.proving || switching)
                    if cause.pairs {
                        Button("Pair Again") { app.setupPage = .act }.buttonStyle(.bordered)
                    } else if cause == .usbNotOnPhone && board.status?.hidm != nil {  // a --dual-hid board can switch
                        Button("Switch the Board to Bluetooth") { switchToBluetooth() }
                            .buttonStyle(.bordered).disabled(switching)
                    }
                }
                .controlSize(.small).buttonBorderShape(.capsule).padding(.top, Space.xs)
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
