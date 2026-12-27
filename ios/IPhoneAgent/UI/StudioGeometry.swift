import SceneKit
import UIKit

/// All measurements use the same space, with a phone height of about five units.
enum StudioGeometry {
    private static let grain = image(128, 256) { context in
        for line in 0..<256 {
            let shade = 0.35 + 0.023 * sin(CGFloat(line * line) * 1.632)
            context.setFillColor(UIColor(white: shade, alpha: 1).cgColor)
            context.fill(CGRect(x: 0, y: line, width: 128, height: 1))
        }
    }

    static func metal(_ value: CGFloat, roughness: CGFloat? = nil) -> SCNMaterial {
        let material = SCNMaterial()
        material.lightingModel = .physicallyBased
        material.diffuse.contents = UIColor(white: value, alpha: 1)
        material.metalness.contents = 0.84
        if let roughness {
            material.roughness.contents = roughness
        } else {
            material.roughness.contents = grain
        }
        return material
    }

    static func ink(_ color: UIColor) -> SCNMaterial {
        let material = SCNMaterial()
        material.lightingModel = .constant
        material.diffuse.contents = color
        return material
    }

    static func plate(_ width: CGFloat, _ height: CGFloat, _ depth: CGFloat, radius: CGFloat,
                      bevel: CGFloat = 0, material: SCNMaterial) -> SCNNode {
        let rect = CGRect(x: -width / 2, y: -height / 2, width: width, height: height)
        let outline = UIBezierPath(roundedRect: rect, cornerRadius: radius)
        outline.flatness = 0.004
        let shape = SCNShape(path: outline, extrusionDepth: depth)
        shape.chamferRadius = bevel
        shape.materials = [material]
        return SCNNode(geometry: shape)
    }

