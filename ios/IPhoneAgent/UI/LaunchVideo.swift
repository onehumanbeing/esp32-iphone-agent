import AVKit
import SwiftUI

/// The Manina CLI launch video, shown on the welcome page to people without a board: the poster with a play
/// button, and the video full screen only once it is tapped (nothing of the video loads before). Offline, the
/// poster stays a grey box (loaded again when the app comes back) and the player shows its own error.
struct LaunchVideoCard: View {
    static let poster = URL(string: "https://media.handsy.tech/video/manina-cli-launch-poster.png")!
    static let video = URL(string: "https://media.handsy.tech/video/manina-cli-launch.mp4")!

    @State private var image: UIImage?
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        Button { Self.play() } label: {
            Color(uiColor: .tertiarySystemFill)
                .aspectRatio(16 / 9, contentMode: .fit)
                .frame(maxWidth: .infinity)
                .overlay { if let image { Image(uiImage: image).resizable().scaledToFill() } }
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay {
                    Image(systemName: "play.fill")
                        .font(.title2.weight(.semibold)).foregroundStyle(.white)
                        .frame(width: 56, height: 56)
                        .background(.black.opacity(0.55), in: Circle())
                }
                .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("Play the Manina CLI video"))
        .accessibilityIdentifier("launchVideo")
        // Loaded here rather than with AsyncImage, which gives up for good after one failed or cancelled load
        // (the welcome page opens Safari as this appears); tried again each time the app comes to the front.
        .task(id: scenePhase) {
            guard image == nil, scenePhase == .active,
                  let (data, _) = try? await URLSession.shared.data(from: Self.poster) else { return }
            image = UIImage(data: data)
        }
    }

    /// The system player presented by UIKit over everything (the welcome page is itself a full-screen cover):
    /// presented this way it has its close button, which a SwiftUI cover around it would not get, and the
    /// player goes away with it. A load failure shows in the player's own error view.
    @MainActor private static func play(again: Bool = true) {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive }
        guard var top = scene?.keyWindow?.rootViewController else { return }
        while let presented = top.presentedViewController { top = presented }
        // presenting from a controller that is still coming or going aborts on iOS 16: once more, a moment later
        if top.isBeingPresented || top.isBeingDismissed {
            guard again else { return }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { play(again: false) }
            return
        }
        try? AVAudioSession.sharedInstance().setCategory(.playback)  // sound on even with the ring switch silent
        let controller = AVPlayerViewController()
        controller.player = AVPlayer(url: video)
        controller.modalPresentationStyle = .fullScreen
        controller.player?.play()  // started in present's completion it stayed paused at 0:00 (iOS 27)
        top.present(controller, animated: true)
    }
}
