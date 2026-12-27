import SwiftUI
import UIKit

/// Home's readiness at a glance: board, mirroring, mouse, pointer and model. A problem chip turns orange;
/// tapping it opens the setup page that fixes it.
struct StatusChips: View {
    @ObservedObject var app: AppModel
    @ObservedObject var board: BoardLink
    @ObservedObject var pointer: Pointer
    @ObservedObject var calibrator: AutoCalibrator
    @State private var assistiveTouch = UIAccessibility.isAssistiveTouchRunning

    /// What a chip shows; both layouts draw from the same five.
    struct Item: Identifiable {
        let id: String
        let title: LocalizedStringKey
        let symbol: String
        let ok: Bool
        var busy = false
        let page: SetupPage?
    }

    /// Around the character when `ring` is set (ChatHeader), else in wrapping rows.
    var ring = false
    /// Ring only: the chips are out. They leave the character's middle with an ease-out, one after the other.
    var out = true
    /// Ring only: the name card's size. The chips keep `gap` from its edges however long its status line is.
    var card = CGSize(width: 140, height: 50)
    private let gap: CGFloat = 12

    /// Nothing shows this iPhone's screen yet (Screen Recording between runs, or Mirroring off), so no look can prove
    /// the pointer: a valid calibration counts. After a relaunch the chip said "Pointer" in orange
    /// as if the calibration were lost; it was only waiting for Mirroring, whose own chip already says so.
    /// With the board unplugged nothing is ready to point, so the chip waits for it like the others.
    private var unseen: Bool { board.connected && (app.onDeviceCapture || board.status?.ap != "streaming") }

    private var items: [Item] {
        var items = [Item(id: "board", title: "Board", symbol: "cable.connector", ok: board.connected, page: .connect)]
        if app.onDeviceCapture {
            // Sharing starts with a task (the system asks then), so between runs this chip is not a fault.
            items.append(Item(id: "home-capture-source", title: "Screen Recording", symbol: "record.circle", ok: true, page: nil))
        } else {
            items.append(Item(id: "mirroring", title: "Mirroring", symbol: "rectangle.on.rectangle",
                              ok: board.connected && board.status?.ap == "streaming", page: .see))
        }
        items.append(Item(id: "mouse", title: "Mouse", symbol: "cursorarrow", ok: board.connected && board.status?.inputReady == true, page: .act))
        // Mouse is the board's own word; Pointer needs evidence on this iPhone (PointerProof): green once seen,
        // orange until then (checking, AssistiveTouch off, or mirroring can't show it yet).
        // Screen Recording: nothing is captured between runs, so no look can prove the pointer; calibrated and not
        // surely missing is ready (the run's own start checks it on the captured screen)
        items.append(Item(id: "pointer", title: calibrator.busy ? "Calibrating" : "Pointer", symbol: "scope",
                          ok: calibrator.hasValidCalibration
                              && (calibrator.pointerProven || unseen && !calibrator.pointerMissing),
                          busy: calibrator.busy || calibrator.proving, page: .act))
        let freeLineDown = app.settings.provider == .handsyTrial && app.modelOK == false
        items.append(Item(id: "model", title: freeLineDown ? (Trial.shared.status == .usedUp ? "Free Runs Used" : "Free Line Busy") : "Model",
                          symbol: "brain", ok: app.modelReady && app.modelOK != false, page: .brain))
        return items
    }

    /// The ring, around the name card's middle: the board at its left, the model at its
    /// right, the other three in a row under it. It floats over the page: nothing under it moves.
    private var ringBody: some View {
        let left = items.first { $0.id == "board" }, right = items.first { $0.id == "model" }
        let row = items.filter { $0.id != "board" && $0.id != "model" }
        return ZStack {
            if let left { seat(left, 0, x: -(card.width / 2 + gap), y: 0, edge: .trailing) }
            HStack(spacing: 10) {
                ForEach(Array(row.enumerated()), id: \.element.id) { i, item in pop(chip(item), i + 1) }
            }
            .fixedSize()
            .frame(width: 0, height: 0)
            .offset(y: out ? card.height / 2 + gap + 16 : 0)  // 16: half a chip
            .animation(.easeOut(duration: 0.32), value: out)
            if let right { seat(right, 4, x: card.width / 2 + gap, y: 0, edge: .leading) }
        }
        .allowsHitTesting(out)
    }

