import Foundation

/// Before a tap is sent: its spot from its words, then the checks that hold it back, in order. The first that holds
/// it wins; `.ask` goes to the user as a confirm (PayGuard).
extension AgentLoop {
    /// The text lines of `shot` (centres in 0-1000) for the checks before a tap. The look's frame: its tree's OCR;
    /// another frame: read once and kept for the next check (2026-11-19: three full reads of one frame before
    /// every tap, 4 s with the app in the background).
    func lookLines(for shot: Data) async -> [DemoAnalysis.Line] {
        if let read = readLines(for: shot) { return read }
        if let tree = await lateLookTree(for: shot) {
            let lines = DemoAnalysis.texts(of: tree, limit: 200)
            shotLines = (shot, lines)
            return lines
        }
        let lines = await Self.screenLines(shot)
        shotLines = (shot, lines)
        return lines
    }

    static let bandReuseX = 100, bandReuseY = 30

    /// The text under a tap (PayGuard, inventory, send): from the look's lines when they are already read, else from
    /// a read of a small box around the tap only (never waiting on a still-building full-screen `UITree`, which goes on
    /// in the background for `ElementsReport`). Kept for the tap's other checks.
    func tapLabel(_ x: Int, _ y: Int, on shot: Data) async -> String? {
        if let read = readLines(for: shot) { return IntentLearner.label(at: x, y, in: read) }
        if let tree = framePrep.builtTree(for: shot) {
            if shot == lookFrame, lookTree == nil { lookTree = tree }
            let lines = DemoAnalysis.texts(of: tree, limit: 200)
            shotLines = (shot, lines)
            DebugLog.write("tap checks: the built tree of the look read the screen")
            return IntentLearner.label(at: x, y, in: lines)
        }
        if let band = tapBand, band.shot == shot, abs(band.x - x) <= Self.bandReuseX, abs(band.y - y) <= Self.bandReuseY {
            return IntentLearner.label(at: x, y, in: band.lines)
        }
        let started = now()
        let source = (shot == lookFrame ? lookSent : nil) ?? shot
        let lines = await Self.bandLines(source, around: x, y)
        tapBand = (shot, x, y, lines)
        DebugLog.write(String(format: "tap checks: read the band around the tap in %.0f ms", (now() - started) * 1000))
        return IntentLearner.label(at: x, y, in: lines)
    }

    /// The lines of a box of `frame` around (x, y) (0-1000: half the width, a sixth of the height), in the whole
    /// frame's units. A band of the full width still took 661 ms on the 13 Pro (2026-11-28).
    nonisolated static func bandLines(_ frame: Data, around x: Int, _ y: Int, halfW: Int = 250, halfH: Int = 80) async
        -> [DemoAnalysis.Line] {
        guard let image = Vision.image(frame) else { return [] }
        let w = Double(image.width), h = Double(image.height)
        let left = max(0, Int(Double(x - halfW) / 1000 * w)), right = min(image.width, Int(Double(x + halfW) / 1000 * w))
        let top = max(0, Int(Double(y - halfH) / 1000 * h)), bottom = min(image.height, Int(Double(y + halfH) / 1000 * h))
        guard right > left, bottom > top,
              let box = image.cropping(to: CGRect(x: left, y: top, width: right - left, height: bottom - top)) else { return [] }
        return await UITreeOCR.lines(box, whole: true).filter { $0.box.count == 4 }.map { line in
            let b = line.box.map(Double.init)
            return DemoAnalysis.Line(text: line.text, x: Int((Double(left) + (b[0] + b[2]) / 2) / w * 1000),
                                     y: Int((Double(top) + (b[1] + b[3]) / 2) / h * 1000),
                                     halfW: Int((b[2] - b[0]) / 2 / w * 1000),
                                     halfH: Int((b[3] - b[1]) / 2 / h * 1000))
        }
    }

    /// The look's tree when the look went before it was built (FramePrep.treeWait 0): it has been building through
    /// the model call, so waiting for it is shorter than reading the screen again. More than `FramePrep.behind` past
    /// the reply twice in a row = this phone is too slow for it: the rest of the run builds none (`treesLate`).
    func lateLookTree(for shot: Data) async -> UITree? {
        guard shot == lookFrame, lookTree == nil, wantsTree, treesLate < FramePrep.lateLimit else { return nil }
        let started = now()
        let tree = await framePrep.tree(for: shot, within: FramePrep.lateTreeWait)
        let waited = now() - started
        treesLate = tree != nil && waited < FramePrep.behind ? 0 : treesLate + 1
        DebugLog.write(String(format: "tree for the tap checks: %@ after %.2f s more", tree == nil ? "none" : "built", waited)
                       + (treesLate < FramePrep.lateLimit ? "" : "; the tap checks stop waiting for it (late \(treesLate) times in a row)"))
        guard let tree else { return nil }
        lookTree = tree
        if let sent = lookSent { ElementsReport.shared.set(tree, image: sent) }
        return tree
    }

