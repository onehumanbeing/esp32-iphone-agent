import SwiftUI

/// Check Up: a radar that turns while the items are checked one by one (green / yellow / red), then one sentence,
/// its fix and Send Report. Opens from Settings, and from a failed start, calibration or touch check (`autoStart`).
struct HealthCheckView: View {
    @ObservedObject var check: HealthCheck
    var autoStart = true
    var lookAtPointer = true
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        List {
            Section {
                VStack(spacing: Space.m) {
                    Radar(running: check.running, level: check.verdict?.level)
                        .frame(width: 120, height: 120)
                    if let verdict = check.verdict {
                        Text(verbatim: verdict.text)
                            .font(.subheadline.weight(.semibold)).multilineTextAlignment(.center)
                            .fixedSize(horizontal: false, vertical: true)
                        HStack(spacing: Space.s) {
                            if let fix = verdict.fix {
                                Button(Self.fixTitle(fix)) { check.apply(fix); dismiss() }.buttonStyle(.borderedProminent)
                            }
                            Button("Check Again") { Task { await check.run(lookAtPointer: lookAtPointer) } }
                                .buttonStyle(.bordered)
                        }
                        .controlSize(.small).buttonBorderShape(.capsule)
                    } else {
                        Text("Checking…").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                .frame(maxWidth: .infinity).padding(.vertical, Space.m)
            }
            Section {
                ForEach(check.rows, id: \.item) { row in
                    HStack(spacing: Space.m) {
                        mark(row.level).frame(width: 22)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(title(row.item)).font(.body)
                            if !row.detail.isEmpty {
                                Text(verbatim: row.detail).font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                    }
                    .animation(.easeOut(duration: 0.25), value: row.level)
                }
            }
            Section {
                Button("Send Report") { Task { await check.sendReport() } }
                    .disabled(check.running || check.reportLine == String(localized: "Sending…"))
            } footer: {
                Text(verbatim: check.reportLine ?? String(localized: "Sends the check's result and the app's log, so we can see what happened."))
            }
        }
        .navigationTitle("Check Up")
        .task { if autoStart && !check.running { await check.run(lookAtPointer: lookAtPointer) } }
    }

    @ViewBuilder private func mark(_ level: HealthCheck.Level) -> some View {
        switch level {
        case .checking: ProgressView().controlSize(.small)
        case .ok: Image(systemName: "checkmark.circle.fill").foregroundStyle(Palette.ok)
        case .warn: Image(systemName: "exclamationmark.circle.fill").foregroundStyle(Palette.warning)
        case .bad: Image(systemName: "xmark.circle.fill").foregroundStyle(Palette.stop)
        case .skip: Image(systemName: "minus.circle").foregroundStyle(.tertiary)
        }
    }

    private func title(_ item: HealthCheck.Item) -> LocalizedStringKey {
        switch item {
        case .board: "Board"
        case .firmware: "Firmware"
        case .input: "Input and Power"
        case .bluetooth: "Bluetooth Mouse"
        case .mirroring: "Screen Mirroring"
        case .pointer: "Pointer on Screen"
        case .model: "AI Model"
        }
    }

    static func fixTitle(_ fix: HealthCheck.Fix) -> LocalizedStringKey {
        switch fix {
        case .connect: "Connect the Board"
        case .updateFirmware: "Update Board"
        case .switchToBluetooth: "Switch the Board to Bluetooth"
        case .pairAgain: "Pair Again"
        case .mirroring: "Show Me How"
        case .calibrate: "Calibrate"
        case .model: "Model Settings"
        }
    }
}

/// A radar sweep while checking; when done, the verdict's mark in its color.
private struct Radar: View {
    let running: Bool
    let level: HealthCheck.Level?
    @State private var angle = 0.0

    private var tint: Color {
        switch level {
        case .bad?: Palette.stop
        case .warn?: Palette.warning
        case .ok?: Palette.ok
        default: Palette.accent
        }
    }

    var body: some View {
        ZStack {
            ForEach([1.0, 0.66, 0.33], id: \.self) { scale in
                Circle().stroke(tint.opacity(0.25), lineWidth: 1).scaleEffect(scale)
            }
            if running {
                Circle()
                    .fill(AngularGradient(colors: [tint.opacity(0.45), tint.opacity(0)], center: .center,
                                          startAngle: .degrees(0), endAngle: .degrees(90)))
                    .rotationEffect(.degrees(angle))
                    .onAppear {
                        angle = 0
                        withAnimation(.linear(duration: 1.6).repeatForever(autoreverses: false)) { angle = 360 }
                    }
            } else if let level {
                Image(systemName: level == .ok ? "checkmark" : level == .warn ? "exclamationmark" : "xmark")
                    .font(.system(size: 40, weight: .semibold)).foregroundStyle(tint)
                    .transition(.scale.combined(with: .opacity))
            }
        }
        .animation(.easeOut(duration: 0.3), value: running)
        .accessibilityHidden(true)
    }
}

/// Home, after a failed start, calibration or touch check: what the background Check Up found and its fix
/// (HealthCheck.afterTrouble). × hides it until the next trouble.
struct CheckUpBanner: View {
    @ObservedObject var check: HealthCheck
    @State private var details = false

    var body: some View {
        if check.offered, let verdict = check.verdict {
            VStack(alignment: .leading, spacing: Space.s) {
                HStack {
                    Label("Check Up", systemImage: "stethoscope").font(.subheadline.weight(.semibold))
                    Spacer()
                    Button { check.offered = false } label: { Image(systemName: "xmark").foregroundStyle(.secondary) }
                        .accessibilityLabel(Text("Close"))
                }
                Text(verbatim: verdict.text).font(.footnote).fixedSize(horizontal: false, vertical: true)
                HStack(spacing: Space.s) {
                    if let fix = verdict.fix {
                        Button(HealthCheckView.fixTitle(fix)) { check.offered = false; check.apply(fix) }
                            .buttonStyle(.borderedProminent)
                    }
                    Button("Details") { details = true }.buttonStyle(.bordered)
                }
                .controlSize(.small).buttonBorderShape(.capsule)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(Space.m)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Palette.surface))
            .padding(.horizontal, Space.l)
            .sheet(isPresented: $details) {
                NavigationStack { HealthCheckView(check: check, autoStart: false) }
            }
        }
    }
}
