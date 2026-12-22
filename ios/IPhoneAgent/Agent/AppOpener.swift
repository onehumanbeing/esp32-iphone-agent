import CoreGraphics
import Foundation

/// What `open APP` found, for the model's next round (AgentLoop.effect).
enum OpenResult: String {
    case opened, notFound = "not_found"
    case notOpened = "not_opened"  // Spotlight came up and listed it, then closed without opening it
    case spotlightStayed = "spotlight_stayed"  // Spotlight still up after tapping its row and Return
    case notUp = "not_up"  // Spotlight never came up (cmd+space, the Search button): nothing was typed
    case stuckInApp = "stuck_in_app"  // Home did not leave the app in front: Spotlight was not tried over it
    case ownApp = "own_app"  // this agent app came to the front twice
    case already = "already_open"  // this run opened it and has not left it since: nothing was sent (AlreadyOpen)
    case unchecked  // no live screen: the keys went out, nothing was read back
    case store = "app_store"  // its App Store page came up instead: not installed; sent home (AppOpener.storePage)
    case failedBefore = "failed_before"  // this name failed to open twice in this run already: not tried again (OpenRetry)
}

/// The same name after two opens of it failed in this run is not searched for again: the model opened 时钟 7 times
/// and failed 6 (2026-11-27, e5a9567b, build 25). It is told to look for the icon or say it is not installed.
enum OpenRetry {
    static let failures = 2
    static let failed: Set<String> = [OpenResult.notFound, .store, .notOpened, .spotlightStayed, .notUp, .stuckInApp, .ownApp]
        .reduce(into: []) { $0.insert($1.rawValue) }

    static func given(_ app: String, after steps: [JObject]) -> Bool {
        let n = { (s: String) in s.lowercased().filter { !$0.isWhitespace } }
        return steps.filter { $0["action"]?.str == "open" && n($0["app"]?.str ?? "") == n(app) && failed.contains($0["opened"]?.str ?? "") }
            .count >= failures
    }
}

/// `open APP` done by code, read back on the screen: the Home key, Spotlight (cmd+space), the name typed, its listed
/// row tapped (Return only when no row is read), then a check that the screen left Spotlight and the Home Screen.
/// The model used to tap the app in the results itself: a tap that missed closed Spotlight back to the Home
/// Screen, and a Chinese name could stay uncommitted pinyin that never found the app.
/// Only the name asked for; a name Spotlight does not list goes back to the model, which picks another.
/// A name the board cannot type (kana, Hangul; Han off a Chinese iPhone, where no pinyin keyboard may be set up) is
/// pasted once when available. Without a clipboard, only a typeable label for that same app can stand in.
/// Bounded: `tries` rounds of a few keys per name, at most three names, every look has a ceiling; the result goes
/// to the model, which decides.
@MainActor struct AppOpener {
    /// Thrown by `home` when it could not leave the app in front (Pointer.checkedHome).
    struct StuckInApp: Error {}
    var home: () async throws -> Void
    var key: (String) async throws -> Void
    var type: (String) async throws -> Void
    /// The screen once it settled; nil = no live screen.
    var look: () async -> Data?
    /// The text lines on a frame (OCR).
    var read: (Data) async -> [String]
    /// The agent app itself came to the front (a tap on its notification, its own shortcut as the top hit).
    var ownAppInFront: () -> Bool = { false }
    var same: (Data?, Data?) -> Bool = { Vision.similar($0, $1) }
    /// The frame now, without waiting for it to settle: whether cmd+space brought anything up before keys are typed.
    /// nil = not checked (tests feed their own frames to `look`).
    var glance: (() async -> Data?)?
    /// The first frame captured at least `delay` s from now; nil = none in time, or no live picture.
    var freshAfter: ((Double) async -> Data?)?
    /// A new screen rather than the same one redrawn (Spotlight after its letters were committed).
    var big: (Data?, Data?) -> Bool = { Vision.bigChange($0, $1) }
    var pause: (Double) async throws -> Void = { try await Task.sleep(nanoseconds: UInt64($0 * 1e9)) }
    /// Picks the other names to try (AppNames.language).
    var language = AppNames.deviceLanguage
    /// Puts text on the clipboard (the agent app hops to the front and back home); nil = no clipboard here.
    var paste: ((String) async throws -> Bool)?
    /// Taps the Home Screen's Search button; false = none on screen. Used only after cmd+space brought nothing up in this open.
    var searchButton: (() async throws -> Bool)?
    /// The text lines on a frame with their boxes (pixels, top-left origin) and the frame's size, for tapping a
    /// listed result; nil = no tapping (tests, no screen).
    var readBoxes: ((Data) async -> (lines: [(text: String, box: [Int])], size: CGSize))?
    /// Taps a point (screen fractions), aimed.
    var tapAt: ((CGPoint) async throws -> Void)?
    /// One band of a frame (pixel rows top..<bottom) read again, scaled up: lines with boxes in the frame's pixels.
    var readBand: ((Data, Int, Int) async -> [(text: String, box: [Int])])?
    /// This run already found the input source to be Pinyin (InputSource): typed pinyin letters then compose.
    var pinyinKnown: () -> Bool = { false }
    /// This open saw its letters composing (the name in the candidate bar): Pinyin, for the run's later opens.
    var pinyinSeen: () -> Void = {}
    /// The clock for `budget` (seconds).
    var clock: () -> Double = { CFAbsoluteTimeGetCurrent() }
    var log: (String) -> Void = { DebugLog.write($0) }
    static let tries = 2
    static let relooks = 2
    /// The whole open: no new try and no tap on a listed result after this many seconds; the model decides then
    /// (2026-11-17: opens took 20-92 s, one 57 s and not opened; most of it pointer searches for the Search button
    /// and the result row).
    static let budget = 15.0
    /// Below this (screen fraction) a row with the name is the keyboard's candidate bar, not a result.
    static let candidateBarBelow = 0.5

