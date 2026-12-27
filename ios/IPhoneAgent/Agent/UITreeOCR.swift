import CoreGraphics
import Foundation
import Vision

/// The OCR half of the virtual UI tree: Apple Vision text as pixel boxes, like tree.py ocr_lines()
/// (which reads PP-OCR quads on Spark). Same request as Keyboard.swift: accurate, zh-Hans + en-US.
/// Vision reads whole lines; PP-OCR boxes words, so a line is split at spaces (each word its own `#ID`).
/// `languages` nil: Vision picks them itself (reads kana and other scripts; for the language on the screen), lines
/// stay whole, and unsure lines are dropped (an icon on the home screen read as Arabic, 2026-11-07). That pick
/// drops small Chinese words, though (a candidate bar's 今天 at 15 pt): reads that need Chinese name zh-Hans, and
/// `whole` keeps their lines whole ("App Store" one line).
enum UITreeOCR {
    static let chinese = ["zh-Hans", "en-US"]

    /// The iPhone's own language ahead of `chinese` when Vision reads it (Spotlight lists the apps under their
    /// names in that language). The first language leads: after zh-Hans, Vision dropped French and German
    /// accents and misread kana and Hangul; first, it read them, and Chinese and English still came through.
    static let device: [String] = {
        let supported = (try? VNRecognizeTextRequest().supportedRecognitionLanguages()) ?? []
        return withLanguage(Locale.preferredLanguages.first ?? "en", supported: supported)
    }()

    static func withLanguage(_ preferred: String, supported: [String]) -> [String] {
        func parts(_ id: String) -> (code: String?, script: String?) {
            let full = Locale.Language(identifier: Locale.Language(identifier: id).maximalIdentifier)
            return (full.languageCode?.identifier, full.script?.identifier)
        }
        let want = parts(preferred)
        guard let hit = supported.first(where: { parts($0) == want }), !chinese.contains(where: { parts($0) == want })
        else { return chinese }
        return [hit] + chinese
    }

    /// The languages to read Spotlight's results for an app `name` with: named ones for ASCII and Chinese names
    /// or on a device whose language Vision reads, else Vision's automatic pick (kana and other scripts).
    static func languages(for name: String, device: [String] = device) -> [String]? {
        name.unicodeScalars.allSatisfy(\.isASCII) || HanTyper.isHan(name) || device.count > chinese.count ? device : nil
    }

    /// `cells`: a word that is a run of Han characters is cut into the candidate-bar cells it spans (HanTyper.cells):
    /// Vision reads the pinyin keyboard's tight candidate bar as one word ("北方北方人北房被杯背倍北").
    /// `fast`: Vision's fast level, for a quick look for one known word (a replayed step's label). In the background
    /// iOS gives Vision no GPU, and an accurate read took ~13 s on an iPhone X (2026-11-22). Latin text only.
    /// `widths` (whole lines): a mark that comes in two widths (，and ,) is read as the one its ink measures
    /// (TypingTest.wide): Vision reads an ASCII comma among Chinese as "，" (our test iPhone X).
    static func lines(_ image: CGImage, languages: [String]? = chinese, whole: Bool = false,
                      cells: Bool = false, fast: Bool = false, widths: Bool = false) async -> [(text: String, box: [Int])] {
        let w = Double(image.width), h = Double(image.height)
        func pixels(_ b: CGRect) -> [Int] {  // normalized, origin bottom-left
            [Int(b.minX * w), Int((1 - b.maxY) * h), Int(b.maxX * w), Int((1 - b.minY) * h)]
        }
        let pending = PendingRequest()
        return await withTaskCancellationHandler { await withCheckedContinuation { done in
            let once = Vision.Once()
            let request = VNRecognizeTextRequest { request, _ in
                guard once.take() else { return }
                let lines = (request.results as? [VNRecognizedTextObservation] ?? []).flatMap { o -> [(text: String, box: [Int])] in
                    guard let top = o.topCandidates(1).first, languages != nil || top.confidence >= 0.5,
                          !top.string.trimmingCharacters(in: .whitespaces).isEmpty else { return [] }
                    let text = top.string
                    // with `cells`, an emoji or symbol cuts a word too: the candidate bar's clock emoji (liangdian:
                    // 两点 🕑 两点半 …, read "◎两点半①亮点粒") are no candidates, the Han around them are
                    let words = text.split(whereSeparator: { $0.isWhitespace || cells && Self.isSymbol($0) })
                    if whole, widths { return [(measured(top, pixels(o.boundingBox), image, pixels), pixels(o.boundingBox))] }
                    guard words.count > 1 || cells, languages != nil, !whole else { return [(text, pixels(o.boundingBox))] }  // whole lines for the language
                    var split: [(text: String, box: [Int])] = []
                    for word in words {
                        guard let r = try? top.boundingBox(for: word.startIndex..<word.endIndex) else { split = []; break }
                        let box = pixels(r.boundingBox)
                        if cells, HanTyper.isHan(String(word)) {
                            let chars = word.indices.map { i -> HanTyper.Glyph in
                                let b = (try? top.boundingBox(for: i..<word.index(after: i)))
                                    .map { pixels($0.boundingBox) } ?? [0, 0, 0, 0]
                                return HanTyper.Glyph(char: word[i], x0: b[0], x1: b[2], height: b[3] - b[1])
                            }
                            let spans = ink(image, box).map { HanTyper.inkSpans($0, gap: max(4, (box[3] - box[1]) * 45 / 100)) }
                            if let found = spans.flatMap({ HanTyper.cells(chars, spans: $0.map { ($0.lowerBound + box[0])...($0.upperBound + box[0]) }) })
                                ?? HanTyper.cells(chars) {
                                split += found.map { ($0.text, [$0.x0, box[1], $0.x1, box[3]]) }
                                continue
                            }
                        }
                        split.append((String(word), box))
                    }
                    return split.isEmpty ? [(text, pixels(o.boundingBox))] : split
                }
                done.resume(returning: lines)
            }
            request.recognitionLevel = fast ? .fast : .accurate
            if let languages { request.recognitionLanguages = languages } else { request.automaticallyDetectsLanguage = true }
            if fast { request.recognitionLanguages = ["en-US"] }  // the fast level reads Latin scripts only
            request.usesLanguageCorrection = false
            pending.set(request)
            DispatchQueue.global(qos: .userInitiated).async {
                guard !pending.cancelled else { if once.take() { done.resume(returning: []) }; return }
                do { try VNImageRequestHandler(cgImage: image).perform([request]) } catch { if once.take() { done.resume(returning: []) } }
            }
        } } onCancel: { pending.cancel() }
    }
}

