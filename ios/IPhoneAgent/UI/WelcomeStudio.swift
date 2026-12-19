import SceneKit
import UIKit

/// A retained scene. Textures and meshes are built once, even when the user reverses a swipe.
@MainActor final class WelcomeStudio: NSObject, SCNSceneRendererDelegate {
    let scene = SCNScene()
    let camera = SCNNode()
    private let phone = StudioGeometry.phone()
    private let board = StudioGeometry.board()
    private let face = SCNNode()
    private let eyes = SCNNode()
    private let waves = SCNNode()
    private let cards = SCNNode()
    private let tap = SCNNode()
    private let ripple = SCNNode()
    private var marks: [SCNNode] = []
    private let amber = StudioGeometry.ink(UIColor(red: 1, green: 0.66, blue: 0.18, alpha: 1))
    private var display: CADisplayLink?
    private var start: CFTimeInterval?
    weak var viewport: SCNView?
    private var actionStart: Float = 0
    private var progress: Float = 0

    override init() {
        super.init()
        let root = scene.rootNode
        camera.camera = SCNCamera()
        camera.camera?.fieldOfView = 29
        camera.camera?.zNear = 1
        camera.camera?.zFar = 30
        root.addChildNode(camera)
        root.addChildNode(phone)
        root.addChildNode(board)
        root.addChildNode(face)
        root.addChildNode(waves)
        phone.addChildNode(cards)
        phone.addChildNode(tap)
        scene.lightingEnvironment.contents = StudioGeometry.studio()
        scene.lightingEnvironment.intensity = 1.2
        light(x: -4, y: 6, z: 5, color: .white, intensity: 890)
        light(x: 4, y: 2, z: -2, color: UIColor(red: 1, green: 0.81, blue: 0.63, alpha: 1), intensity: 1300)
        buildFace()
        buildProps()
    }

    private func light(x: Float, y: Float, z: Float, color: UIColor, intensity: CGFloat) {
        let node = SCNNode()
        node.light = SCNLight()
        node.light?.type = .directional
        node.light?.color = color
        node.light?.intensity = intensity
        scene.rootNode.add(node, x: x, y: y, z: z)
        node.look(at: SCNVector3Zero)
    }

    private func buildFace() {
        let rim = StudioGeometry.plate(1, 1, 0.28, radius: 0.24, bevel: 0.028, material: StudioGeometry.metal(0.85))
        let glass = StudioGeometry.plate(0.93, 0.93, 0.045, radius: 0.206, bevel: 0.01, material: StudioGeometry.metal(0.045))
        let sheen = SCNPlane(width: 0.925, height: 0.925)
        sheen.cornerRadius = 0.2
        let film = StudioGeometry.ink(.black)
        film.diffuse.contents = StudioGeometry.image(160, 160) { context in
            StudioGeometry.gradient(context, [0.18, 0.045, 0.018], from: .zero, to: CGPoint(x: 90, y: 95))
        }
        sheen.firstMaterial = film
        face.add(SCNNode(geometry: sheen), z: 0.182)
        face.add(rim)
        face.add(glass, z: 0.158)
        face.add(eyes, z: 0.188)
        let white = StudioGeometry.ink(.white)
        for x: Float in [-0.185, 0.185] {
            eyes.add(StudioGeometry.plate(0.14, 0.25, 0.01, radius: 0.07, material: white), x: x)
        }
    }

    private func buildProps() {
        let white = StudioGeometry.ink(.white)
        for i in 0..<3 {
            let arc = UIBezierPath()
            arc.addArc(withCenter: .zero, radius: 0.15 + CGFloat(i) * 0.125,
                       startAngle: -.pi / 4, endAngle: .pi / 4, clockwise: true)
            let stroke = arc.cgPath.copy(strokingWithWidth: 0.052, lineCap: .round, lineJoin: .round, miterLimit: 1)
            let path = UIBezierPath(cgPath: stroke)
            path.flatness = 0.002
            let shape = SCNShape(path: path, extrusionDepth: 0.018)
            shape.firstMaterial = amber
            waves.add(SCNNode(geometry: shape))
        }
        for (index, title) in [String(localized: "Milk"), String(localized: "Coffee")].enumerated() {
            let card = StudioGeometry.card(title)
            let ring = SCNTube(innerRadius: 0.136, outerRadius: 0.155, height: 0.01)
            ring.firstMaterial = StudioGeometry.ink(.darkGray)
            let outline = SCNNode(geometry: ring)
            outline.eulerAngles.x = .pi / 2
            card.add(outline, x: -0.91, z: 0.043)
            let mark = StudioGeometry.plate(0.325, 0.325, 0.01, radius: 0.162, material: StudioGeometry.ink(.black))
            for (x, y, length, angle): (Float, Float, CGFloat, Float) in [(-0.053, -0.02, 0.095, -0.8), (0.029, 0, 0.159, 0.88)] {
                let stroke = StudioGeometry.plate(length, 0.031, 0.01, radius: 0.015, material: white)
                stroke.eulerAngles.z = angle
                mark.add(stroke, x: x, y: y, z: 0.013)
            }
            card.add(mark, x: -0.91, z: 0.055)
            marks.append(mark)
            cards.add(card, x: index == 0 ? 0.24 : 0.59, y: index == 0 ? 0.34 : -0.65, z: index == 0 ? 0.54 : 0.87)
        }
        let ring = SCNTube(innerRadius: 0.29, outerRadius: 0.32, height: 0.01)
        ring.firstMaterial = amber
        ripple.geometry = ring
        ripple.eulerAngles.x = .pi / 2
        tap.add(ripple)
        tap.add(StudioGeometry.plate(0.13, 0.13, 0.01, radius: 0.065, material: amber))
    }