    func open(_ name: String) async throws -> OpenResult {
        // Only the name asked for: the model sees the iPhone's language on screen and picks another name itself.
        // Code trying other names (电话 after Phone) switched an English iPhone to pinyin and opened a note (2026-11-13).
        try await open(named: name)
    }

    /// Whether `name` goes in by the clipboard: the board types ASCII and accented Latin, and Chinese only on a
    /// Chinese iPhone (its pinyin keyboard).
    func pastes(_ name: String) -> Bool {
        Scripts.needsPaste(name) || HanTyper.isHan(name) && !language.hasPrefix("zh") && paste != nil
    }

    /// What goes into Spotlight for `name`, in order. A Chinese name goes in as its pinyin letters first, typed on
    /// the English keyboard (Spotlight matches app names by pinyin); on a Pinyin keyboard they compose and are
    /// committed with space (`open`). The name itself, through the pinyin keyboard, only when the letters list nothing. The same name either way, never another one.
    /// On an iPhone in another language, a known app goes in by its name there first: Spotlight lists 地图 as Maps
    /// and 小红书 as rednote, and their pinyin found nothing (2026-11-26: 4 opens failed, 2 minutes of one run). The
    /// same app either way: its own row in AppNames, never another app.
    static func queries(_ name: String, pasting: Bool, language: String = AppNames.deviceLanguage) -> [String] {
        guard !pasting, HanTyper.isHan(name), name.allSatisfy({ HanTyper.isHan(String($0)) || $0 == " " }) else { return [name] }
        let letters = Pointer.typeable(name).lowercased().filter { $0.isLetter }
        let pinyin = letters.count >= 2 ? [letters] : []
        if !language.hasPrefix("zh"), let local = AppNames.alternatives(name, language: language).first,
           Accents.typeable(local) {
            return [local] + pinyin
        }
        return pinyin + [name]
    }

    /// This open saw the name only as a web suggestion: the app is not installed (a box: the opener is a struct).
    private final class Seen { var webOnly = false }
    private let seen = Seen()

    private func open(named name: String) async throws -> OpenResult {
        var result = try await search(name)
        // the agent app itself came up (its notification, its own shortcut as the top hit): Home and once more
        // (2026-11-27: 4 of 30 failed opens on build 25 ended in the agent app)
        if result == .opened, ownAppInFront() {
            log("open \(name): the agent app came to the front; Home and once more")
            result = try await search(name)
            if result == .opened, ownAppInFront() { _ = try await goHome(); return .ownApp }
        }
        // a row that opened the App Store (state): the app is not installed (5 of 30 failed opens, build 25). Home,
        // so no later tap lands on Get
        if result == .store {
            log("open \(name): its App Store page came up; not installed, Home")
            _ = try await goHome()
        }
        return result
    }

    /// `home`, false when it could not leave the app in front.
    private func goHome(startedInAgent: Bool = false) async throws -> Bool {
        do { try await home() } catch is StuckInApp {
            // On our test phone the gesture check sometimes failed after this app had already left
            // the foreground. Require a new frame with the Home Screen's Search pill before sending keys.
            guard startedInAgent, !ownAppInFront(), let readBoxes, let frame = await freshAfter?(0) else { return false }
            let (lines, size) = await readBoxes(frame)
            return !ownAppInFront() && SearchPill.label(lines, size: size) != nil
        }
        return true
    }

    static func isAppStore(_ name: String) -> Bool {
        ["appstore", "应用商店"].contains(name.lowercased().filter { !$0.isWhitespace })
    }

    /// An App Store product page: its Get / Open button and two of its info rows.
    static func storePage(_ lines: [String]) -> Bool {
        let l = lines.map { Scripts.fold($0) }
        let button = l.contains { ["get", "获取", "下载", "in-app purchases", "app 内购买"].contains($0) }
        let rows = ["ratings", "个评分", "age", "年龄", "chart", "排行榜", "developer", "开发者", "years old", "岁"]
            .filter { w in l.contains { $0.contains(w) } }.count
        return button && rows >= 2
    }

