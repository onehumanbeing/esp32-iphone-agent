import SwiftUI

/// Check Up: a small radar while the items are checked, then what needs fixing on top (each a card, the first with
/// its fix) and the items that are fine folded into one line (Henry 2026-11-30: nobody reads the OK list; the big
/// radar took the screen). Opens from Settings, and from the Home banner after a failed start or calibration.
struct HealthCheckView: View {
    @ObservedObject var check: HealthCheck
    var autoStart = true
    var lookAtPointer = true
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        HealthCheckContent(rows: check.rows, verdict: check.verdict, running: check.running, reportLine: check.reportLine,
                           fix: { check.apply($0); dismiss() },
                           again: { Task { await check.run(lookAtPointer: lookAtPointer) } },
                           send: { Task { await check.sendReport() } })
            .navigationTitle("Check Up")
            .navigationBarTitleDisplayMode(.inline)
            .task { if autoStart && !check.running { await check.run(lookAtPointer: lookAtPointer) } }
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

    static func fixIcon(_ fix: HealthCheck.Fix) -> String {
        switch fix {
        case .connect: "antenna.radiowaves.left.and.right"
        case .updateFirmware: "arrow.down.circle"
        case .switchToBluetooth: "dot.radiowaves.left.and.right"
        case .pairAgain: "link"
        case .mirroring: "rectangle.on.rectangle"
        case .calibrate: "scope"
        case .model: "cpu"
        }
    }
}

/// What Check Up shows, from its rows and verdict only (rendered in tests too).
struct HealthCheckContent: View {
    let rows: [HealthCheck.Row]
    let verdict: HealthCheck.Verdict?
    let running: Bool
    let reportLine: String?
    let fix: (HealthCheck.Fix) -> Void
    let again: () -> Void
    let send: () -> Void
    var scrolls = true  // false: a plain stack (ImageRenderer in tests draws no ScrollView)
    @State var fineOpen = false

    private var problems: [HealthCheck.Row] {
        rows.filter { $0.level == .bad } + rows.filter { $0.level == .warn }
    }
    private var checking: [HealthCheck.Row] { rows.filter { $0.level == .checking } }
    private var fine: [HealthCheck.Row] { rows.filter { $0.level == .ok || $0.level == .skip } }

    var body: some View {
        if scrolls {
            ScrollView { stack }.background(Palette.grouped)
        } else {
            stack.background(Palette.grouped)
        }
    }

    private var stack: some View {
            VStack(alignment: .leading, spacing: Space.m) {
                header
                ForEach(Array(problems.enumerated()), id: \.element.item) { i, row in
                    problemCard(row, first: i == 0)
                }
                if !checking.isEmpty {
                    card {
                        ForEach(Array(checking.enumerated()), id: \.element.item) { i, row in
                            if i > 0 { Divider() }
                            HStack(spacing: Space.m) {
                                Spinner().frame(width: 16, height: 16).frame(width: 22)
                                Text(Self.title(row.item)).foregroundStyle(.secondary)
                                Spacer()
                            }
                            .padding(.vertical, Space.xs)
                        }
                    }
                }
                if !fine.isEmpty { fineCard }
                footer
            }
            .padding(Space.l)
    }

    // MARK: parts

