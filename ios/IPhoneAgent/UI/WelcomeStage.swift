import SceneKit
import SwiftUI

/// SwiftUI interpolates the same fractional index for the shadow, the camera and all the props.
struct WelcomeStage: View, Animatable {
    var progress: Double
    let moving: Bool

    var animatableData: Double {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            Ellipse()
                .fill(.black.opacity(0.24))
                .frame(width: 142 + 34 * sin(progress * .pi), height: 12)
                .blur(radius: 10)
                .padding(.bottom, 12)
            Renderer(progress: Float(progress), moving: moving)
        }
        .allowsHitTesting(false)
    }

    private struct Renderer: UIViewRepresentable {
        let progress: Float
        let moving: Bool

        func makeCoordinator() -> WelcomeStudio { WelcomeStudio() }

        func makeUIView(context: Context) -> SCNView {
            let view = SCNView()
            view.isOpaque = false
            view.backgroundColor = .clear
            view.antialiasingMode = .multisampling2X
            view.preferredFramesPerSecond = 60
            context.coordinator.viewport = view
            view.delegate = context.coordinator
            view.scene = context.coordinator.scene
            view.pointOfView = context.coordinator.camera
            return view
        }

        func updateUIView(_ view: SCNView, context: Context) {
            context.coordinator.update(progress: progress, moving: moving)
        }

        static func dismantleUIView(_ view: SCNView, coordinator: WelcomeStudio) {
            coordinator.stop()
            view.scene = nil
        }
    }
}