    private func search(_ name: String) async throws -> OpenResult {
        let pasting = pastes(name)
        if pasting {
            guard let paste else {
                guard let alias = AppNames.alternatives(name, language: language).first(where: Accents.typeable)
                else { return .notFound }
                return try await open(name, typing: alias, pasting: false)
            }
            guard try await paste(name) else { return .notFound }
        }
        let queries = Self.queries(name, pasting: pasting, language: language)
        seen.webOnly = false
        for (i, query) in queries.enumerated() {
            let result = try await open(name, typing: query, pasting: pasting)
            // a web suggestion with the name: the pinyin already found it, typed as Han it is the same (10 s, 2026-11-25)
            if result == .notFound, !seen.webOnly, i < queries.count - 1 { continue }  // Home first again: nothing left in the field
            return result
        }
        return .notFound
    }

    private func open(_ name: String, typing query: String, pasting: Bool) async throws -> OpenResult {
        let labels = AppNames.labels(name, language: language)
        // typed as itself, the field shows the name too, so a result row makes two; typed as letters, one row more
        // than the Home Screen showed (its icon label) is enough
        var onHome = 0
        // typed as its name in the iPhone's language (Calculator for 计算器), the field and the row show that name:
        // judged by 计算器 alone it was never found, 8 s lost before the pinyin on every such open (2026-11-27)
        let asLabel = query != name && labels.contains(query)
        // a Chinese name's pinyin letters: on a Pinyin keyboard they compose, and Return commits them as letters
        let letters = !pasting && !asLabel && query != name && HanTyper.isHan(name) && query.allSatisfy(\.isASCII)
        func shows(_ lines: [String]) -> Bool {
            Self.listed(name, in: lines, as: labels) || asLabel && Self.listed(query, in: lines, as: labels)
                || query != name && Self.count(name, in: lines) > onHome
        }
        // cmd+space first on every open (0.2 s); the Search button (a pointer search, 10-24 s) only after it brought
        // nothing up in this open. 2026-11-17: a "Search button first" kept across runs since one miss on 11-13 meant
        // cmd+space was never sent again, and the log said it had failed each time.
        var button = false
        let startedInAgent = ownAppInFront()
        let started = clock()
        func overBudget() -> Bool { clock() - started > Self.budget }
        // what the last try ended on: every failure said "Spotlight stayed up" before, also when it never came up
        var failure = OpenResult.notUp
        for attempt in 0..<Self.tries {
            if attempt > 0, overBudget() { return failure }
            guard try await goHome(startedInAgent: startedInAgent) else {
                log("open \(name): Home did not leave the app in front; not typing cmd+space over it")
                return .stuckInApp
            }
            try await pause(0.4)
            let homeFrame = await look()
            // the Home Screen's words are read while Spotlight opens and the name is typed, not before it (an OCR
            // read is 1-3 s, 13 s on an iPhone X; 2026-11-25: an open took 21 s at the median)
            let reading = homeFrame.map { frame in Task { await read(frame) } }
            defer { reading?.cancel() }
            func homeLines() async -> [String] { await reading?.value ?? [] }
            var viaKey = false
            if button, let searchButton, try await searchButton() {} else { try await key("cmd+space"); viaKey = true }
            try await pause(0.7)
            // Nothing came up: the keys below would go to the app in front, cmd+a and backspace clearing its field
            // and the name typed into it (2026-11-27 open review: a name typed into a chat's input box 4 times on
            // build 24). Look first; the same screen as before = no Spotlight, the Search button next time.
            // (twice, 0.6 s apart: the picture can run up to a second behind the phone)
            // three looks over ~1.4 s, all the same as before = nothing came up. Not a second cmd+space: it is a
            // toggle, and with the picture behind it closed a Spotlight that had come up (2026-11-27)
            func nothingUp() async -> Bool {
                guard let glance, homeFrame != nil else { return false }
                for wait in [0.0, 0.6, 0.8] {
                    if wait > 0, (try? await pause(wait)) == nil { return false }
                    guard let now = await glance(), same(now, homeFrame) else { return false }
                }
                return true
            }
            if viaKey, await nothingUp() {
                log("open \(name): nothing came up after cmd+space; not typing into the app in front")
                button = true
                failure = .notUp
                continue
            }
            // Spotlight brings back the last query and typing appends to it (2026-11-11: "GoogleMaps" + "Google Maps")
            try await key("cmd+a")
            try await key("backspace")
            // letters on the English keyboard; a Chinese name itself through the pinyin keyboard, committed (HanTyper)
            if pasting { try await key("cmd+v") } else { try await type(query) }
            // Pinyin known in this run (iOS takes the board's letters as full pinyin, on the 9-key layout too): space
            // commits the first candidate, so no Return later commits "beiwanglu" and searches that instead of 备忘录.
            // Not on an unknown keyboard: on an English one the space only joins the query
            if letters, pinyinKnown() {
                log("open \(name): Pinyin known this run; space commits the letters")
                try await key("space")
            }
            guard var results = await look() else { return .unchecked }
            // Read first: with the board's keyboard iOS shows no on-screen one, so on a plain wallpaper Spotlight
            // looks much like the Home Screen (2026-11-11: WeChat listed, judged "did not come up" twice).
            var lines = await read(results)
            if query != name { onHome = Self.count(name, in: await homeLines()) }
            // The field and the results lag the typing by up to ~1.5 s: the first look still had an empty field over
            // Siri Suggestions, so "WeChat" read as not found and it went on to type 微信 (2026-11-12). Look again
            // (not "while the screen changes": the typed name in the field alone is too small a change for `same`).
            for _ in 0..<Self.relooks where !shows(lines) && !same(results, homeFrame) {
                try await pause(0.6)
                guard let again = await look() else { break }
                results = again
                lines = await read(again)
            }
            // Siri Suggestions still on the picture = it is from before the results came in (the picture ran ~2 s
            // behind). Their icon grid lists the app too: a tap there landed on whatever result had come in at that
            // spot, an App Store page, and the open said opened (2026-11-27, case 37). Looked at until they go; still
            // there after ~3 s, the picture has caught up and they are the screen.
            for _ in 0..<Self.suggestionLooks where Self.suggesting(lines) {
                try await pause(0.6)
                guard let again = await look() else { break }
                results = again
                lines = await read(again)
            }
            if !shows(lines) {
                if same(results, homeFrame) { button = true; failure = .notUp; continue }  // Spotlight did not come up
                // The typed name is nowhere new on screen: cmd+space did nothing and the frames differ only where
                // something moves (the Live Activity). 2026-11-13: read as "no such app", so it went on to 电话 on an
                // English iPhone and Return opened a note; the Search button next time instead.
                let before = await homeLines()
                if Self.count(query, in: lines) <= Self.count(query, in: before) { button = true; failure = .notUp; continue }
                return .notFound  // Spotlight stays for the model
            }
            // The results list the app: tap its row. Return only when no row is read, or a tap left Spotlight up:
            // with the pinyin keyboard on, the typed letters are still composing and Return commits them instead
            // of opening the top hit (2026-11-20: `open Pocket Chess` reported opened twice, Spotlight still up and
            // listing it). Then the rows are read again and tapped. Opened only once Spotlight's words are gone:
            // a commit changes the frame as much as a new app does.
            // Tap only the first matching row. A second coordinate from the same picture may land inside the app.
            var shown = results, closed = false, changed = false, entered = 0
            let typed = letters ? query : nil
            for round in 0..<2 {
                changed = false
                var (spots, web, topHit) = await spots(shown, name, labels)
                // one look is no proof: Spotlight fills its sections in one by one, and the web suggestions can be read
                // before the app's Top Hit above them (2026-11-27: Safari, installed, "not installed", Chrome opened)
                if web {
                    try await pause(1.0)
                    if let again = await look() {
                        shown = again
                        (spots, web, topHit) = await self.spots(again, name, labels)
                    }
                }
                if web {  // not installed: tapping it or Return opens a web search
                    seen.webOnly = true
                    let note = await rowsNote(shown, name, labels)
                    log("open \(name) via Spotlight: listed only as a web suggestion; not installed (rows: \(note))")
                    return .notFound
                }
                // A query plus a longer title can pass the initial substring check. Without a row, never
                // submit that title as the top hit. Two exact readings still allow committing composing letters.
                if round == 0, spots.isEmpty, readBoxes != nil, tapAt != nil, !letters {
                    let exact = await read(shown).filter { Scripts.fold($0) == Scripts.fold(query) }
                    guard exact.count >= 2 else { return .notFound }
                }
                // The pinyin letters stayed composing (the pinyin keyboard was on) and the name is read only low on
                // the screen, in the candidate bar over the keyboard: space puts the first candidate in, and the rows
                // are read again. Tapping it first found the pointer, 13 s (2026-11-26, 汽水音乐).
                // Pinyin letters with the name anywhere in the bar, even under a Top Hit already listing it: Return
                // there commits the letters, Spotlight searches "beiwanglu" and lists a PDF (iOS 27, 9-key pinyin)
                if round == 0, letters, spots.contains(where: { $0.y > Self.candidateBarBelow }) {
                    log("open \(name) via Spotlight: the name is in the candidate bar → space")
                    try await key("space")
                    guard let now = await look() else { return .unchecked }
                    if !same(now, shown) {
                        pinyinSeen()
                        shown = now
                        continue
                    }
                }
                // The app's row is Spotlight's Top Hit and the name went in as plain letters: Return opens it at once,
                // the tap first finds the pointer (5 s of an 18.6 s open, 2026-11-26). Still on Spotlight after it:
                // the letters were composing on the pinyin keyboard and that Return put them in (2026-11-20); the
                // rows are read again and one more Return opens the Top Hit (the tap after it took 7.5 s, 2026-11-26).
                if entered < 2, topHit, !pasting, query.allSatisfy(\.isASCII) {
                    if entered > 0, let came = try await cameUp(shown, spotlight: results, home: homeFrame, name, shows, typed) { return came }
                    entered += 1
                    log("open \(name) via Spotlight: typed, its row is the top hit → enter")
                    try await key("enter")
                    // A first Return that only put composing pinyin letters in leaves Spotlight as it was: the second
                    // one at once. It waited for a settled look and an OCR read first, then cameUp, ~9 s (2026-11-27,
                    // Calendar on the pinyin keyboard: Top Hit still there 5.5 s after the first Return)
                    // (a frame captured 0.7 s after it, not the shown one: the picture can run behind the phone)
                    if entered == 1, let freshAfter {
                        if let quick = await freshAfter(0.7), same(quick, shown) {
                            entered += 1
                            log("open \(name) via Spotlight: the first Return changed nothing (letters composing) → enter")
                            try await key("enter")
                        }
                    }
                    guard let now = await look() else { return .unchecked }
                    let after = await state(now, spotlight: shown, home: homeFrame, name, shows, typed)
                    if after == .left { return .opened }
                    if after == .store { return .store }
                    if after == .closed { closed = true; break }
                    // the letters going in barely changes the frame (2026-11-26: "Settings" looked the same): the
                    // second Return is sent either way
                    let moved = !same(now, shown)
                    shown = now
                    if moved || entered < 2 { continue }
                }
                if let spot = spots.first {
                    if entered > 0 || round > 0, let came = try await cameUp(shown, spotlight: results, home: homeFrame, name, shows, typed) { return came }
                    log("open \(name) via Spotlight: typed, result row read at (\(fmt(spot.x)),\(fmt(spot.y))) → tapped")
                    try await tapAt?(spot)
                    guard let now = await look() else { return .unchecked }
                    let after = await state(now, spotlight: shown, home: homeFrame, name, shows, typed)
                    if after == .left { return .opened }
                    if after == .store { return .store }
                    let moved = !same(now, shown)
                    shown = now
                    closed = after == .closed
                    changed = moved
                    // the tap committed the pinyin and Spotlight now lists the name only as a web suggestion: not
                    // installed. Checked here, not in the next round, which the time budget may skip (2026-11-25:
                    // "still on Spotlight", then the model tapped the suggestion and Chrome opened)
                    if moved, !closed, await self.spots(now, name, labels).web {
                        seen.webOnly = true
                    log("open \(name) via Spotlight: listed only as a web suggestion; not installed")
                        return .notFound
                    }
                }
                // past the budget, a tap that changed nothing (it missed: 2026-11-27 case 22, Safari's row at x 0.10,
                // the click at the screen's edge) still gets the one Return below, ~1 s, before giving up
                if closed || round == 1 || overBudget() && changed { break }
                // the tap changed Spotlight (a keyboard candidate committed the pinyin, 2026-11-25): read its new
                // results first; Return there opened whatever came first, a web suggestion for an app not installed
                if changed { continue }
                if !spots.isEmpty, let came = try await cameUp(shown, spotlight: results, home: homeFrame, name, shows, typed) { return came }
                log("open \(name) via Spotlight: \(spots.isEmpty ? "not listed" : "still on Spotlight") → enter")
                try await key("enter")  // opens the top hit, or commits letters still composing
                guard let now = await look() else { return .unchecked }
                let after = await state(now, spotlight: shown, home: homeFrame, name, shows, typed)
                if after == .left { return .opened }
                if after == .store { return .store }
                shown = now
                closed = after == .closed
                if closed { break }
            }
            log("open \(name) via Spotlight: \(closed ? "closed without opening it" : "still on Spotlight")")
            failure = closed ? .notOpened : .spotlightStayed
        }
        return failure
    }

