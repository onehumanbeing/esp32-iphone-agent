import CoreGraphics
import Foundation

/// Text the board cannot type as letters (Chinese, other scripts, full-width punctuation) goes in through the Manina
/// keyboard when the user has it on (ManinaKeyboard/, KeyboardBridge): hold the globe key, pick Manina in the menu,
/// hand the text over, then tap the globe (iOS goes back to the keyboard used before) and check in the menu that the
/// user's keyboard is the one in use again (`putBack`). Nothing in the user's
/// keyboard settings changes, and no key presses or clipboard carry the text. Whenever a step does not work out the
/// keyboard is put back and the caller types the old way (HanTyper), so a phone without our keyboard sees no change.
///
/// The globe menu is read without accurate OCR (in the background an accurate read took ~13 s on an iPhone X):
/// the keyboard in use is the row drawn in the system blue, found with a pixel scan, and the Manina row with a fast
/// Latin read of its name. Reopened, the menu lists the same rows, but iOS may draw it higher or lower (with Manina in
/// use it sat ~6% of the screen lower on an iPhone X, without the one-handed row): the old keyboard's row is moved by
/// as much as Manina's moved. A menu is only read off frames captured after the globe was held (Pointer+Manina):
/// 2026-12-15 on our iPhone X, a frame of the first menu, Manina just tapped and drawn blue, was read as the
/// reopened one, the blind tap at its height picked Emoji, and the user was left on the Emoji keyboard.
struct ManinaTyper {
    /// A globe menu as seen on screen: rows' vertical centers as fractions of the screen height.
    struct Menu: Equatable {
        var current: Double  // the highlighted row: the keyboard in use when the menu opened
        var manina: Double?  // the Manina keyboard's row, nil when it is not in the list (or not read: white on blue)

        /// This menu is `first` again: drawn where it was (Manina's row read where it was) with the same row
        /// highlighted, so the keyboard in use is the one in use back then.
        func shows(_ first: Menu) -> Bool {
            guard let was = first.manina, let now = manina else { return false }
            return abs(now - was) < ManinaTyper.rowSlack && abs(current - first.current) < ManinaTyper.rowSlack
        }

        /// Where `first`'s highlighted row is in this menu: moved by as much as Manina's row moved. Manina's row is
        /// the read one, else the highlight: Manina is in the list (it was in `first`), and a name not read is its
        /// white name on blue, also when Manina is up but does not answer (Full Access turned off). A wrong guess
        /// is caught by the check after the pick.
        func row(of first: Menu) -> Double? {
            guard let was = first.manina else { return nil }
            return first.current + ((manina ?? current) - was)
        }

        /// A Manina row read farther from `first`'s than the menu ever moves (rows go down one row's height with
        /// Manina up, the one-handed row gone) is the screen's own text, not the menu's: dropped, as if not read.
        func checked(against first: Menu) -> Menu {
            guard let was = first.manina, let now = manina, abs(now - was) > ManinaTyper.menuShift + ManinaTyper.rowSlack
            else { return self }
            return Menu(current: current, manina: nil)
        }
    }

    enum Outcome: Equatable {
        /// The keyboard put the text in the field and read it back; `restored`: the user's keyboard is back.
        case typed(restored: Bool)
        /// Not typed through the Manina keyboard (the old way follows); `restored` false only if a switch was made
        /// and putting the user's keyboard back failed.
        case skipped(String, restored: Bool)
    }

