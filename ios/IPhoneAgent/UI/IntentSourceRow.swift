import SwiftUI

/// "record" draws a ring with a small red dot, the only color on the sheet; other names are SF Symbols.
struct IntentSourceGlyph: View {
    @Environment(\.isEnabled) private var enabled
    let symbol: String

    var body: some View {
        ZStack {
            if symbol == "record" {
                Circle().strokeBorder(.primary, lineWidth: 1.8).frame(width: 18, height: 18)
                RecordDot(size: 8).opacity(enabled ? 1 : 0.4)
            } else {
                Image(systemName: symbol).font(.system(size: 15, weight: .semibold))
            }
        }
        .foregroundStyle(enabled ? Color.primary : Color.secondary)
        .frame(width: 34, height: 34)
        .background(Color(.secondarySystemFill), in: .rect(cornerRadius: 9, style: .continuous))
    }
}

struct RecordDot: View {
    var size: CGFloat = 8
    var body: some View { Circle().fill(Color.red).frame(width: size, height: size) }
}

/// One of the New Intent sheet's two ways in: its glyph, its name and a line about it, as a tile.
struct IntentSourceTile: View {
    @Environment(\.isEnabled) private var enabled
    let title: LocalizedStringKey
    let symbol: String
    let detail: LocalizedStringKey

    var body: some View {
        VStack(alignment: .leading, spacing: Space.s) {
            IntentSourceGlyph(symbol: symbol).accessibilityHidden(true)
            Text(title).font(.headline).foregroundStyle(enabled ? Color.primary : Color.secondary)
                .fixedSize(horizontal: false, vertical: true)
            Text(detail).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
        }
        .padding(Space.l)
        .frame(maxWidth: .infinity, minHeight: 150, alignment: .topLeading)
        .background(Palette.surface, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .contentShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .accessibilityElement(children: .ignore)  // the button reads as its title; the detail is the hint
        .accessibilityLabel(Text(title))
        .accessibilityHint(Text(detail))
    }
}