    /// One more look before another Return or a tap on a result: the look after a Return can be cut short on a
    /// moving screen (0.8 s) and still show Spotlight while the app comes up; the second Return and the tap meant
    /// for the result row then went into Settings and opened Apple Account (2026-11-26).
    private func cameUp(_ last: Data, spotlight: Data, home: Data?, _ name: String, _ shows: ([String]) -> Bool,
                        _ typed: String?) async throws -> OpenResult? {
        try await pause(0.5)
        guard let now = await look() else { return .unchecked }
        if same(now, last), !ownAppInFront() {
            // The mirror can lag. Reuse coordinates only while Spotlight itself is still recognizable.
            let lines = await read(now)
            guard shows(lines), lines.contains(where: { Self.topHitHeaders.contains(Scripts.fold($0)) })
            else { return .spotlightStayed }
            return nil
        }
        switch await state(now, spotlight: spotlight, home: home, name, shows, typed) {
        case .left:
            log("open \(name) via Spotlight: it came up after all")
            return .opened
        case .store: return .store
        case .closed: return .notOpened
        case .still: return .spotlightStayed
        }
    }

    private enum After { case left, closed, still, store }

    /// What a tap or Return did: the app came up (Spotlight's words are gone), Spotlight closed to the Home Screen
    /// or this app came to the front, or Spotlight is still up.
    /// Indexed content can appear in both Spotlight and the app. Only Spotlight's own UI identifies it after a change.
    /// `typed`: the pinyin letters typed for the name, nil when the name went in another way.
    private func state(_ now: Data, spotlight: Data, home: Data?, _ name: String, _ shows: ([String]) -> Bool,
                       _ typed: String?) async -> After {
        if ownAppInFront() { return .closed }
        // the picture hasn't moved since Spotlight: still up, without the OCR read (~1 s, before 30 of 117 opens'
        // "same frame" on 2026-11-30); its words are Spotlight's own. Not when Spotlight looked like the Home Screen
        // (a plain wallpaper): there the frames say nothing and the words decide, below (2026-11-11)
        if same(now, spotlight), let home, !same(spotlight, home) {
            log("open \(name) via Spotlight: still up (same frame)")
            return .still
        }
        let lines = await read(now)
        if !Self.isAppStore(name), Self.storePage(lines) { return .store }
        func still(_ why: String) -> After {
            log("open \(name) via Spotlight: still up (\(why)); read: \(lines.prefix(8).joined(separator: " | "))")
            return .still
        }
        // words first: on a plain wallpaper Spotlight, the Home Screen and the app can all look alike (2026-11-11)
        guard shows(lines) else {
            if same(now, home) && !same(spotlight, home) { return .closed }
            // the name is gone but Spotlight is not: Return committed composing pinyin as letters and Spotlight now
            // lists what "beiwanglu" matches (a PDF). It was called opened, and the model was told 备忘录 was open
            return Self.stillSpotlight(lines, typed: typed) ? still("the name gone, Spotlight's words left") : .left
        }
        if same(now, spotlight) { return still("same frame") }
        if same(now, home) { return .closed }
        if !big(spotlight, now) { return still("small change") }
        if Self.stillSpotlight(lines, typed: typed) { return still("Spotlight controls") }
        // A full, unchanged list is inconclusive even if OCR missed the header. A shared title alone is not.
        if lines.count > 2, lines == (await read(spotlight)) { return still("unchanged list") }
        return .left
    }