    /// The Manina keyboard is on in Settings with Full Access (KeyboardAvailability).
    var enabled: () -> Bool
    /// The Manina keyboard is the one on screen (it answered a ping, KeyboardBridge).
    var showing: () async -> Bool
    /// Holds the globe key and reads the menu that opens; nil when no menu showed.
    var openMenu: () async throws -> Menu?
    /// No menu: brings back an on-screen keyboard the board's own keyboard hid (eject); true when one is up now and it
    /// was not before, so the globe is worth holding again.
    var reveal: () async throws -> Bool = { false }
    /// A tap in the menu's column at this height (fraction of the screen).
    var pick: (Double) async throws -> Void
    /// Hands the text to the keyboard; true when it acked with the text at the end of the field.
    var insert: (String) async -> Bool
    var log: (String) -> Void = { _ in }
    /// The menu as first seen, once Manina was picked from it (for a switch back after the run if `putBack` failed).
    var switched: (Menu) -> Void = { _ in }
    /// Seconds to wait for the Manina keyboard to come up after it was picked (loaded again after iOS unloaded it).
    var comeUp = 3.0
    /// A tap on the globe key: iOS goes back to the keyboard used before (the last two, back and forth).
    var tapGlobe: () async throws -> Void = {}
    /// The on-screen keyboard's look now, from a frame after the last gesture; nil without one.
    var look: () async -> KeyboardLook? = { nil }
    /// A text field has focus: true when an on-screen keyboard is read or comes up with eject, false when none is
    /// up and eject changed nothing on screen (no field in focus), nil when it could not be told.
    var field: () async throws -> Bool? = { nil }

    /// `skipped` reason when no field has focus: nothing was pressed, the caller tells the model to tap the field.
    static let noField = "no text field has focus"

    func type(_ text: String) async throws -> Outcome {
        guard enabled() else { return .skipped("the Manina keyboard is not on", restored: true) }
        if await showing() {  // the user's own keyboard of choice already: nothing to switch or put back
            return await insert(text) ? .typed(restored: true) : .skipped("the keyboard did not take the text", restored: true)
        }
        // No keyboard and none comes up: the globe's spot is the app's own screen, never held blind. Our iPhone X,
        // the search field had lost its focus, the hold landed on the page, and the text went nowhere.
        if try await field() == false {
            log("manina keyboard: no keyboard on screen and eject showed none; no field in focus")
            return .skipped(Self.noField, restored: true)
        }
        let before = await look()  // the user's keyboard, for a check when no menu can be read
        var opened = try await openMenu()
        if opened == nil, try await reveal() {
            log("manina keyboard: the on-screen keyboard was hidden; shown again")
            opened = try await openMenu()
        }
        guard let menu = opened else { return .skipped("the globe key's menu did not open", restored: true) }
        guard let manina = menu.manina else {
            try await pick(menu.current)  // closes the menu on the keyboard already in use
            return .skipped("the Manina keyboard is not in the globe menu", restored: true)
        }
        try await pick(manina)
        switched(menu)
        guard await cameUp() else {
            log("manina keyboard: picked, but it did not answer")
            return .skipped("the Manina keyboard did not come up", restored: try await putBack(menu, looked: before, maninaUp: false))
        }
        let typed = await insert(text)
        let restored = try await putBack(menu, looked: before, maninaUp: true)
        return typed ? .typed(restored: restored) : .skipped("the keyboard did not take the text", restored: restored)
    }

    private func cameUp() async -> Bool {
        let end = Date().addingTimeInterval(comeUp)
        repeat { if await showing() { return true } } while Date() < end
        return false
    }

