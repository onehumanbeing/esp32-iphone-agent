import SwiftUI
import UIKit

/// Spacing on the 8 pt grid; colors are the system's semantic colors plus the app's accent (the eyes' glow).
enum Space {
    static let xs: CGFloat = 4
    static let s: CGFloat = 8
    static let m: CGFloat = 12
    static let l: CGFloat = 16
    static let xl: CGFloat = 24
    static let xxl: CGFloat = 32
}

enum Palette {
    static let ink = Color.primary
    static let muted = Color.secondary
    static let accent = Color.accentColor
    static let stop = Color.red
    static let warning = Color.orange
    static let ok = Color.green
    static let surface = Color(uiColor: .secondarySystemGroupedBackground)
    static let grouped = Color(uiColor: .systemGroupedBackground)
    static let background = Color(uiColor: .systemBackground)
    static let line = Color(uiColor: .separator)
}

enum Haptics {
    static func start() { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
    static func stop() { UINotificationFeedbackGenerator().notificationOccurred(.warning) }
    static func success() { UINotificationFeedbackGenerator().notificationOccurred(.success) }
    static func tick() { UISelectionFeedbackGenerator().selectionChanged() }
    static func failure() { UINotificationFeedbackGenerator().notificationOccurred(.error) }
}

/// A short side-to-side shake, e.g. a Start that couldn't go ahead. Bump `shakes` to play it.
struct Shake: GeometryEffect {
    var shakes: CGFloat
    var animatableData: CGFloat { get { shakes } set { shakes = newValue } }
    func effectValue(size: CGSize) -> ProjectionTransform {
        ProjectionTransform(CGAffineTransform(translationX: 8 * sin(shakes * .pi * 4), y: 0))
    }
}

/// The note over Home from `AppModel.toast`; it goes away by itself. The first sentence (the cause) in bold, the rest
/// (what to do) smaller under it: a long sentence in one capsule was dense and ugly (Henry 2026-11-29).
struct ToastView: View {
    let text: String
    var fixable = false  // a tap opens the setup page that fixes it (AppModel.Toast.fix)

    private var parts: (cause: String, rest: String?) {
        guard let cut = text.firstIndex(where: { ".。:：".contains($0) }), text.index(after: cut) < text.endIndex else {
            return (text, nil)
        }
        let rest = text[text.index(after: cut)...].trimmingCharacters(in: .whitespaces)
        return (String(text[...cut]), rest.isEmpty ? nil : rest)
    }

    var body: some View {
        HStack(alignment: .top, spacing: Space.m) {
            Image(systemName: "exclamationmark.circle.fill").font(.title3).foregroundStyle(Palette.warning)
            VStack(alignment: .leading, spacing: Space.xs) {
                Text(verbatim: parts.cause).font(.subheadline.weight(.semibold))
                if let rest = parts.rest {
                    Text(verbatim: rest).font(.footnote).foregroundStyle(.secondary).lineLimit(4)
                }
                if fixable {
                    Label("Tap to fix it in setup", systemImage: "arrow.right.circle.fill")
                        .font(.footnote.weight(.semibold)).foregroundStyle(Color.accentColor)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
        }
        .padding(Space.l)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).strokeBorder(Palette.warning.opacity(0.35)))
        .shadow(color: .black.opacity(0.12), radius: 10, y: 3)
        .padding(.horizontal, Space.l)
    }
}

/// The screen's main action, pinned above the home indicator (HIG: one prominent button at the bottom).
struct BottomBar<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: Space.s) { content }
            .padding(.horizontal, Space.xl)
            .padding(.top, Space.m)
            .padding(.bottom, Space.s)
            .padWidth(640)
            .frame(maxWidth: .infinity)
            .background(.bar)
    }
}

extension View {
    /// iPad: at most `width` wide and centred, so a page or a button doesn't stretch across a landscape screen.
    /// An iPhone is never that wide: unchanged.
    @ViewBuilder func padWidth(_ width: CGFloat) -> some View {
        if DeviceKind.isPad { frame(maxWidth: width).frame(maxWidth: .infinity) } else { self }
    }
}

/// Full-width prominent button label: `Button { } label: { BigLabel("Start", "play.fill") }`.
struct BigButton: ButtonStyle {
    var tint: Color = .accentColor
    var ink: Color = .white
    /// The secondary actions next to a screen's one filled button: the same hue, tinted (HIG: one prominent action).
    static let tinted = BigButton(tint: .accentColor.opacity(0.15), ink: .accentColor)
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .frame(maxWidth: .infinity, minHeight: 50)
            .foregroundStyle(enabled ? ink : Color.secondary)
            .background(RoundedRectangle(cornerRadius: 14, style: .continuous)
                .fill(enabled ? tint : Color(uiColor: .tertiarySystemFill)))
            .opacity(configuration.isPressed ? 0.8 : 1)
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
            .animation(.spring(response: 0.25, dampingFraction: 0.8), value: configuration.isPressed)
    }
}

/// A centered "nothing here yet" message with the character.
struct EmptyState: View {
    var mood: Mood = .sleeping
    let title: LocalizedStringKey
    var message: LocalizedStringKey?

    var body: some View {
        VStack(spacing: Space.m) {
            PokeableFace(mood: mood).frame(width: 72, height: 80)
            Text(title).font(.headline)
            if let message {
                Text(message).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, Space.xl)
    }
}

/// A key/value row for Diagnostics and Settings.
struct ValueRow: View {
    let title: LocalizedStringKey
    let value: String

