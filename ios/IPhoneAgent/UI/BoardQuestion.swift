import SwiftUI

/// First launch only: the Welcome page asks "Do you have an ESP32 board?". Not yet opens manina.ai's page on where to
/// get one; either way setup goes on. Asked once: the answer is kept, and a user who finished setup before this
/// question existed is never asked (`skipIfOnboarded` at launch, so "Run setup again" doesn't ask either).
enum BoardQuestion {
    static let key = "hasBoardAnswer"  // "yes", "no", or "skipped" (finished setup before the question)
    static let event = "has_board_answer"

    enum Answer: String { case yes, no }

    static func shouldAsk(onboarded: Bool, defaults: UserDefaults = .standard) -> Bool {
        !onboarded && defaults.string(forKey: key) == nil
    }

    static func skipIfOnboarded(_ onboarded: Bool, defaults: UserDefaults = .standard) {
        if onboarded && defaults.string(forKey: key) == nil { defaults.set("skipped", forKey: key) }
    }

    /// Keeps the answer; the stats event (only the answer) goes out only when the user turned stats on.
    @MainActor static func record(_ answer: Answer, defaults: UserDefaults = .standard, statsOn: Bool? = nil,
                                  send: ((String, [String: Any]) -> Void)? = nil) {
        defaults.set(answer.rawValue, forKey: key)
        guard statsOn ?? Analytics.enabled else { return }
        (send ?? { Analytics.capture($0, $1) })(event, ["answer": answer.rawValue])
    }

    /// manina.ai's where-to-buy page, in the language the app shows.
    static func url(language: String? = Bundle.main.preferredLocalizations.first) -> URL {
        let zh = language?.hasPrefix("zh") == true
        return URL(string: "https://manina.ai/" + (zh ? "zh/" : "") + "where-to-buy-esp32?from=app")!
    }

    /// manina.ai's page for the Manina CLI, which uses the phone from a computer with no board.
    static func desktopURL(language: String? = Bundle.main.preferredLocalizations.first) -> URL {
        let zh = language?.hasPrefix("zh") == true
        return URL(string: "https://manina.ai/" + (zh ? "zh/" : "") + "cli?from=app")!
    }
}

/// The question on the Welcome page. Until it is answered, the page's button stays off.
struct BoardQuestionPanel: View {
    let answer: BoardQuestion.Answer?
    let answered: (BoardQuestion.Answer) -> Void
    @Environment(\.openURL) private var openURL

    @ViewBuilder private var choices: some View {
        Button("Not yet") { answered(.no); openURL(BoardQuestion.url()) }
            .buttonStyle(BigButton(tint: Palette.ink.opacity(0.07), ink: Palette.ink))
        Button("Yes") { answered(.yes) }
            .buttonStyle(BigButton(tint: Palette.ink, ink: Palette.background))
            .accessibilityIdentifier("welcome-board-yes")
    }

    var body: some View {
        Panel {
            Label("Do you have an ESP32 board?", systemImage: "cpu").font(.body.weight(.semibold))
            switch answer {
            case nil:
                Text("Manina needs the board to move the pointer and tap.")
                    .font(.footnote).foregroundStyle(.secondary).padding(.top, Space.s)
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: Space.m) { choices }
                    VStack(spacing: Space.s) { choices }
                }
                .padding(.top, Space.m)
            case .yes:
                CheckRow(title: "I have a board", done: true).padding(.top, Space.s)
            case .no:
                Text("Set up the app now and connect the board when it arrives.")
                    .font(.footnote).foregroundStyle(.secondary).padding(.top, Space.s)
                LaunchVideoCard().padding(.top, Space.m)
                DesktopOffer().padding(.top, Space.m)
                Link(destination: BoardQuestion.url()) {
                    Label("Get a board", systemImage: "arrow.up.right.square")
                }
                .font(.footnote.weight(.semibold)).padding(.top, Space.s)
            }
        }
    }
}

/// For someone with no board yet: the Manina CLI does the same from a computer, with nothing to buy.
private struct DesktopOffer: View {
    var body: some View {
        Link(destination: BoardQuestion.desktopURL()) {
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: Space.s) {
                    Label("Try Manina on your desktop", systemImage: "desktopcomputer")
                        .font(.body.weight(.semibold))
                    Spacer(minLength: 0)
                    Image(systemName: "arrow.up.right").font(.subheadline.weight(.bold))
                }
                .foregroundStyle(.tint)
                Text("No hardware needed.").font(.footnote).foregroundStyle(.secondary)
                // The phones on the left, the computers that drive them on the right.
                HStack(spacing: Space.s) {
                    Label { Text(verbatim: "iPhone") } icon: { Image(systemName: "iphone") }
                    Label("Android", systemImage: "candybarphone")
                    Image(systemName: "arrow.left.arrow.right").font(.caption2.weight(.semibold)).foregroundStyle(.tertiary)
                    Label { Text(verbatim: "Mac") } icon: { Image(systemName: "laptopcomputer") }
                    Label { Text(verbatim: "Windows") } icon: { Image(systemName: "pc") }
                }
                .font(.caption).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.75)
                .padding(.top, 4)
            }
            .padding(Space.m)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.accentColor.opacity(0.1), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)  // only the title is tinted; the line under it stays grey
        .accessibilityIdentifier("desktopOffer")
    }
}
