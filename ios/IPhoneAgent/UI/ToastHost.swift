import SwiftUI

/// Shows the app's toast (a ▶ that cannot run, a refresh that failed) on a tab: it goes by itself after a moment or
/// on a tap. Chat and Intents both have one, as the old Home did for its ▶ buttons.
struct ToastHost: ViewModifier {
    @ObservedObject var app: AppModel
    let above: CGFloat  // room left under it: the chat's field, or none

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if let toast = app.toast {
                    ToastView(text: toast.text, fixable: toast.fix != nil)
                        .padding(.bottom, above)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                        .task(id: toast.id) {  // one with a fix stays long enough to read and tap
                            try? await Task.sleep(nanoseconds: toast.fix == nil ? 3_500_000_000 : 8_000_000_000)
                            if app.toast?.id == toast.id { app.toast = nil }
                        }
                        .onTapGesture {
                            app.toast = nil
                            if let page = toast.fix { app.setupPage = page }
                        }
                }
            }
            .animation(.spring(response: 0.35, dampingFraction: 0.8), value: app.toast)
    }
}

/// The free line's run limit, said before a run.
struct FreeLineNote: View {
    @ObservedObject var app: AppModel

    var body: some View {
        if app.settings.provider == .handsyTrial && !Trial.shared.keyed {
            HStack(spacing: 5) {  // not a Label: in a list its icon gets a column of its own, a wide gap
                Image(systemName: "clock")
                Text("Free line: each task runs up to 4 hours, or 30 minutes while others wait in line.")
            }
            .font(.footnote).foregroundStyle(.secondary)
        }
    }
}
