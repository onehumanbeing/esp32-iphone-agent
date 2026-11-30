import SwiftUI

/// "Can you see this gray dot?" with a picture of the pointer and the AssistiveTouch button (13 Pro, Notes, fake
/// status bar). Asked when the app is stuck on the pointer: a red PointerProof, a failed calibration, the TouchCheck
/// stopping a run. The user's eyes settle what a frame can't: I See It = the pointer is there and only its position is
/// off (calibrate again); I Don't = the board's mouse isn't reaching this iPhone (TouchCheck.Cause says why).
struct PointerQuestion: View {
    var compact = false  // the calibration toast: a smaller picture
    let answer: (Bool) -> Void
    @State private var enlarged = false

    var body: some View {
        HStack(alignment: .center, spacing: Space.m) {
            Image("PointerExample")
                .resizable().scaledToFit()
                .frame(height: compact ? 96 : 150)
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .overlay(RoundedRectangle(cornerRadius: 8).stroke(.quaternary))
                .onTapGesture { enlarged = true }
                .accessibilityLabel("An example: the pointer, a small gray dot, and the AssistiveTouch button")
            VStack(alignment: .leading, spacing: Space.s) {
                Text("Can you see this gray dot on your screen?")
                    .font(compact ? .footnote.weight(.semibold) : .subheadline.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: Space.s) {
                    Button("I See It") { answer(true) }.buttonStyle(.borderedProminent)
                    Button("I Don't") { answer(false) }.buttonStyle(.bordered)
                }
                .controlSize(.small).buttonBorderShape(.capsule)
            }
        }
        .sheet(isPresented: $enlarged) {
            Image("PointerExample").resizable().scaledToFit().padding().presentationDragIndicator(.visible)
        }
    }
}