    /// Puts the user's keyboard back and checks it is: a globe tap goes back to the keyboard used before Manina
    /// (`maninaUp`: only when Manina is surely up, else the tap could switch the user's own keyboard away). Then the
    /// menu must show `first` again; else the user's row is picked in the menu as drawn now, and checked again. With no
    /// menu to read, the keyboard's look against `looked` (the user's keyboard before) decides, and the globe goes
    /// back and forth until it matches. False when the user's keyboard could not be seen back: the run asks the user.
    func putBack(_ first: Menu, looked: KeyboardLook? = nil, maninaUp: Bool) async throws -> Bool {
        if maninaUp { try await tapGlobe() }
        for attempt in 0...Self.fixes {
            let seen = try await openMenu()?.checked(against: first)
            if let seen, seen.shows(first) {
                try await pick(seen.current)  // closes the menu on the keyboard in use
                if attempt > 0 { log("manina keyboard: the keyboard in use before is back (check \(attempt + 1))") }
                return true
            }
            if seen == nil, let looked, let now = await look(), now.matches(looked) {
                log("manina keyboard: no menu, but the keyboard looks as before: back (check \(attempt + 1))")
                return true
            }
            let up = await showing()
            guard let seen else {
                log("manina keyboard: no menu to check the switch back (\(attempt + 1))\(up ? "; Manina still up" : "")")
                if attempt < Self.fixes { try await tapGlobe() }  // the globe back and forth, the look checks it
                continue
            }
            log(String(format: "manina keyboard: not back yet (highlight %.3f, Manina %.3f, up %@; before %.3f, %.3f)",
                       seen.current, seen.manina ?? -1, up ? "yes" : "no", first.current, first.manina ?? -1))
            guard attempt < Self.fixes, let row = seen.row(of: first) else {
                try await pick(seen.current)  // closes the menu without a change
                continue
            }
            try await pick(row)
        }
        if await showing() { try await tapGlobe() }  // at least not left on Manina; the run asks the user to check
        log("manina keyboard: could not switch back to the keyboard in use before")
        return false
    }

    /// Picks or globe taps after the first switch back, each checked in the menu after it.
    static let fixes = 3

    /// Seconds to look for the open menu after the globe was held. The menu opens near the end of the hold and its
    /// frame comes in later: on our iPhone X over Wi-Fi the first settled frame after the release still showed the
    /// keyboard alone (the camera showed the menu open), and the text went the slow way.
    static let menuWait = 3.0

    /// `read` until it finds something or `seconds` ran out; `next` waits for the next frame in between.
    static func poll<T>(within seconds: Double, _ read: () async -> T?, next: () async -> Void) async -> T? {
        let end = Date().addingTimeInterval(seconds)
        while true {
            if let found = await read() { return found }
            if Date() >= end || Task.isCancelled { return nil }
            await next()
        }
    }

    /// Half a menu row's height (rows are ~6% of an iPhone X screen apart): the highlight's middle and the name's
    /// middle differ by up to ~1% (a row with a second line).
    static let rowSlack = 0.03
    /// How far the menu's rows move between the system keyboard and Manina's (no one-handed row): 0.067 on our iPhone X.
    static let menuShift = 0.07
}

// MARK: Reading the globe menu off a frame

