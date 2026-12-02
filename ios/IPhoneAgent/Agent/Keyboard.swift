import Vision

/// Which layout the on-screen keyboard shows, read from the screen: the pinyin keyboard labels its space bar
/// (a small 拼, or 空格) and may show 选定 on its return key; the English one shows nothing there.
enum KeyboardLayout: Equatable {
    case english, pinyin, none

    static func read(_ jpeg: Data) async -> KeyboardLayout {
        guard let image = Vision.image(jpeg), let rows = bottomRows(image) else { return .none }
        let found = await text(in: rows)
        let words = found.map(\.text)
        if DeviceKind.isPad, let layout = padLayout(words) { return layout }
        if words.contains(where: pinyinMark) { return .pinyin }
        guard let key = found.first(where: { $0.text == "123" }) else { return .none }  // both layouts have the 123 key
        // the space bar's 拼 is a small light-grey glyph: read across the whole rows it was missed on a pinyin
        // keyboard, English went in as pinyin and the model cleared and retyped the note for 40 steps (2026-12-02,
        // 270 s). The space bar alone (the 123 key's row, right of it), scaled up again, reads it.
        let top = 0.78 + (1 - key.box.maxY) * 0.22, height = key.box.height * 0.22
        // the 拼 sits low on the key, half a label below 123's text: a band only a little taller than that text cut it
        // in half and the phone did not read it (2026-12-02, second forced-pinyin run)
        let bar = CGRect(x: 0.26, y: top - height * 0.5, width: 0.5, height: height * 3)
        if let crop = scaled(image, bar), await text(in: crop).contains(where: { pinyinMark($0.text) }) {
            DebugLog.write("type: the keyboard's 拼 read only on the space bar alone: pinyin")
            return .pinyin
        }
        return .english
    }

    static func pinyinMark(_ word: String) -> Bool { word.contains("拼") || word.contains("空格") || word.contains("选定") }

    /// iPad: the key left of A names the other layout: "abc" on the pinyin keyboard, "拼音" on the English one (2026-11-17
    /// trace: the English keyboard read as pinyin for its 拼音 key, and its ".?123" keys never matched "123").
    static func padLayout(_ words: [String]) -> KeyboardLayout? {
        if words.contains(where: { $0.trimmingCharacters(in: .whitespaces).lowercased() == "abc" }) { return .pinyin }
        if words.contains(where: { $0.trimmingCharacters(in: .whitespaces) == "拼音" }) { return .english }
        if words.contains(where: { $0.contains("拼") || $0.contains("选定") }) { return .pinyin }  // its space bar
        return words.contains(where: { $0.hasSuffix("123") }) ? .english : nil
    }

    /// The keyboard's bottom rows, scaled up to ~2000 px wide: the space bar's 拼 is a tiny grey glyph that
    /// text recognition misses at screen size (2026-11-03: missed at 718 px, found at 3x).
    private static func bottomRows(_ image: CGImage) -> CGImage? {
        scaled(image, CGRect(x: 0, y: 0.78, width: 1, height: 0.22))
    }

    /// `rect` (a fraction of the image, top-left origin) cropped and scaled up to ~2000 px wide.
    private static func scaled(_ image: CGImage, _ rect: CGRect) -> CGImage? {
        let h = Double(image.height), w = Double(image.width)
        let r = rect.intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
        guard !r.isEmpty, let crop = image.cropping(to: CGRect(x: r.minX * w, y: r.minY * h, width: r.width * w, height: r.height * h)) else { return nil }
        let scale = max(1, 2000 / Double(crop.width))
        let size = CGSize(width: Double(crop.width) * scale, height: Double(crop.height) * scale)
        guard let ctx = CGContext(data: nil, width: Int(size.width), height: Int(size.height), bitsPerComponent: 8,
                                  bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
                                  bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue) else { return nil }
        ctx.interpolationQuality = .high
        ctx.draw(crop, in: CGRect(origin: .zero, size: size))
        return ctx.makeImage()
    }

    /// Words with their boxes (Vision's: normalized, bottom-left origin).
    private static func text(in image: CGImage) async -> [(text: String, box: CGRect)] {
        await withCheckedContinuation { done in
            let once = Vision.Once()
            let request = VNRecognizeTextRequest { request, _ in
                guard once.take() else { return }
                done.resume(returning: (request.results as? [VNRecognizedTextObservation] ?? [])
                    .compactMap { o in o.topCandidates(1).first.map { ($0.string, o.boundingBox) } })
            }
            request.recognitionLevel = .accurate
            request.recognitionLanguages = ["zh-Hans", "en-US"]
            request.usesLanguageCorrection = false
            DispatchQueue.global(qos: .userInitiated).async {
                do { try VNImageRequestHandler(cgImage: image).perform([request]) } catch { if once.take() { done.resume(returning: []) } }
            }
        }
    }
}