    // On a cold launch the first GPU draw can take longer than the reveal itself.
    nonisolated func renderer(_ renderer: SCNSceneRenderer, didRenderScene scene: SCNScene, atTime time: TimeInterval) {
        Task { @MainActor [weak self] in
            guard let self, start == nil else { return }
            viewport?.delegate = nil
            start = CACurrentMediaTime()
        }
    }

    func update(progress: Float, moving: Bool) {
        self.progress = progress
        if moving && display == nil {
            let link = CADisplayLink(target: self, selector: #selector(frame))
            link.preferredFramesPerSecond = 60
            link.add(to: .main, forMode: .common)
            display = link
        } else if !moving {
            stop()
        }
        frame()
    }

    func stop() {
        display?.invalidate()
        display = nil
    }

    @objc private func frame() {
        let t: Float = display == nil ? 0 : start.map { Float(CACurrentMediaTime() - $0) } ?? 0
        let reveal: Float = display == nil ? 0 : exp(-3.4 * t) * (1 + 3.4 * t)
        let p = min(3, max(0, progress))
        let link = max(0, 1 - abs(p - 1))
        let action = max(0, 1 - abs(p - 2))
        let settle = max(0, p - 2)
        let bob = 0.047 * sin(t * 2)
        let orbit = -0.12 + 0.39 * link - 0.13 * action + 0.12 * settle
        SCNTransaction.begin()
        SCNTransaction.disableActions = true
        camera.position = SCNVector3(13 * sin(orbit), 0.36 + 1.1 * action, 13 * cos(orbit))
        camera.look(at: SCNVector3Zero)
        phone.position = SCNVector3(-0.28 - 0.85 * link + 0.28 * settle, 0.15 + bob - 0.17 * settle - 0.52 * reveal, -2 * reveal)
        phone.eulerAngles = SCNVector3(-0.12 - 0.18 * action + 0.1 * settle,
                                      0.32 - 0.59 * link - 0.32 * settle - 1.16 * reveal,
                                      -0.17 + 0.27 * link + 0.17 * settle + 0.23 * reveal)
        phone.resize(1 - 0.1 * link - 0.09 * action + 0.05 * settle)
        face.position = SCNVector3(1.04 - 2.13 * link - 2.35 * action - 1.04 * settle,
                                   -0.89 + 0.99 * link + 2.61 * action + 0.89 * settle + 2 * bob,
                                   1.45 - 0.89 * link - 0.74 * settle)
        face.eulerAngles = SCNVector3(-0.12, -0.34 + 0.64 * link + 0.42 * action + 0.34 * settle,
                                      0.14 - 0.22 * link - 0.24 * action - 0.14 * settle + bob)
        face.resize(1.36 - 0.41 * link - 0.39 * action - 0.11 * settle - 0.52 * reveal)
        eyes.position.x = -0.066 + link * 0.14 + action * 0.12 + settle * 0.066
        eyes.position.y = 0.05 - 0.13 * action - 0.07 * settle
        let blink = abs(t.truncatingRemainder(dividingBy: 3.7) - 2.5)
        eyes.scale.y = max(0.09, min(1, blink * 10))
        board.isHidden = link < 0.01
        board.position = SCNVector3(1.73, -0.14 - bob, 0.56)
        board.eulerAngles = SCNVector3(-0.17, -0.17, -0.14)
        board.resize(link * 1.18)
        board.opacity = CGFloat(min(1, 2 * link))
        waves.position = SCNVector3(0.23, 0.12, 0.92)
        waves.opacity = CGFloat(max(0, link * 3 - 2))
        for (i, wave) in waves.childNodes.enumerated() {
            wave.opacity = display == nil ? 1 : CGFloat(0.8 + 0.2 * sin(4 * t - Float(i)))
        }
        cards.isHidden = action < 0.01
        cards.resize(action)
        if action < 0.85 { actionStart = t }
        animateTap(time: t, action: action, hero: max(0, 1 - p))
        SCNTransaction.commit()
    }

    private func animateTap(time: Float, action: Float, hero: Float) {
        let cycle = display == nil ? 1.95 : (time - actionStart).truncatingRemainder(dividingBy: 4.4)
        let second = cycle > 1.65
        for (i, mark) in marks.enumerated() {
            let hit: Float = i == 0 ? 1.15 : 2.8
            mark.resize(max(0, min(1, (cycle - hit) * 6)))
        }
        let phase = action > 0 ? (cycle - (second ? 2.8 : 1.15)) : time.truncatingRemainder(dividingBy: 2.2) - 0.4
        let pulse = display == nil ? 0.44 : min(1, max(0, phase + 0.15))
        ripple.resize(0.55 + pulse * 1.2)
        ripple.opacity = CGFloat(1 - pulse)
        tap.opacity = CGFloat(hero + max(0, action * 4 - 3) * max(0, min(1, (0.35 - phase) * 4)))
        if action > 0 {
            // Convert from the checkbox itself so parallax cannot pull the tap off target.
            let check = marks[second ? 1 : 0]
            var target = phone.convertPosition(SCNVector3Zero, from: check)
            target.z += 0.035
            tap.position = target
        } else {
            tap.position = SCNVector3(-0.23, 0.38, 0.22)
        }
    }
}
