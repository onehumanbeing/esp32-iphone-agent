import UIKit

/// Pictures the user attaches to what they say in the chat: kept beside the chats, in
/// Documents/threads/images, as JPEGs small enough for the line's chat (256 KB, 1.5 M pixels: a screenshot stays
/// readable at that size).
enum ChatImages {
    static let maxPixels = 1_500_000.0
    static let maxBytes = 250_000

    static var folder: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("threads/images")
    }

    static func url(_ name: String) -> URL { folder.appendingPathComponent(name) }
    static func data(_ name: String?) -> Data? { name.flatMap { try? Data(contentsOf: url($0)) } }

    /// Saves the picture and returns its file name; nil when it cannot be written.
    static func keep(_ image: UIImage) -> String? {
        guard let data = fitted(image) else { return nil }
        let name = UUID().uuidString + ".jpg"
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try data.write(to: url(name), options: .atomic)
            return name
        } catch { return nil }
    }

    /// A JPEG within the line's limits: scaled down to `maxPixels`, then lower quality, then smaller again.
    static func fitted(_ image: UIImage) -> Data? {
        var side = min(1, (maxPixels / Double(max(1, image.size.width * image.size.height * image.scale * image.scale))).squareRoot())
        for _ in 0..<6 {
            let size = CGSize(width: max(1, (image.size.width * image.scale * side).rounded(.down)),
                              height: max(1, (image.size.height * image.scale * side).rounded(.down)))
            let format = UIGraphicsImageRendererFormat()
            format.scale = 1
            format.opaque = true
            let small = UIGraphicsImageRenderer(size: size, format: format).image { _ in
                UIColor.white.setFill()
                UIRectFill(CGRect(origin: .zero, size: size))
                image.draw(in: CGRect(origin: .zero, size: size))
            }
            for quality in [0.7, 0.5, 0.35] {
                if let data = small.jpegData(compressionQuality: quality), data.count <= maxBytes { return data }
            }
            side *= 0.75
        }
        return nil
    }
}