    var body: some View {
        Labeled(title) { Text(verbatim: value).monospacedDigit().foregroundStyle(.secondary) }
    }
}

/// LabeledContent, but a plain HStack on iOS 16: there LabeledContent in a List crashed while its row updated
/// (StackLayout under LeadingTrailingLabeledContentStyle, 1.0.13 Organizer C10, iPhone X iOS 16.7).
struct Labeled<Label: View, Content: View>: View {
    @ViewBuilder var content: Content
    @ViewBuilder var label: Label

    var body: some View {
        if #available(iOS 17, *) {
            LabeledContent { content } label: { label }
        } else {
            HStack(spacing: Space.s) {
                label
                Spacer(minLength: Space.s)
                content.foregroundStyle(.secondary).multilineTextAlignment(.trailing)
            }
        }
    }
}

extension Labeled where Label == Text {
    init(_ title: LocalizedStringKey, @ViewBuilder content: () -> Content) {
        self.init(content: content, label: { Text(title) })
    }

    init<S: StringProtocol>(verbatim title: S, @ViewBuilder content: () -> Content) {
        self.init(content: content, label: { Text(verbatim: String(title)) })
    }
}

extension Labeled where Label == Text, Content == Text {
    init<S: StringProtocol>(_ title: LocalizedStringKey, value: S) {
        self.init(content: { Text(verbatim: String(value)) }, label: { Text(title) })
    }
}

/// A row icon in a rounded colored square, like Settings.app.
/// An intent's icon colour (SavedTask.color), chosen in Save as Intent; nil or "accent" = the app's accent.
enum IntentTint {
    static let names = ["accent", "red", "pink", "purple", "indigo", "blue", "teal", "green", "yellow", "gray"]

    static func color(_ name: String?) -> Color {
        switch name {
        case "red": return .red
        case "pink": return .pink
        case "purple": return .purple
        case "indigo": return .indigo
        case "blue": return .blue
        case "teal": return .teal
        case "green": return .green
        case "yellow": return .yellow
        case "gray": return .gray
        default: return .accentColor
        }
    }
}

struct SettingsIcon: View {
    let symbol: String
    let color: Color

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: 15, weight: .semibold))
            .foregroundStyle(.white)
            .frame(width: 29, height: 29)
            .background(RoundedRectangle(cornerRadius: 7, style: .continuous).fill(color))
    }
}

struct SettingsLabel: View {
    let title: LocalizedStringKey
    let symbol: String
    let color: Color

    var body: some View {
        Label { Text(title) } icon: { SettingsIcon(symbol: symbol, color: color) }
    }
}

extension Double {
    /// "12 s" / "1 min 4 s".
    var durationText: String {
        let f = DateComponentsFormatter()
        f.allowedUnits = self >= 60 ? [.minute, .second] : [.second]
        f.unitsStyle = .abbreviated
        return f.string(from: self) ?? "–"
    }
}

/// A List section whose header and footer are rows on iOS 16. There SwiftUI crashed sizing a section header while
/// Home's list changed (C9, 1.0.12 on an iPhone 8: ViewGraph.layoutComputer under ListHeaderFooterCellSupport,
/// during a batch update as the help/recovery/run sections came and went). iOS 17 and later keep real headers.
struct HeaderSection<Content: View, Header: View, Footer: View>: View {
    @ViewBuilder var content: Content
    @ViewBuilder var header: Header
    @ViewBuilder var footer: Footer

    var body: some View {
        if #available(iOS 17, *) {
            Section { content } header: { header } footer: { footer }
        } else {
            Section {
                header.font(.footnote).foregroundStyle(.secondary).textCase(.uppercase)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets(top: Space.s, leading: Space.l, bottom: 0, trailing: Space.l))
                content
                footer.font(.footnote).foregroundStyle(.secondary)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets(top: 0, leading: Space.l, bottom: Space.s, trailing: Space.l))
            }
        }
    }
}

extension HeaderSection where Footer == EmptyView {
    init(@ViewBuilder content: () -> Content, @ViewBuilder header: () -> Header) {
        self.init(content: content, header: header, footer: { EmptyView() })
    }
}

extension HeaderSection where Header == EmptyView {
    init(@ViewBuilder content: () -> Content, @ViewBuilder footer: () -> Footer) {
        self.init(content: content, header: { EmptyView() }, footer: footer)
    }
}

extension HeaderSection where Header == EmptyView, Footer == EmptyView {
    init(@ViewBuilder content: () -> Content) {
        self.init(content: content, header: { EmptyView() }, footer: { EmptyView() })
    }
}

extension HeaderSection where Header == Text, Footer == EmptyView {
    init(_ title: LocalizedStringKey, @ViewBuilder content: () -> Content) {
        self.init(content: content, header: { Text(title) })
    }
}

/// The small tag over the choice we would pick (Screen Recording on iOS 27: no Wi-Fi, no Screen Mirroring).
struct RecommendedTag: View {
    var body: some View {
        Label("Recommended", systemImage: "star.fill")
            .font(.caption2.weight(.semibold))
            .foregroundStyle(Color.accentColor)
            .padding(.horizontal, 7).padding(.vertical, 3)
            .background(Color.accentColor.opacity(0.14), in: Capsule())
            .accessibilityIdentifier("capture-recommended")
    }
}