    static func image(_ width: CGFloat, _ height: CGFloat, draw: (CGContext) -> Void) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: width, height: height), format: format)
            .image { draw($0.cgContext) }
    }

    static func gradient(_ context: CGContext, _ colors: [CGFloat], from: CGPoint, to: CGPoint) {
        let shades = colors.map { UIColor(white: $0, alpha: 1).cgColor }
        guard let ramp = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(),
                                    colors: shades as CFArray, locations: nil) else { return }
        context.drawLinearGradient(ramp, start: from, end: to, options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
    }

    /// A strip of softboxes reflected in the bevels. Generated once when the tour opens.
    static func studio() -> UIImage {
        image(512, 256) { context in
            gradient(context, [0.96, 0.72, 0.27, 0.94, 0.35], from: .zero, to: CGPoint(x: 0, y: 256))
            for x in [48, 176, 386] {
                context.setFillColor(UIColor.white.cgColor)
                context.fill(CGRect(x: x, y: 48, width: 48, height: 126))
            }
        }
    }

    static func wallpaper() -> SCNMaterial {
        let material = ink(.black)
        material.diffuse.contents = image(512, 1104) { context in
            gradient(context, [0.32, 0.08, 0.03], from: .zero, to: CGPoint(x: 410, y: 720))
            for i in 0..<3 {
                context.saveGState()
                let y = CGFloat(i) * 212
                context.translateBy(x: 520, y: 800 + y)
                context.rotate(by: -0.68)
                let oval = CGRect(x: -920, y: -445, width: 1840, height: 890)
                context.addEllipse(in: oval)
                context.clip()
                gradient(context, [0.56 - CGFloat(i) * 0.1, 0.2, 0.065, 0.03],
                         from: CGPoint(x: 0, y: -445), to: CGPoint(x: 0, y: -110))
                context.setStrokeColor(UIColor(white: 1, alpha: 0.48).cgColor)
                context.setLineWidth(3)
                context.strokeEllipse(in: oval)
                context.restoreGState()
            }
        }
        return material
    }

    static func phone() -> SCNNode {
        let frame = plate(2.36, 4.94, 0.29, radius: 0.41, bevel: 0.035, material: metal(0.73))
        let glass = plate(2.35, 4.93, 0.055, radius: 0.415, bevel: 0.017, material: metal(0.06))
        frame.add(glass, z: 0.16)
        let screen = SCNPlane(width: 2.21, height: 4.79)
        screen.cornerRadius = 0.35
        screen.firstMaterial = wallpaper()
        frame.add(SCNNode(geometry: screen), z: 0.194)
        frame.add(plate(0.69, 0.193, 0.01, radius: 0.096, material: ink(.black)), y: 2.2, z: 0.201)
        frame.add(plate(0.067, 0.067, 0.01, radius: 0.033, material: metal(0.23)), x: 0.23, y: 2.2, z: 0.212)
        frame.add(plate(0.78, 0.024, 0.01, radius: 0.012, material: ink(.white)), y: -2.26, z: 0.201)
        for (side, height, y): (Float, CGFloat, Float) in [(1, 0.72, 0.63), (-1, 0.25, 1.46), (-1, 0.44, 0.91), (-1, 0.44, 0.31)] {
            let button = plate(0.11, height, 0.051, radius: 0.052, bevel: 0.009, material: metal(0.5))
            button.eulerAngles.y = .pi / 2
            frame.add(button, x: side * 1.213, y: y)
        }
        return frame
    }

    static func board() -> SCNNode {
        let board = plate(1.17, 1.88, 0.11, radius: 0.1, bevel: 0.018, material: metal(0.14, roughness: 0.7))
        let contacts = SCNNode()
        let brass = metal(0.82)
        brass.diffuse.contents = UIColor(red: 0.91, green: 0.74, blue: 0.45, alpha: 1)
        for side: Float in [-1, 1] {
            for i in 0..<10 {
                let pad = SCNTube(innerRadius: 0.028, outerRadius: 0.053, height: 0.015)
                pad.radialSegmentCount = 16
                pad.firstMaterial = brass
                let pin = SCNNode(geometry: pad)
                pin.eulerAngles.x = .pi / 2
                contacts.add(pin, x: side * 0.49, y: 0.79 - Float(i) * 0.175, z: 0.064)
            }
        }
        board.addChildNode(contacts.flattenedClone())
        board.add(plate(0.72, 0.78, 0.09, radius: 0.04, bevel: 0.018, material: metal(0.79)), y: 0.27, z: 0.112)
        board.add(plate(0.46, 0.36, 0.16, radius: 0.04, bevel: 0.018, material: metal(0.85)), y: -0.84, z: 0.15)
        for side: Float in [-1, 1] {
            board.add(plate(0.18, 0.2, 0.065, radius: 0.03, material: metal(0.42)), x: side * 0.26, y: -0.4, z: 0.09)
        }
        board.add(plate(0.09, 0.09, 0.01, radius: 0.045, material: ink(.systemOrange)), y: -0.4, z: 0.1)
        return board
    }

    static func card(_ title: String) -> SCNNode {
        let glass = metal(0.98, roughness: 0.6)
        glass.metalness.contents = 0.04
        glass.transparency = 0.87
        let body = plate(2.55, 0.78, 0.05, radius: 0.18, bevel: 0.014, material: glass)
        let label = SCNPlane(width: 1.65, height: 0.6)
        let type = ink(.black)
        type.diffuse.contents = image(330, 120) { _ in
            (title as NSString).draw(at: CGPoint(x: 0, y: 24),
                                     withAttributes: [.font: UIFont.systemFont(ofSize: 58, weight: .semibold),
                                                      .foregroundColor: UIColor.black])
        }
        label.firstMaterial = type
        body.add(SCNNode(geometry: label), x: 0.31, z: 0.032)
        return body
    }
}

extension SCNNode {
    func add(_ node: SCNNode, x: Float = 0, y: Float = 0, z: Float = 0) {
        node.position = SCNVector3(x, y, z)
        addChildNode(node)
    }

    func resize(_ size: Float) { scale = SCNVector3(size, size, size) }
}