    /// Spotlight is still up on `lines` though the name is not: its Top Hit or Siri Suggestions header, or the field
    /// holding the pinyin letters typed (OCR may read them split, "beiwang lu"). Not the name itself in the field: an
    /// app that came up shows its own name too.
    static func stillSpotlight(_ lines: [String], typed: String?) -> Bool {
        let folded = lines.map(Scripts.fold)
        if folded.contains(where: { topHitHeaders.contains($0) || suggestionHeaders.contains($0) }) { return true }
        guard let typed else { return false }
        let want = typed.lowercased().filter(\.isLetter)
        return !want.isEmpty && folded.contains { $0.filter(\.isLetter).contains(want) }
    }

    /// The listed rows of the app on `frame`, top first; none without boxes or a way to tap.
    private func spots(_ frame: Data, _ name: String, _ labels: [String]) async -> (spots: [CGPoint], web: Bool, topHit: Bool) {
        guard let readBoxes, tapAt != nil else { return ([], false, false) }
        let (found, size) = await readBoxes(frame)
        var rows = Self.resultRows(found, labels: [name] + labels, size: size)
        // a Top Hit header over a row that is not the name: the small picture may have misread it ("Safari" as
        // "Satan", 2026-12-01); that band once more, scaled up, before the rows below it decide
        if !Self.isTopHit(rows), let readBand, let band = Self.topHitBand(found, size: size) {
            let again = await readBand(frame, band.top, band.bottom)
            let merged = found.filter { $0.box.count != 4 || $0.box[3] <= band.top || $0.box[1] >= band.bottom } + again
            let reread = Self.resultRows(merged, labels: [name] + labels, size: size)
            if Self.isTopHit(reread) {
                log("open \(name) via Spotlight: the Top Hit read again at 3x is the app (\(again.map(\.text).joined(separator: ", ")))")
                rows = reread
            }
        }
        return (rows.filter { !$0.web }.map(\.at), rows.first?.web == true, Self.isTopHit(rows))
    }