extension UITreeOCR {
    /// An emoji or a symbol (◎ ① ★), not a letter, digit or punctuation mark. Vision reads a clock emoji in the
    /// candidate bar as 〇 too (a number letter): counted here, so 二〇二六 in a field reads without its 〇.
    nonisolated static func isSymbol(_ c: Character) -> Bool {
        c.unicodeScalars.contains { s in
            switch s.properties.generalCategory {
            case .otherSymbol, .mathSymbol, .otherNumber, .letterNumber: return s.value > 0x7f
            default: return s.properties.isEmojiPresentation
            }
        }
    }

    /// A line's text with each two-width mark as wide as its ink is (TypingTest.wide); one that cannot be measured
    /// (at the line's end) is TypingTest.unmeasured.
    static func measured(_ top: VNRecognizedText, _ box: [Int], _ image: CGImage, _ pixels: (CGRect) -> [Int]) -> String {
        let s = top.string
        guard s.contains(where: { TypingTest.twins[$0] != nil }), let ink = ink(image, box) else { return s }
        var out = ""
        for i in s.indices {
            guard let twin = TypingTest.twins[s[i]] else { out.append(s[i]); continue }
            guard let b = (try? top.boundingBox(for: i..<s.index(after: i))).map({ pixels($0.boundingBox) }),
                  let wide = TypingTest.wide(ink: ink, at: (b[0] + b[2]) / 2 - box[0], height: box[3] - box[1]) else {
                out.append(TypingTest.unmeasured)
                continue
            }
            out.append(wide ? twin.full : twin.ascii)
        }
        return out
    }

    /// Columns across `box` (pixels, top-left origin) with anything drawn in them: a pixel far from the band's most
    /// common shade (its background, light or dark).
    static func ink(_ image: CGImage, _ box: [Int]) -> [Bool]? {
        let rect = CGRect(x: box[0], y: box[1], width: box[2] - box[0], height: box[3] - box[1])
            .intersection(CGRect(x: 0, y: 0, width: image.width, height: image.height))
        guard rect.width >= 4, rect.height >= 4, let crop = image.cropping(to: rect.integral) else { return nil }
        let g = Vision.gray(crop, crop.width, crop.height)
        var tally = [Int](repeating: 0, count: 256)
        for p in g.px { tally[Int(p)] += 1 }
        let bg = tally.indices.max { tally[$0] < tally[$1] } ?? 255
        return (0..<g.w).map { x in (0..<g.h).contains { y in abs(Int(g.px[y * g.w + x]) - bg) > 60 } }
    }
}

/// The OCR request of a tree no one waits for any more (a newer frame came): cancelled, so it stops taking the CPU
/// from the one that is wanted. 2026-11-18: up to four reads ran at once, 5 s each (p50), on a phone in the background.
private final class PendingRequest: @unchecked Sendable {
    private let lock = NSLock()
    private var request: VNRequest?
    private var stopped = false
    var cancelled: Bool { lock.withLock { stopped } }
    func set(_ r: VNRequest) { lock.withLock { request = r } }
    func cancel() { lock.withLock { stopped = true; request?.cancel() } }
}