    /// The look went before its tree was built: the tree goes on building beside the model call, and once it is
    /// there its element boxes go with the next actor request (X-Handsy-Elements, free line only; Settings). Never
    /// waited on. A tree slower than `FramePrep.slowTree` counts toward `slowTrees` (the phone is too slow for it).
    func reportTreeWhenBuilt(frame: Data, sent: Data) {
        Task { [weak self] in
            guard let self else { return }
            let started = now()
            guard let tree = await framePrep.tree(for: frame, within: FramePrep.reportTreeWait) else {
                DebugLog.write(String(format: "elements: no tree within %.0f s", FramePrep.reportTreeWait))
                return
            }
            slowTrees = tree.totalSeconds > FramePrep.slowTree ? slowTrees + 1 : 0
            if !wantsTree { DebugLog.write(String(format: "tree took %.1f s: no tree for the rest of the run", tree.totalSeconds)) }
            if lookFrame == frame, lookTree == nil { lookTree = tree }
            ElementsReport.shared.set(tree, image: sent)
            DebugLog.write(String(format: "elements: tree built %.2f s after the look", now() - started))
        }
    }

    /// The lines of `shot` only when they are already read (the look's tree, or kept): Enter never waits for a read.
    func readLines(for shot: Data) -> [DemoAnalysis.Line]? {
        if shot == limitFrame, !limitLines.isEmpty { return limitLines }
        if shot == lookFrame, lookTree == nil, let tree = framePrep.builtTree(for: shot) { lookTree = tree }
        if shot == lookFrame, let tree = lookTree { return DemoAnalysis.texts(of: tree, limit: 200) }
        if let kept = shotLines, kept.shot == shot { return kept.lines }
        return nil
    }

    /// A real send (a tap on a send button: the label under the tap, or a text tap's words; Enter while a send key
    /// or button shows) goes through SendGuard's hard gate. `fresh`: nothing was typed since `shot` was taken, so it
    /// shows what the field holds. A tap: the lines the tap checks read anyway (PayGuard, kept). Enter: only lines
    /// already read; none read = not known as a send, the soft hold in perform as before. Never a new read for Enter.
    func sendCheck(_ act: JObject, on shot: Data?, fresh: Bool) async -> TapCheck {
        var lines: [DemoAnalysis.Line] = []
        let again: String
        let step = steps.count + 1
        if act["action"]?.str == "tap" {
            var under: String?
            if let x = act["x"]?.int, let y = act["y"]?.int, let shot { under = await tapLabel(x, y, on: shot) }
            guard SendGuard.isSend(under) || SendGuard.isSend(act["text"]?.str) else { return .send }
            if fresh, sendGuard.needsScreenLines(step: step), let shot {
                lines = await lookLines(for: shot)  // a send: the whole screen shows what the field holds
            }
            again = "tap it again"
        } else if Actions.isEnter(act), let read = shot.flatMap({ readLines(for: $0) }), SendGuard.sendShown(read) {
            lines = read
            again = "key enter again"
        } else {
            return .send  // not a send: Enter in a search field stays with the soft hold in perform
        }
        switch sendGuard.send(step: step, lines: fresh && !lines.isEmpty ? lines : nil, again: again) {
        case .go: return .send
        case .hold(let why):
            DebugLog.write("send guard: not sent, held once (\(why.prefix(60)))")
            return .held(why)
        case .ask(let why):
            // the user already answered this very send in the last few steps
            let answer = steps.suffix(PayGuard.recent).last { ($0["reason"]?.str ?? "").contains(why) }?["action"]?.str
            if answer == "confirmed" {
                sendGuard.went(step: step)
                return .send
            }
            if answer == "skipped" {
                return .held("not sent: the user did not want it sent as it is (\(why)). "
                    + "\(SendGuard.clearHint) and type the message again, or stop")
            }
            DebugLog.write("send guard: asking the user (\(why.prefix(60)))")
            return .askAlways(why)
        }
    }

    enum TapCheck: Equatable {
        case send
        case held(String)
        case ask(String)
        case askAlways(String)  // asked in every ask mode: the send guard, where no setting lets a broken send go out
    }