extension ManinaTyper {
    /// The highlighted row: the longest run of system-blue pixels in a column near the menu's left edge, above the
    /// globe key. Fractions of the image height; nil without one (no menu open).
    static func highlighted(_ image: CGImage, column: Double = 0.05, above bottom: Double = 0.93) -> ClosedRange<Double>? {
        let h = image.height
        guard image.width > 0, h > 0,
              let strip = image.cropping(to: CGRect(x: min(image.width - 1, Int(column * Double(image.width))), y: 0, width: 1, height: h))
        else { return nil }
        var pixels = [UInt8](repeating: 0, count: h * 4)  // one column as RGBA, whatever the frame's own layout
        let drawn = pixels.withUnsafeMutableBytes { raw -> Bool in
            guard let context = CGContext(data: raw.baseAddress, width: 1, height: h, bitsPerComponent: 8, bytesPerRow: 4,
                                          space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
            else { return false }
            context.draw(strip, in: CGRect(x: 0, y: 0, width: 1, height: h))
            return true
        }
        guard drawn else { return nil }
        var best: ClosedRange<Int>?, start: Int?
        for y in 0...Int(bottom * Double(h)) {  // row 0 of the buffer is the top of the image
            let blue = y < h && isSystemBlue(r: pixels[y * 4], g: pixels[y * 4 + 1], b: pixels[y * 4 + 2])
            if blue, start == nil { start = y }
            if !blue, let s = start {
                if (y - 1 - s) > (best.map { $0.upperBound - $0.lowerBound } ?? -1) { best = s...(y - 1) }
                start = nil
            }
        }
        guard let span = best, span.upperBound - span.lowerBound >= h / 60 else { return nil }  // a row, not a speck
        return Double(span.lowerBound) / Double(h)...Double(span.upperBound) / Double(h)
    }

    /// The menu's highlight (0, 122, 255 in light mode, 10, 132, 255 in dark), with room for video compression.
    static func isSystemBlue(r: UInt8, g: UInt8, b: UInt8) -> Bool {
        b > 200 && r < 90 && g > 80 && g < 175
    }

    /// The Manina row's height from fast-read words: one whose text is only the keyboard's name ("Manina", or
    /// "Manina — Manina AI"), in the menu's column. Only words within `reach` of the highlighted row count: a note
    /// that mentions Manina sits above the menu. A line with more words is the screen's own text, never the row: on
    /// our test iPhone X a note line "Bonjour, bienvenue à Manina !" just above the menu was taken for it, and the
    /// keyboard, back already, was called not back. Of several, the lowest: the menu covers the screen below its
    /// top, so a line of the screen's own is above the menu's row (the fast read is Latin only, so a Japanese line
    /// "こんにちは、Maninaへようこそ！" reads as "Manina" alone, and sat nearer the highlight than the row).
    static func maninaRow(_ words: [(text: String, box: [Int])], width: Int, height: Int, near current: Double,
                          reach: Double = 0.45, bottom: Double = 0.93) -> Double? {
        words.compactMap { word -> Double? in
            guard namesTheKeyboard(word.text), word.box.count == 4,
                  Double(word.box[2]) < 0.75 * Double(width) else { return nil }
            let y = Double(word.box[1] + word.box[3]) / 2 / Double(height)
            return abs(y - current) <= reach && y < bottom ? y : nil
        }.max()
    }
}

extension ManinaTyper {
    /// The text is the keyboard's name and nothing else: what is left without "Manina" and "AI" is no letter.
    static func namesTheKeyboard(_ text: String) -> Bool {
        let lower = text.lowercased()
        guard lower.contains("manina") else { return false }
        let rest = lower.replacingOccurrences(of: "manina", with: "").replacingOccurrences(of: "ai", with: "")
        return !rest.contains { $0.isLetter }
    }
}

/// The on-screen keyboard's bottom row as a small gray grid: tells keyboards apart without the menu (the Manina,
/// Emoji and system letter keyboards differ there in a third or more of the cells; the system English and Pinyin
/// keyboards only in the space and return labels, ~4%, so the menu stays the check).
struct KeyboardLook: Equatable {
    static let columns = 92, rows = 10
    static let band = 0.84...0.91  // the bottom key row (123, space, return) of a Face ID iPhone, above the globe
    var cells: [UInt8]

    init(cells: [UInt8]) { self.cells = cells }

    init?(_ image: CGImage) {
        let top = Int(Self.band.lowerBound * Double(image.height)), bottom = Int(Self.band.upperBound * Double(image.height))
        guard image.width > 0, bottom > top,
              let strip = image.cropping(to: CGRect(x: 0, y: top, width: image.width, height: bottom - top)) else { return nil }
        var cells = [UInt8](repeating: 0, count: Self.columns * Self.rows)
        let drawn = cells.withUnsafeMutableBytes { raw -> Bool in
            guard let context = CGContext(data: raw.baseAddress, width: Self.columns, height: Self.rows, bitsPerComponent: 8,
                                          bytesPerRow: Self.columns, space: CGColorSpaceCreateDeviceGray(),
                                          bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return false }
            context.interpolationQuality = .medium
            context.draw(strip, in: CGRect(x: 0, y: 0, width: Self.columns, height: Self.rows))
            return true
        }
        guard drawn else { return nil }
        self.cells = cells
    }

    /// The same keyboard: at most `share` of the cells differ by more than `step` (video compression moves a few).
    func matches(_ other: KeyboardLook, step: UInt8 = 20, share: Double = 0.02) -> Bool {
        guard cells.count == other.cells.count, !cells.isEmpty else { return false }
        let off = zip(cells, other.cells).filter { $0 > $1 ? $0 - $1 > step : $1 - $0 > step }.count
        return Double(off) / Double(cells.count) <= share
    }
}