    /// One chip at a side: its inner edge sits at `x`, so a long title grows away from the card.
    private func seat(_ item: Item, _ i: Int, x: CGFloat, y: CGFloat, edge: Alignment) -> some View {
        pop(chip(item).fixedSize(), i)
            .frame(width: 0, height: 0, alignment: edge)
            .offset(x: out ? x : 0, y: out ? y : 0)
            .animation(.easeOut(duration: 0.32).delay(out ? Double(i) * 0.04 : 0), value: out)
    }

    /// Out of the card's middle with an ease-out, one after the other; back in all at once.
    private func pop(_ chip: some View, _ i: Int) -> some View {
        chip.scaleEffect(out ? 1 : 0.2)
            .opacity(out ? 1 : 0)
            .animation(.easeOut(duration: 0.32).delay(out ? Double(i) * 0.04 : 0), value: out)
    }

    var body: some View {
        Group {
            if ring {
                ringBody
            } else {
                FlowLayout(spacing: Space.s) { ForEach(items) { chip($0) } }
            }
        }
        .readsAssistiveTouch($assistiveTouch)
    }

    private func chip(_ item: Item) -> some View {
        let (title, symbol, ok, busy, page) = (item.title, item.symbol, item.ok, item.busy, item.page)
        let tint = Palette.warning  // two colors only, green and yellow (Henry 2026-11-29: red too confused people)
        return Button {
            Haptics.tick()
            if let page { app.setupPage = page }
            else { app.showSettings = true }
        } label: {
            HStack(spacing: 5) {
                if busy {
                    ProgressView().controlSize(.mini)
                } else {
                    Image(systemName: ok ? "checkmark.circle.fill" : symbol)
                        .foregroundStyle(ok ? Palette.ok : tint)
                }
                Text(title)
            }
            .font(.footnote.weight(.medium))
            .foregroundStyle(ok ? Color.primary : tint)
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            // ring: a white chip either way, the color only in its icon and words (a pale orange fill read as disabled)
            .background(Capsule().fill(ok || ring ? Palette.surface : tint.opacity(0.14)))
            .background(Capsule().fill(Palette.grouped))  // opaque over what scrolls under the ring
            .shadow(color: .black.opacity(ring ? 0.08 : 0), radius: 6, y: 2)
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(item.id)
        .accessibilityValue(Text(ok ? "Ready" : "Needs setup"))
        .animation(.spring(response: 0.35, dampingFraction: 0.8), value: ok)
    }
}

/// Lays children out left to right, wrapping to new lines, each line centered.
struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = rows(subviews, width: proposal.width ?? .infinity)
        let height = rows.map(\.height).reduce(0, +) + spacing * CGFloat(max(rows.count - 1, 0))
        return CGSize(width: proposal.width ?? rows.map(\.width).max() ?? 0, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in rows(subviews, width: bounds.width) {
            var x = bounds.minX + (bounds.width - row.width) / 2
            for i in row.items {
                let size = subviews[i].sizeThatFits(.unspecified)
                subviews[i].place(at: CGPoint(x: x, y: y + (row.height - size.height) / 2), proposal: .unspecified)
                x += size.width + spacing
            }
            y += row.height + spacing
        }
    }

    private struct Row { var items: [Int] = []; var width: CGFloat = 0; var height: CGFloat = 0 }

    private func rows(_ subviews: Subviews, width: CGFloat) -> [Row] {
        var rows = [Row()]
        for (i, v) in subviews.enumerated() {
            let size = v.sizeThatFits(.unspecified)
            let extra = rows[rows.count - 1].items.isEmpty ? size.width : size.width + spacing
            if rows[rows.count - 1].width + extra > width && !rows[rows.count - 1].items.isEmpty {
                rows.append(Row())
            }
            var r = rows[rows.count - 1]
            r.width += r.items.isEmpty ? size.width : size.width + spacing
            r.height = max(r.height, size.height)
            r.items.append(i)
            rows[rows.count - 1] = r
        }
        return rows
    }
}
