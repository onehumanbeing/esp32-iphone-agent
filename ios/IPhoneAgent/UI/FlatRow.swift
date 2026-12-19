import SwiftUI

/// Activity's lists, like Muse's: no dividers or cards, a large icon tile, the name over its type, and a ⋮ menu at
/// the right in place of the chevron. Set on a list with `.flatRows()`; file and result rows read it.
private struct FlatRowsKey: EnvironmentKey { static let defaultValue = false }

extension EnvironmentValues {
    var flatRows: Bool {
        get { self[FlatRowsKey.self] }
        set { self[FlatRowsKey.self] = newValue }
    }
}

extension View {
    func flatRows(_ on: Bool = true) -> some View { environment(\.flatRows, on) }
}

/// One flat row: `label` opens `page` (a hidden link, so no chevron shows), the ⋮ holds `actions`, and touching and
/// holding the row shows them too, as on the grouped rows.
struct FlatRow<Label: View, Page: View, Actions: View>: View {
    var opens = true  // false: no page (a tap on the row shares the file), so no hidden link to land on
    @ViewBuilder var label: Label
    @ViewBuilder var page: Page
    @ViewBuilder var actions: Actions

    var body: some View {
        HStack(spacing: Space.s) {
            ZStack(alignment: .leading) {
                if opens { NavigationLink { page } label: { EmptyView() }.opacity(0) }
                label
            }
            Menu { actions } label: {
                Image(systemName: "ellipsis").rotationEffect(.degrees(90))
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(Color(uiColor: .secondaryLabel))
                    .frame(width: 32, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text("More"))
        }
        .padding(.vertical, 2)
        .contextMenu { actions }
        .listRowSeparator(.hidden)
        .listRowBackground(Color.clear)
    }
}

/// The large icon of a flat row: the symbol on a light tile of its colour.
struct FlatIcon: View {
    let symbol: String
    let tint: Color

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: 19, weight: .medium))
            .foregroundStyle(tint)
            .frame(width: 44, height: 44)
            .background(RoundedRectangle(cornerRadius: 11, style: .continuous).fill(tint.opacity(0.12)))
    }
}

/// Name over type, for a flat row.
struct FlatTitle: View {
    let title: String
    let detail: String
    var badge: LocalizedStringKey?  // e.g. "Latest Run"

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: Space.xs) {
                Text(verbatim: title).font(.body).foregroundStyle(Color(uiColor: .label)).lineLimit(1)
                if let badge { Text(badge).font(.caption2.weight(.semibold)).foregroundStyle(Color.accentColor) }
            }
            Text(verbatim: detail).font(.subheadline).foregroundStyle(Color(uiColor: .secondaryLabel)).lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// An empty flat list: one quiet line, no character (the page's header already has it).
struct FlatEmpty: View {
    let text: LocalizedStringKey

    var body: some View {
        Text(text).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            .frame(maxWidth: .infinity).padding(.vertical, Space.xxl)
            .listRowSeparator(.hidden).listRowBackground(Color.clear)
    }
}