    func checkTap(_ act: inout JObject, shot: Data?, earlierTap: Bool, fresh: Bool) async -> TapCheck {
        // Each check's time, logged when they took over 1 s together (1.3-2 s per tap on an -O build, 2026-11-28):
        // which one to make cheaper.
        var times: [(String, Double)] = [], mark = now()
        func lap(_ name: String) { let t = now(); times.append((name, t - mark)); mark = t }
        defer {
            let total = times.reduce(0) { $0 + $1.1 }
            if total > 1 {
                DebugLog.write("step: tap checks " + times.map { String(format: "%@ %.0f ms", $0.0, $0.1 * 1000) }.joined(separator: ", "))
            }
        }
        let unplaced = await placeTextTap(&act, settleFirst: earlierTap); lap("place")
        if let unplaced { return .held(unplaced) }
        if let off = OffScreen.reason(act, image: OffScreen.modelSize(shot)) {  // y 1108 tapped the home bar's edge (2026-11-13)
            DebugLog.write("step: tap not sent, \(off)")
            return .held(off)
        }
        let ask = await payGuardReason(act, on: shot); lap("pay")
        if let ask { return .ask(ask) }
        let check = await sendCheck(act, on: shot, fresh: fresh); lap("send")
        if check != .send { return check }
        let held = await inventoryHold(act, on: shot); lap("inventory")
        if let held { return .held(held) }
        if let x = act["x"]?.double, let y = act["y"]?.double, let held = AssistiveTouchGuard.held(x, y, hits: assistiveHits) {
            DebugLog.write("step: tap not sent, on the AssistiveTouch button")
            return .held(held)
        }
        if let tree = lookTree, let held = TabBarGuard.held(act, lines: tree.lines, w: tree.w, h: tree.h) {
            DebugLog.write("step: tap not sent, \(held)")
            return .held(held)
        }
        if let tree = lookTree, let held = SpotlightRowGuard.held(act, lines: tree.lines, w: tree.w, h: tree.h, steps: steps) {
            DebugLog.write("step: tap not sent, a Spotlight row that is not the app")
            return .held(held)
        }
        if let off = IslandGuard.apply(&act, zone: island()) {
            DebugLog.write("step: tap not sent, \(off)")
            return .held(off)
        }
        return .send
    }
}

/// A tap by coordinates on a tab bar label its THINK never names: what the model meant (a list card at the screen's
/// bottom) is under the tab bar. 2026-11-19, 美团: order cards aimed at y 943 and 972 opened 神券 and 我的.
/// A tab bar is a row: three or more short labels side by side along the bottom, over half the width, and the tap
/// is nearest that label of the row (2026-11-21: any short word low on the screen counted, and Notes' compose, the
/// Phone search button and a dock icon were held 12 times in 17 user runs).
enum TabBarGuard {
    nonisolated static func held(_ act: JObject, lines: [(text: String, box: [Int])], w: Int, h: Int) -> String? {
        guard act["text"] == nil, let x = act["x"]?.double, let y = act["y"]?.double, y >= TapText.tabBar * 1000,
              w > 0, h > 0, let thought = act["thought"]?.str, !thought.isEmpty else { return nil }
        let (px, py, W, H) = (x / 1000 * Double(w), y / 1000 * Double(h), Double(w), Double(h))
        let short = lines.compactMap { l -> (text: String, b: [Double])? in
            let t = l.text.trimmingCharacters(in: .whitespaces), b = l.box.map(Double.init)
            guard !t.isEmpty, t.count <= 4, b.count == 4, b[1] >= TapText.tabBar * H - 0.02 * H else { return nil }
            // one sign that is not a CJK character is an icon read as text (the Phone search button's magnifier,
            // 2026-11-21); a one-character tab such as 我 stays
            if t.count == 1, !t.unicodeScalars.allSatisfy({ (0x4E00...0x9FFF).contains($0.value) }) { return nil }
            return (t, b)
        }
        let hit = short.first { l in  // the label and its icon above it, about one tab wide
            px >= l.b[0] - 0.06 * W && px <= l.b[2] + 0.06 * W && py >= l.b[1] - 0.06 * H && py <= l.b[3] + 0.02 * H
        }
        guard let hit, !thought.contains(hit.text) else { return nil }
        let mid = { (b: [Double]) in ((b[0] + b[2]) / 2, (b[1] + b[3]) / 2) }
        let row = short.filter { abs(mid($0.b).1 - mid(hit.b).1) <= 0.015 * H }
        guard row.count >= 3, let left = row.map({ $0.b[0] }).min(), let right = row.map({ $0.b[2] }).max(),
              right - left >= 0.5 * W,
              let nearest = row.min(by: { abs(mid($0.b).0 - px) < abs(mid($1.b).0 - px) }), nearest.text == hit.text
        else { return nil }
        let label = hit.text
        return "not tapped: \(Int(x)), \(Int(y)) is the tab bar's \"\(label)\", which your THINK does not name; what you "
            + "meant is under the tab bar: scroll the list up a little first, then tap it"
    }
}