    private var header: some View {
        HStack(spacing: Space.m) {
            Radar(running: running, level: verdict?.level).frame(width: 52, height: 52)
            VStack(alignment: .leading, spacing: 2) {
                Text(headline).font(.headline)
                Text(subline).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 0)
        }
        .padding(Space.m)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Palette.surface))
    }

    private var headline: LocalizedStringKey {
        if running { return "Checking…" }
        let bad = rows.filter { $0.level == .bad }.count
        if bad > 0 { return "Problems found: \(bad)" }
        return problems.isEmpty ? "Everything looks right" : "Mostly fine"
    }

    private var subline: String {
        if running {
            let done = rows.count - checking.count
            return String(localized: "\(done) of \(rows.count) checked")
        }
        if problems.isEmpty { return String(localized: "If a run still goes wrong, send a report so we can look.") }
        return String(localized: "Fix the first one, then check again.")
    }

    private func problemCard(_ row: HealthCheck.Row, first: Bool) -> some View {
        let tint = row.level == .bad ? Palette.stop : Palette.warning
        return VStack(alignment: .leading, spacing: Space.s) {
            HStack(alignment: .firstTextBaseline, spacing: Space.s) {
                Image(systemName: row.level == .bad ? "xmark.circle.fill" : "exclamationmark.circle.fill")
                    .foregroundStyle(tint)
                Text(Self.title(row.item)).font(.subheadline.weight(.semibold))
                Spacer(minLength: Space.s)
                if !row.detail.isEmpty {
                    Text(verbatim: row.detail).font(.footnote).foregroundStyle(tint).multilineTextAlignment(.trailing)
                }
            }
            if first, let verdict, !running {
                Text(verbatim: verdict.text).font(.footnote).fixedSize(horizontal: false, vertical: true)
                if let f = verdict.fix {
                    Button { fix(f) } label: { Label(HealthCheckView.fixTitle(f), systemImage: HealthCheckView.fixIcon(f)) }
                        .buttonStyle(.borderedProminent).tint(tint)
                        .controlSize(.small).buttonBorderShape(.capsule).padding(.top, Space.xs)
                }
            }
        }
        .padding(Space.m)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(tint.opacity(0.10)))
    }

    private var fineCard: some View {
        card {
            Button { withAnimation(.easeOut(duration: 0.2)) { fineOpen.toggle() } } label: {
                HStack(spacing: Space.m) {
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(Palette.ok).frame(width: 22)
                    Text("Fine: \(fine.count)").foregroundStyle(.primary)
                    Spacer()
                    Image(systemName: "chevron.down").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
                        .rotationEffect(.degrees(fineOpen ? 180 : 0))
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if fineOpen {
                ForEach(fine, id: \.item) { row in
                    Divider()
                    HStack(spacing: Space.m) {
                        Image(systemName: row.level == .ok ? "checkmark" : "minus")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(row.level == .ok ? Palette.ok : Color.secondary).frame(width: 22)
                        Text(Self.title(row.item)).font(.subheadline)
                        Spacer()
                        Text(verbatim: row.detail).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
            }
        }
    }

    private var footer: some View {
        VStack(alignment: .leading, spacing: Space.s) {
            HStack(spacing: Space.s) {
                Button(action: again) { Label("Check Again", systemImage: "arrow.clockwise") }.buttonStyle(.bordered).disabled(running)
                Button(action: send) { Label("Send Report", systemImage: "paperplane") }.buttonStyle(.bordered)
                    .disabled(running || reportLine == String(localized: "Sending…"))
            }
            .controlSize(.small).buttonBorderShape(.capsule)
            Text(verbatim: reportLine ?? String(localized: "Sends the check's result and the app's log, so we can see what happened."))
                .font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }
        .padding(.top, Space.xs)
    }

    private func card<C: View>(@ViewBuilder _ content: () -> C) -> some View {
        VStack(alignment: .leading, spacing: Space.s) { content() }
            .padding(Space.m)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Palette.surface))
    }

    static func title(_ item: HealthCheck.Item) -> LocalizedStringKey {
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
}

/// A small turning arc (ProgressView draws as a blank in ImageRenderer, so the test pictures showed none).
private struct Spinner: View {
    @State private var on = false

    var body: some View {
        Circle().trim(from: 0.15, to: 0.85)
            .stroke(Color.secondary, style: StrokeStyle(lineWidth: 2, lineCap: .round))
            .rotationEffect(.degrees(on ? 360 : 0))
            .onAppear { withAnimation(.linear(duration: 0.9).repeatForever(autoreverses: false)) { on = true } }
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
            Circle().fill(tint.opacity(0.12))
            ForEach([1.0, 0.62], id: \.self) { scale in
                Circle().stroke(tint.opacity(0.3), lineWidth: 1).scaleEffect(scale)
            }
            if running {
                Circle()
                    .fill(AngularGradient(colors: [tint.opacity(0.55), tint.opacity(0)], center: .center,
                                          startAngle: .degrees(0), endAngle: .degrees(100)))
                    .rotationEffect(.degrees(angle))
                    .onAppear {
                        angle = 0
                        withAnimation(.linear(duration: 1.4).repeatForever(autoreverses: false)) { angle = 360 }
                    }
            } else if let level {
                Image(systemName: level == .ok ? "checkmark" : level == .warn ? "exclamationmark" : "xmark")
                    .font(.system(size: 22, weight: .bold)).foregroundStyle(tint)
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
                        Button { check.offered = false; check.apply(fix) } label: {
                            Label(HealthCheckView.fixTitle(fix), systemImage: HealthCheckView.fixIcon(fix))
                        }
                            .buttonStyle(.borderedProminent)
                    }
                    Button { details = true } label: { Label("Details", systemImage: "list.bullet") }.buttonStyle(.bordered)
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