    /// The pixel rows between Spotlight's Top Hit header and the next header (a line as far left as it), or nil
    /// without a Top Hit header.
    static func topHitBand(_ lines: [(text: String, box: [Int])], size: CGSize) -> (top: Int, bottom: Int)? {
        let boxed = lines.filter { $0.box.count == 4 }
        guard let header = boxed.first(where: { topHitHeaders.contains(Scripts.fold($0.text)) }) else { return nil }
        let margin = header.box[0] + Int(size.width * 0.03), top = header.box[3]
        let next = boxed.filter { $0.box[1] > top && $0.box[0] <= margin }.map { $0.box[1] }.min()
        let bottom = min(next ?? top + Int(size.height * 0.12), Int(size.height))
        return bottom > top ? (top, bottom) : nil
    }

    /// What a "not installed" rests on, for the log: each row of the name, top first, at its height with the header
    /// over it (2026-11-27: Safari, installed, was called not installed; the log had no way to tell why).
    private func rowsNote(_ frame: Data, _ name: String, _ labels: [String]) async -> String {
        guard let readBoxes else { return "?" }
        let (found, size) = await readBoxes(frame)
        let rows = Self.resultRows(found, labels: [name] + labels, size: size)
        // every line read, for a "not installed" that is wrong (2026-12-01: Safari's Top Hit on screen, not a row)
        let all = found.map { "\($0.text)@\($0.box.map(String.init).joined(separator: ","))" }.joined(separator: " | ")
        return rows.map { "y \(fmt($0.at.y)) under \($0.header.map { "\"\($0)\"" } ?? "none")" }.joined(separator: "; ")
            + " [\(Int(size.width))x\(Int(size.height)): \(all)]"
    }

    private func fmt(_ v: Double) -> String { String(format: "%.2f", v) }

    /// Spotlight's header over web search suggestions, per language (folded).
    static let webHeaders: Set<String> = Set(["Suggestions", "建议", "建議", "候補", "제안", "Vorschläge", "Suggestioni",
                                              "Sugerencias", "Suggestões"].map(Scripts.fold))
    /// Spotlight's header over its Top Hit (the row Return opens), per language (folded).
    /// 最佳搜索结果 is the Simplified Chinese one on iOS 26/27: without it no Chinese iPhone ever took the Return path,
    /// the open tapped the Top Hit instead, and the tap often did nothing (2026-11-29: 抖音, 学习通, 小红书, 美团, 快手
    /// listed as the Top Hit, "did not open" each time, 5 of the day's 11 failed opens).
    static let topHitHeaders: Set<String> = Set(["Top Hit", "最佳匹配", "最佳搜索结果", "最佳搜尋結果", "トップヒット", "상위 히트",
                                                 "Toptreffer", "Meilleur résultat"].map(Scripts.fold))
    /// Spotlight's header over Settings results, per language (folded). A row of the app under it is the app's own
    /// page in Settings, not the app: tapping it opened Settings (2026-11-29, 小红书; 学习通 listed there too).
    static let settingsHeaders: Set<String> = Set(["Settings", "设置", "設定", "Réglages", "Einstellungen", "Ajustes",
                                                   "Impostazioni", "설정"].map(Scripts.fold))

    /// Spotlight's header over its suggestions before any results, per language (folded).
    static let suggestionHeaders: Set<String> = Set(["Siri Suggestions", "Siri 建议", "Siri建议", "Siri 建議", "Siri建議",
                                                     "Siriからの提案", "Siri 제안", "Siri-Vorschläge",
                                                     "Suggestions de Siri"].map(Scripts.fold))
    static let appHeaders = Set(["App", "Apps", "Applications", "アプリ"].map(Scripts.fold))
    /// Looks (0.6 s apart) while Siri Suggestions are still on the picture after the name was typed.
    static let suggestionLooks = 5

    /// The Siri Suggestions grid can precede the results. Once App or Top Hit appears, the results are in.
    /// Not the field: Spotlight brings back the last query, so the field already read "Reminders" over the grid
    /// (2026-11-27, phone-side capture), and the grid's Reminders spot was a web suggestion once the results came.
    static func suggesting(_ lines: [String]) -> Bool {
        let folded = lines.map(Scripts.fold)
        return folded.contains { suggestionHeaders.contains($0) }
            && !folded.contains { topHitHeaders.contains($0) || appHeaders.contains($0) }
    }

    /// The app's first row is under the Top Hit header: Return opens the app (never a field, a web suggestion,
    /// or another result that came first).
    static func isTopHit(_ rows: [(at: CGPoint, web: Bool, header: String?)]) -> Bool {
        guard let first = rows.first, !first.web, let header = first.header else { return false }
        return topHitHeaders.contains(Scripts.fold(header))
    }

    /// Where to tap a listed result: the centers (screen fractions) of the lines that are one of `labels` (folded,
    /// a label cut short with "…" counts), below the status bar and above the home bar, top first.
    static func resultSpots(_ lines: [(text: String, box: [Int])], labels: [String], size: CGSize) -> [CGPoint] {
        resultRows(lines, labels: labels, size: size).filter { !$0.web }.map(\.at)
    }

    /// The top row of the name is a web suggestion: the app is not installed (Return would open the browser too).
    static func onlyOnTheWeb(_ lines: [(text: String, box: [Int])], labels: [String], size: CGSize) -> Bool {
        resultRows(lines, labels: labels, size: size).first?.web == true
    }

    /// The rows that are one of `labels`, top first, each marked when it is a web suggestion. Spotlight's
    /// "Suggestions" are web searches (they open the browser), and an app that is not installed is listed only there
    /// (2026-11-25, 汽水音乐 on an iPhone without it opened Chrome). Section headers start at the left margin, a row's
    /// text after its icon: a row whose nearest header above is a web one is a web suggestion.
    static func resultRows(_ lines: [(text: String, box: [Int])], labels: [String], size: CGSize)
        -> [(at: CGPoint, web: Bool, header: String?)] {
        guard size.width > 0, size.height > 0 else { return [] }
        let wants = Set(labels.map(Scripts.fold).filter { !$0.isEmpty })
        func isLabel(_ text: String) -> Bool {
            let line = Scripts.fold(text)
            if wants.contains(line) { return true }
            let cut = line.hasSuffix("…") ? String(line.dropLast()) : line.hasSuffix("...") ? String(line.dropLast(3)) : nil
            return cut.map { c in c.count >= 3 && wants.contains { $0.hasPrefix(c) } } ?? false
        }
        let boxed = lines.filter { $0.box.count == 4 }
        let margin = (boxed.map { $0.box[0] }.min() ?? 0) + Int(size.width * 0.03)
        func header(_ line: (text: String, box: [Int])) -> String? {
            boxed.filter { $0.box[0] <= margin && $0.box[3] <= line.box[1] }.max { $0.box[3] < $1.box[3] }?.text
        }
        let topHit = boxed.first { topHitHeaders.contains(Scripts.fold($0.text)) }
        let rows = boxed.compactMap { line -> (at: CGPoint, web: Bool, header: String?)? in
            guard isLabel(line.text) else { return nil }
            let p = CGPoint(x: Double(line.box[0] + line.box[2]) / 2 / size.width, y: Double(line.box[1] + line.box[3]) / 2 / size.height)
            let over = header(line)
            // An exact match near the top can be the search field. Keep a high result under a recognized header.
            if let topHit, line.box[3] <= topHit.box[1] { return nil }
            if p.y < 0.12 {
                guard let over, topHitHeaders.contains(Scripts.fold(over)) || webHeaders.contains(Scripts.fold(over)) else { return nil }
            }
            // under Settings: the app's page in Settings, not the app (left out: never tapped, never "not installed")
            if let over, settingsHeaders.contains(Scripts.fold(over)), line.box[0] > margin { return nil }
            let search = over.map(Scripts.fold).map { webHeaders.contains($0) || suggestionHeaders.contains($0) } ?? false
            return (0.06...0.95).contains(p.y) && (0...1).contains(p.x) ? (p, search, over) : nil
        }.sorted { $0.at.y < $1.at.y }
        // On our Japanese test phone, Siri offered a web search for Files above the ファイル row under App.
        // Only a matching Top Hit can take precedence over an explicit app result.
        if isTopHit(rows) { return rows }
        let apps = rows.filter { row in row.header.map { appHeaders.contains(Scripts.fold($0)) } ?? false }
        return apps.isEmpty ? rows : apps
    }

    /// Lines that show `name` (folded).
    static func count(_ name: String, in lines: [String]) -> Int {
        let want = Scripts.fold(name)
        return want.isEmpty ? 0 : lines.filter { Scripts.fold($0).contains(want) }.count
    }

    /// The name shows in the search field and again in the results (a label cut short with "…" counts):
    /// only the field = no such app; Return would open whatever matched instead (a message, 2026-11-03).
    /// The results may list the app under another of its `labels` (the iPhone's language: "Notes" typed, メモ
    /// listed); widths and kana are folded (Scripts.fold).
    static func listed(_ name: String, in lines: [String], as labels: [String] = []) -> Bool {
        func shows(_ want: String, _ line: String) -> Bool {
            if line.contains(want) { return true }
            let cut = line.hasSuffix("…") ? String(line.dropLast()) : line.hasSuffix("...") ? String(line.dropLast(3)) : nil
            return cut.map { $0.count >= 3 && want.hasPrefix($0) } ?? false
        }
        let want = Scripts.fold(name), others = labels.map(Scripts.fold).filter { !$0.isEmpty && $0 != want }
        guard !want.isEmpty else { return false }
        let folded = lines.map(Scripts.fold)
        let typed = folded.filter { shows(want, $0) }.count
        return typed >= 2 || typed >= 1 && folded.contains { line in !shows(want, line) && others.contains { shows($0, line) } }
    }
}

private extension Optional {
    func asyncMap<T>(_ f: (Wrapped) async -> T) async -> T? {
        guard let self else { return nil }
        return await f(self)
    }
}