/// A tap on a Spotlight row that is not an app: a web suggestion (under 建议 / Suggestions: it opens Safari or Baidu)
/// or an app's page in Settings (under 设置 / Settings). 2026-11-29: 11 runs failed to open an app; in 4 the tap went
/// to the web suggestion (3 of them Manina's), in one to 小红书 under 设置, which opened Settings. Held once per run
/// for each kind with what to do instead; the model's next answer stands (a web search on purpose goes through).
/// Only on Spotlight (its Top Hit, Siri Suggestions or Search in Apps header is on screen) and only from the look's
/// own lines: nothing is read for it.
enum SpotlightRowGuard {
    enum Row: String { case web, settings }

    /// Spotlight's header over "search in apps", per language (folded).
    static let searchInApps: Set<String> = Set(["Search in Apps", "Search in App", "在App中搜索", "在 App 中搜索",
                                                "在App中搜尋", "在 App 中搜尋"].map(Scripts.fold))

    /// The section of Spotlight the point (0-1000) is in, when it is a web or a Settings one: the nearest section
    /// header above it at the left margin (a row's text starts after its icon, further right).
    nonisolated static func row(at x: Double, _ y: Double, lines: [(text: String, box: [Int])], w: Int, h: Int) -> Row? {
        guard w > 0, h > 0 else { return nil }
        let boxed = lines.filter { $0.box.count == 4 }
        let folded = boxed.map { Scripts.fold($0.text) }
        guard folded.contains(where: { AppOpener.topHitHeaders.contains($0) || AppOpener.suggestionHeaders.contains($0)
            || searchInApps.contains($0) }) else { return nil }
        let margin = (boxed.map { $0.box[0] }.min() ?? 0) + Int(Double(w) * 0.03)
        let py = y / 1000 * Double(h)
        // the search field (iOS 26+: at the bottom, over the keyboard when it shows) is the lowest line with a letter above
        // the keys (five or more read as single letters); a tap on it or below is not a row
        let keys = boxed.filter { $0.text.count == 1 && $0.text.first?.isLetter == true }
        let keyTop = keys.count >= 5 ? keys.map { $0.box[1] }.min() ?? h : h
        if let field = boxed.filter({ $0.text.count > 1 && $0.text.contains(where: \.isLetter) && $0.box[3] <= keyTop }).max(by: { $0.box[1] < $1.box[1] }),
           Double(field.box[1]) > 0.45 * Double(h), py >= Double(field.box[1]) - 0.01 * Double(h) { return nil }
        guard let header = boxed.filter({ $0.box[0] <= margin && Double($0.box[3]) <= py })
            .max(by: { $0.box[3] < $1.box[3] }) else { return nil }
        let name = Scripts.fold(header.text)
        if AppOpener.webHeaders.contains(name) { return .web }
        if AppOpener.settingsHeaders.contains(name) { return .settings }
        return nil
    }

    nonisolated static func held(_ act: JObject, lines: [(text: String, box: [Int])], w: Int, h: Int, steps: [JObject]) -> String? {
        guard let x = act["x"]?.double, let y = act["y"]?.double, let row = row(at: x, y, lines: lines, w: w, h: h) else { return nil }
        let why = reason(row)
        guard !steps.contains(where: { $0["result"]?.str == why }) else { return nil }  // once per run: the next one goes
        return why
    }

    static func reason(_ row: Row) -> String {
        switch row {
        case .web:
            return "not tapped: this row is under Spotlight's Suggestions (建议), a web search: it opens the browser "
                + "(Safari, Baidu), not an app. To start an app use open APP, or tap its icon under the Top Hit "
                + "(最佳搜索结果); an app listed only under Suggestions is not installed. Tap this row again only if "
                + "the goal is a web search"
        case .settings:
            return "not tapped: this row is under Spotlight's Settings (设置): it opens the app's page in Settings, "
                + "not the app. To start the app use open APP, or tap its icon under the Top Hit (最佳搜索结果). Tap "
                + "it again only if the goal is that settings page"
        }
    }
}
