import Foundation

/// The same gesture right after it left the screen unchanged is not sent at once: the model is asked once more in
/// the same round, with a line in its history saying so. Told "screen did NOT change", a model still often picks the
/// very same action; another target, a scroll, Back or asking for help is what moves a run on.
/// At most once per round: the same answer again is sent, so NoProgress, TouchCheck and the stall count still see
/// the repeats. Pure: the loop feeds the new reply's actions and the steps so far.
enum RepeatGuard {
    /// The step's action name (not a move: nothing was sent).
    static let action = "blocked"
    /// Gestures held back: all but Home, whose second press is not the same (Pointer.goHome flicks up then).
    static let held = Actions.gestures.subtracting(["home"])

    /// The new round's first gesture, when it is the same as the previous round's last one (NoProgress.same) and
    /// that left the screen unchanged (the verdict the stall count uses). Anything recorded in between (reconnected,
    /// help, a user's takeover) means the screen may be new: nil.
    static func repeated(_ acts: [JObject], after steps: [JObject]) -> JObject? {
        guard let first = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") }),
              held.contains(first["action"]?.str ?? ""),
              let last = steps.last(where: { $0["plan"] == nil }),
              Actions.gestures.contains(last["action"]?.str ?? ""), last["changed"] == .bool(false),
              NoProgress.same([first], [last]) else { return nil }
        return first
    }

    /// The line the model reads in its history: what was not done and what else there is.
    static func reason(_ action: String) -> String {
        "Not done: the same \(action) just left the screen unchanged. "
            + "Choose a different way (another target, scroll, back, open the app, or ask for help)."
    }

    /// The answer to that hold was the same gesture again (issue #166: runs went around this small loop). Asked
    /// once more, plainly; a third same answer is sent as before. Starts like `reason`, so StuckGuard leaves it out.
    static func insist(_ action: String) -> String {
        "Not done: the same \(action) a second time, and it already changed nothing. Do not repeat it: use a "
            + "different kind of action (another element, a scroll, back, a key, or ask for help)."
    }

    /// The first gesture of `acts`.
    static func first(_ acts: [JObject]) -> JObject? { acts.first { Actions.gestures.contains($0["action"]?.str ?? "") } }
}

/// The tap right after a "confirmed" row did the risky thing (add to cart, send, buy, post). Another tap there
/// would do it again: iddzz 2026-11-12, the add-to-cart button sat where the options sheet's button was, every tap
/// "changed the screen", and four chairs went into the cart. Such a tap is not sent at once: the model is told why
/// and asked once more (the planner answers); its second answer stands.
/// A third tap on the same spot while the screen stays much the same, even when each one read as "changed": the
/// pointer, an animation or the Live Activity count as change, so the guard above lets such a repeat through. The rounds before must each have been that one tap with no big change
/// (NoProgress); a tap that moves the screen a lot each time (Next, Continue) is never held.
enum ThirdTapGuard {
    static func repeated(_ acts: [JObject], progress: NoProgress) -> JObject? {
        guard let first = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") }),
              first["action"]?.str == "tap", progress.repeats >= 1, !progress.moved, progress.last.count == 1,
              NoProgress.same([first], progress.last) else { return nil }
        return first
    }

    static let reason = "Not done: the same tap a third time, and the screen has stayed much the same. The target is "
        + "likely not what you think; choose another element, scroll, go back, or ask for help."
}

/// The same tap again and again while the screen changes each time, so neither guard above sees a repeat: a dialog
/// the tap brings up and the next tap (outside it) closes, over a page that animates. 2026-11-28, a mini-program's
/// guide: 9 taps on 开始使用, each bringing up its consent dialog (拒绝/同意) and the next closing it. Held once
/// every `after` taps on one spot; the model's next answer stands, so a stepper's + tapped on purpose goes on.
enum SameTapGuard {
    // the new tap would be the seventh on that spot: 2026-12-01 "浇 5 次" was held at the fourth; the 9-tap consent
    // loop of 11-28 is still held
    static let after = 6

    static func repeated(_ acts: [JObject], after steps: [JObject]) -> JObject? {
        guard let new = RepeatGuard.first(acts), new["action"]?.str == "tap" else { return nil }
        var same = 0
        for step in steps.reversed() {
            let name = step["action"]?.str ?? ""
            if name == RepeatGuard.action {
                if step["reason"]?.str == reason { break }  // counted again from the last hold
                continue
            }
            guard step["plan"] == nil, Actions.gestures.contains(name) else { continue }
            guard NoProgress.same([new], [step]) else { break }
            same += 1
        }
        return same >= after ? new : nil
    }

    static let reason = "Not done: the same tap a seventh time in a row. The screen changes each time, but you are going "
        + "around in a circle (a dialog that comes back, an animation). If a dialog asks to agree to terms, a privacy "
        + "policy or a permission, do not tap around it: use confirm with what it asks, and the user decides. "
        + "Otherwise choose another element, scroll, go back, or ask for help."
}

enum CommitGuard {
    static let near = 40.0  // the 0–1000 grid: the same button

    static func commit(in steps: [JObject]) -> JObject? {
        guard let at = steps.lastIndex(where: { $0["action"]?.str == "confirmed" }) else { return nil }
        return steps[(at + 1)...].first { $0["action"]?.str == "tap" }
    }

    /// Only right after the commit: once another gesture came between (a bulk delete swipes the next row, taps its
    /// checkbox or a dialog's button), the same spot is a new item's button and is not held.
    static func repeated(_ acts: [JObject], after steps: [JObject]) -> JObject? {
        guard let tap = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") }),
              tap["action"]?.str == "tap", let x = tap["x"]?.double, let y = tap["y"]?.double,
              let at = steps.lastIndex(where: { $0["action"]?.str == "confirmed" }),
              let done = commit(in: steps), let dx = done["x"]?.double, let dy = done["y"]?.double,
              abs(x - dx) <= near, abs(y - dy) <= near,
              steps.last?["action"]?.str != RepeatGuard.action else { return nil }  // asked once already
        let since = steps[(at + 1)...].filter { $0["plan"] == nil && Actions.gestures.contains($0["action"]?.str ?? "") }
        let onlyThere = since.allSatisfy {
            $0["action"]?.str == "tap" && abs(($0["x"]?.double ?? -1e3) - dx) <= near && abs(($0["y"]?.double ?? -1e3) - dy) <= near
        }
        return onlyThere ? tap : nil
    }

    static let reason = "Not done: this taps where the confirmed step was already done, and would do it again "
        + "(add, send or buy twice). Look for proof it took effect (a success message, the cart's count, the sent "
        + "message) and finish with done; tap it again only if the screen shows it did not happen."
}

/// Back and forth: the new gesture would make A, B, A, B (two moves undoing each other, e.g. a tab and back, or a
/// sheet opened and closed). Held back once like a repeat. Only when the screen came back as it was: a bulk delete
/// (swipe the row, tap 删除, swipe the next row, tap 删除) repeats the same two moves on new content each time, and
/// `sameScreen` (the screens before the two A's) tells it apart.
enum LoopGuard {
    static func repeated(_ acts: [JObject], after steps: [JObject], sameScreen: (Int, Int) -> Bool = { _, _ in true }) -> JObject? {
        guard let new = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") }),
              RepeatGuard.held.contains(new["action"]?.str ?? "") else { return nil }
        let sent = steps.indices.filter { steps[$0]["plan"] == nil && Actions.gestures.contains(steps[$0]["action"]?.str ?? "") }.suffix(3)
        guard sent.count == 3 else { return nil }
        let (ia, ib, ic) = (sent[sent.startIndex], sent[sent.startIndex + 1], sent[sent.startIndex + 2])
        let (a, b, c) = (steps[ia], steps[ib], steps[ic])
        func same(_ p: JObject, _ q: JObject) -> Bool { NoProgress.same([p], [q]) }
        guard same(a, c), same(b, new), !same(a, b), sameScreen(ia, ic) else { return nil }
        // "like, next video": a tap and a swipe up that brought new content repeat on a feed without undoing each
        // other; a mirrored feed looks alike from video to video, so `sameScreen` was fooled (Douyin, 2026-12-02)
        if [a, b].filter(Self.onToNew).count == 1 { return nil }
        return new
    }

    /// A swipe up that changed the screen: on to the next item (a feed, a list), not back. A swipe down may close a
    /// sheet a tap opened, so it is not one.
    static func onToNew(_ step: JObject) -> Bool {
        guard step["action"]?.str == "swipe", step["changed"] == .bool(true),
              let y1 = step["y1"]?.double, let y2 = step["y2"]?.double else { return false }
        return y1 - y2 >= 200
    }

    static let reason = "Not done: this would go back and forth between the same two moves (A, B, A, B) without "
        + "getting closer to the goal. Choose a different way, or ask for help."
}

/// Back and forth on a screen that changes each time: LoopGuard needs the screen to come back as it was, so two
/// taps that each reload a list (a sort and a search tab, 2026-11-17: about 150 taps in one run) were never held.
/// Here the screen is not looked at: the same two taps in turn for `cycles` rounds (the new one included) are held
/// once, and when the model goes on and the pair is held again, the run asks the user. A bulk delete that taps
/// the same two spots on each row is held once too; its second answer stands until the next `cycles` rounds.
enum PingPongGuard {
    static let cycles = 4  // A, B four times each: 8 taps

    /// The new tap when it would make the `cycles`-th round of the same two taps (or a tap and back) since the
    /// last hold of this guard.
    static func repeated(_ acts: [JObject], after steps: [JObject]) -> JObject? {
        guard let new = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") }) else { return nil }
        let since = steps.lastIndex(where: held).map { $0 + 1 } ?? 0
        return alternating(sent(steps[since...]).suffix(2 * cycles - 1) + [new]) ? new : nil
    }

    /// The pair was held before and the taps went on in turn ever since: asking the model again won't help.
    static func again(_ steps: [JObject], _ acts: [JObject]) -> Bool {
        guard let at = steps.lastIndex(where: held), let new = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") })
        else { return false }
        return alternating(sent(steps[..<at]).suffix(2 * cycles - 1) + sent(steps[(at + 1)...]) + [new])
    }

    private static func held(_ step: JObject) -> Bool { step["action"]?.str == RepeatGuard.action && step["reason"]?.str == reason }
    private static func sent(_ steps: ArraySlice<JObject>) -> [JObject] {
        steps.filter { $0["plan"] == nil && Actions.gestures.contains($0["action"]?.str ?? "") }
    }

    /// At least `cycles` rounds of two different taps in turn.
    private static func alternating(_ run: [JObject]) -> Bool {
        func same(_ p: JObject, _ q: JObject) -> Bool { NoProgress.same([p], [q]) }
        guard run.count >= 2 * cycles, run.allSatisfy(pair), !same(run[0], run[1]) else { return false }
        return run.indices.allSatisfy { same(run[$0], run[$0 % 2]) }
    }

    private static func pair(_ act: JObject) -> Bool { ["tap", "back"].contains(act["action"]?.str ?? "") }

    static let reason = "Not done: you have tapped the same two places in turn \(cycles) times. The screen changes, "
        + "but you are not getting closer to the goal. Choose a different way (another element, scroll, back), or ask for help."
    static let stuck = "stuck: tapped the same two places back and forth again after being told"
}

/// A swipe on the Home Screen pages through apps or pulls down Search: `open` starts any app from there. Held
/// back once; a swipe from a screen edge (Control Center, Notification Center) is not.
/// Swipe after swipe with nothing read, noted or tapped in between: what is looked for may be above, or the page
/// scrolled past the item into other content (recommendations under an order). Henry 2026-11-18: a detail page
/// scrolled into the feed below it and the model kept scrolling down. Held back once per run of swipes.
/// A task that is about scrolling (a video feed, comments, a long list) gets `browsing` swipes before the hold:
/// 2026-12-01, 33 runs held at the fourth swipe while paging on purpose, 6 of them then reported done early.
enum ScrollGuard {
    static let after = 3
    static let browsing = 12
    private static let browseWords = ["刷", "浏览", "翻", "视频", "评论", "车次", "列表", "scroll", "browse", "feed",
                                      "swipe", "comments", "video"]

    static func limit(_ goal: String) -> Int {
        let g = goal.lowercased()
        return SwipeClamp.feed(goal) || browseWords.contains { g.contains($0) } || HomeSwipeGuard.homeGoal(goal) ? browsing : after
    }

    static func repeated(_ acts: [JObject], after steps: [JObject], goal: String = "") -> JObject? {
        guard let new = RepeatGuard.first(acts), new["action"]?.str == "swipe" else { return nil }
        var swipes = 0
        for step in steps.reversed() {
            let name = step["action"]?.str ?? ""
            if name == RepeatGuard.action, (step["reason"]?.str ?? "") == reason { return nil }  // asked once already
            if name == "swipe" { swipes += 1; continue }
            if Actions.gestures.contains(name) || ["read", "note", "collect", "find", "each", "snap"].contains(name) { break }
        }
        return swipes >= limit(goal) ? new : nil
    }

    static let reason = "Not done: this is another scroll after several in a row with nothing read or tapped. "
        + "Check the screen: if it shows content that is not what you are looking for (recommendations, another "
        + "list, the end of the item), you scrolled past it: scroll back up. If what you want is not on this page, "
        + "go back or use find \"WORDS\"."
}

/// A swipe on the Home Screen, where `open APP` is the way to an app. Held back once per stay on the Home Screen
/// (the second swipe goes), and never when the goal is about the Home Screen itself (its pages, folders, widgets):
/// on our test phone a goal to screenshot every Home Screen page was held at each page swipe until the stuck guard
/// asked for help.
enum HomeSwipeGuard {
    static let edge = 80.0
    private static let homeWords = ["home screen", "homescreen", "home page", "app library", "widget", "主屏幕", "主屏",
                                    "桌面", "资源库", "小组件", "ホーム画面"]

    static func homeGoal(_ goal: String) -> Bool {
        let g = goal.lowercased()
        return homeWords.contains { g.contains($0) }
    }

    /// The screen is the Home Screen: the run's start, or a `home` since, with only swipes after it.
    static func onHome(_ steps: [JObject], startsOnHome: Bool) -> Bool {
        for s in steps.reversed() {
            let name = s["action"]?.str ?? ""
            if ["resumed", "takeover", "reconnected", "help", "skipped"].contains(name) { return false }
            guard s["plan"] == nil, Actions.gestures.contains(name) else { continue }
            if name == "swipe" { continue }
            return name == "home"
        }
        return startsOnHome
    }

    static func repeated(_ acts: [JObject], after steps: [JObject], startsOnHome: Bool = false, goal: String = "") -> JObject? {
        guard !homeGoal(goal), let swipe = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") }),
              swipe["action"]?.str == "swipe", let x = swipe["x1"]?.double, let y = swipe["y1"]?.double,
              x > edge, x < 1000 - edge, y > edge, y < 1000 - edge, onHome(steps, startsOnHome: startsOnHome),
              !askedSinceHome(steps) else { return nil }
        return swipe
    }

    /// Held back already on this stay on the Home Screen (since its last `home`): the next swipe goes.
    private static func askedSinceHome(_ steps: [JObject]) -> Bool {
        for s in steps.reversed() {
            let name = s["action"]?.str ?? ""
            if name == RepeatGuard.action, s["reason"]?.str == reason { return true }
            if name == "home", s["plan"] == nil { return false }
        }
        return false
    }

    static let reason = "Not done: this is the Home Screen. Use open APP to start an app (it works from here); "
        + "swipe here only when the goal is about the Home Screen itself."
}

/// `done` from a run whose moves have changed nothing yet, in a chat with earlier runs or a saved intent's run (it ran
/// before): what the screen shows was
/// there when it started (an earlier run's result). Held back once; the second done stands.
enum DoneGuard {
    static func premature(_ acts: [JObject], after steps: [JObject], earlierRuns: Bool) -> Bool {
        guard earlierRuns, acts.contains(where: { $0["action"]?.str == "done" }),
              !steps.contains(where: { $0["action"]?.str == "resumed" }) else { return false }
        // the app's own open at the start is not the run's doing: after it, WeChat showed an earlier run's sent message
        // and the run of a saved intent was done in 17 s, nothing sent (2026-11-23)
        let changed = steps.contains { Actions.gestures.contains($0["action"]?.str ?? "") && $0["changed"] == .bool(true)
            && $0["auto"] != .bool(true) }
        let asked = steps.contains { $0["action"]?.str == RepeatGuard.action && $0["reason"]?.str == reason }
        return !changed && !asked
    }

    static let reason = "Not done yet: nothing this run did has changed the screen, so what it shows was already "
        + "there when the run started (an earlier run counts for nothing here). Do the goal now; give done only if "
        + "this screen itself answers it. When the goal is a question this screen or your answer already settles, "
        + "give the same done again: a second done is taken."
}

/// `done` on the run's first look, before any move of its own: an app still loading can read as the answer. The screen is let settle and compared with the look the done was made on; changed, the done is
/// held once and the model looks again. Unchanged, it stands at once (a question the screen answers costs no more).
enum FirstLookDone {
    static func due(_ acts: [JObject], after steps: [JObject]) -> Bool {
        guard acts.contains(where: { $0["action"]?.str == "done" }) else { return false }
        let moved = steps.contains { Actions.gestures.contains($0["action"]?.str ?? "") && $0["auto"] != .bool(true) }
        let fresh = steps.contains { ["resumed", "takeover", "restarted"].contains($0["action"]?.str ?? "") }
        let asked = steps.contains { $0["action"]?.str == RepeatGuard.action && $0["reason"]?.str == reason }
        return !moved && !fresh && !asked
    }

    static let reason = "Not done yet: the screen was still changing when you looked (an app still loading). This is "
        + "the screen now; check it again. If it answers the goal, give the same done again: a second done is taken."
}

/// "Nothing found" right after typing a search: results come in a moment later (Notes, App Store) and the screen
/// the model saw was still empty. Held back once so it looks again (2026-11-27, case 11: "0 条" while Notes held
/// harness notes, the results list not up yet one frame after Return).
enum EmptyResultGuard {
    static func premature(_ acts: [JObject], after steps: [JObject]) -> Bool {
        guard let done = acts.first(where: { $0["action"]?.str == "done" }), negative(done["answer"]?.str ?? ""),
              let last = steps.last(where: { $0["plan"] == nil && Actions.gestures.contains($0["action"]?.str ?? "") }),
              last["action"]?.str == "type" || Actions.isEnter(last) else { return false }
        return !steps.contains { $0["action"]?.str == RepeatGuard.action && $0["reason"]?.str == reason }
    }

    /// The answer says nothing was found.
    static func negative(_ answer: String) -> Bool {
        let a = answer.lowercased()
        let words = ["0 条", "0条", "0 个结果", "0个结果", "没有找到", "未找到", "找不到", "没有结果", "无结果", "没有搜到",
                     "no results", "0 results", "nothing found", "found nothing", "no matches", "none found"]
        return words.contains { a.contains($0) }
    }

    static let reason = "Not done yet: the search was only just typed, and results often take a second or two to show. "
        + "Wait (wait 2) and look at the list again; if it is still empty, give the same done again: a second done is taken."
}

/// A done whose answer is the model thinking aloud ("But wait — … Let me read … I should report …"): the person gets
/// its deliberation, not an answer, and here a count that said 2 and then 3 (2026-11-27, case 13). Held back once and
/// asked for the answer alone; the second done stands.
enum DeliberationGuard {
    static func rambling(_ acts: [JObject], after steps: [JObject]) -> Bool {
        guard let done = acts.first(where: { $0["action"]?.str == "done" }), thinking(done["answer"]?.str ?? "") else { return false }
        return !steps.contains { $0["action"]?.str == RepeatGuard.action && $0["reason"]?.str == reason }
    }

    /// Words of a mind still being made up, not of an answer.
    static func thinking(_ answer: String) -> Bool {
        let a = answer.lowercased().replacingOccurrences(of: "’", with: "'")
        let words = ["but wait", "wait —", "wait -", "wait,", "let me ", "i should ", "hmm", "on second thought",
                     "等等", "让我再", "我应该", "不对，", "再想想"]
        return words.contains { a.contains($0) }
    }

    static let reason = "Not done yet: your answer reads like your own thinking (\"wait\", \"let me\", \"I should\"), "
        + "not an answer for the person. Give done again with only the answer: the result itself in a sentence or a "
        + "short list, in the goal's language, with no reasoning. A second done is taken."
}

/// 2026-12-09: a done that one of the done guards held (DoneGuard, EmptyResultGuard, DeliberationGuard, the record
/// audit). The hold row only said why, so the re-ask saw neither the done nor its answer: the planner answering it
/// went on acting and the run tapped on until the person stopped it, the answer lost. Now the hold row keeps the
/// answer, the prompt shows it while nothing has changed the screen since (`hint`), and the run ends with it when it
/// makes no progress after the hold: a move that changes nothing, a stop or an ask for help with nothing changed on
/// the screen since (AgentLoop.endWithHeldDone).
enum HeldDone {
    static let field = "held_done"
    /// On a gesture: the done that came after it in the same reply, cut by Actions.blindSafe. It holds like a held
    /// done, with that gesture as the move after it (a "tap 好的, done" whose tap changed nothing ends with it).
    static let cutField = "cut_done"
    /// Steps after which the screen may be another one: the held answer is no longer what the screen shows.
    private static let fresh: Set<String> = ["takeover", "resumed", "restarted"]

    /// The answer of the round's done, when it has one.
    static func answer(_ acts: [JObject]) -> String? {
        acts.first { $0["action"]?.str == "done" }.map { $0["answer"]?.str ?? "" }
    }

    /// The last held done's answer, unless a done came after it (the run's own result then).
    static func latest(_ steps: [JObject]) -> String? {
        for step in steps.reversed() {
            let name = step["action"]?.str ?? ""
            if name == "done" || fresh.contains(name) { return nil }
            if name == RepeatGuard.action, let answer = step[field]?.str { return answer }
            if let answer = step[cutField]?.str { return answer }
        }
        return nil
    }

    /// `latest`, while no move since the hold has changed the screen: what the done read is still in front.
    static func pending(_ steps: [JObject]) -> String? {
        guard let answer = latest(steps) else { return nil }
        return movesSince(steps).contains { $0["changed"] == .bool(true) } ? nil : answer
    }

    /// A move after the hold changed nothing: the screen still shows what the held done read, so it stands.
    static func stands(_ steps: [JObject]) -> Bool {
        pending(steps) != nil && movesSince(steps).last?["changed"] == .bool(false)
    }

    /// The gestures after the last hold of a done.
    private static func movesSince(_ steps: [JObject]) -> [JObject] {
        guard let at = steps.lastIndex(where: { $0["action"]?.str == RepeatGuard.action && $0[field] != nil || $0[cutField] != nil })
        else { return [] }
        let from = steps[at][cutField] != nil ? at : at + 1  // a cut done's own gesture is the move after it
        return steps[from...].filter { Actions.gestures.contains($0["action"]?.str ?? "") }
    }

    /// Next to the reply format while `pending`: whichever model answers sees the done it gave and can give it again.
    static func hint(_ steps: [JObject]) -> String {
        // a cut done has no blocked line to point at: its gesture's result is the next look's news
        guard let answer = pending(steps), steps.last(where: { $0[cutField] != nil || $0[field] != nil })?[field] != nil else { return "" }
        return "\n\nYour done was held once (the blocked line says why). Its answer was: \"\(answer)\". Do what the "
            + "blocked line asks; when this screen confirms the answer, give done again with it (a second done is "
            + "taken). Act on only if the screen shows the answer is wrong or incomplete."
    }

    static func done(_ answer: String, why: String) -> JObject {
        ["action": .str("done"), "answer": .str(answer), "reason": .str("the done held once stands: \(why)")]
    }
}

/// A send (key enter) right after a Chinese `type` that stopped part way: what is in the field may be pinyin letters,
/// not the words (a nine-key or another keyboard, a word left uncommitted). Held back once with what was left. A tap
/// is never held (2026-11-20: Amap's suggestion list already showed the place, the tap on it that listedHint asks
/// for was held, and the run spiralled into StuckGuard for ~2 min).
enum TypedGuard {
    static func repeated(_ acts: [JObject], after steps: [JObject]) -> JObject? {
        guard let new = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") }),
              let last = steps.last(where: { $0["plan"] == nil && Actions.gestures.contains($0["action"]?.str ?? "") }),
              last["action"]?.str == "type", last["typed"]?.str?.isEmpty == false,
              (last["text"]?.str ?? "").unicodeScalars.contains(where: { (0x4E00...0x9FFF).contains($0.value) }) else { return nil }
        return Actions.isEnter(new) ? new : nil
    }

    static func reason(_ left: String) -> String {
        "Not done: the last type stopped part way (\(left)), so the field may hold letters instead of the words. "
            + SendGuard.listedHint + "Else check the field; if it is wrong, \(SendGuard.clearHint) and type again, before sending."
    }
}

/// The same text typed again after it was typed and committed (a tap or Return after it changed the screen): what it
/// made (a reminder, a note, a sent message) is likely there already. Held back once; the second answer stands (a
/// search that found nothing may need the same words again). 2026-11-26: + / type 买牛奶 / Done three times over made
/// three reminders, and repeated sends were among the top free-line problems that week.
enum RetypeGuard {
    static func repeated(_ acts: [JObject], after steps: [JObject]) -> JObject? {
        guard let new = acts.first(where: { Actions.gestures.contains($0["action"]?.str ?? "") }),
              new["action"]?.str == "type", case let text = trim(new["text"]?.str ?? ""), !text.isEmpty
        else { return nil }
        // asked once already about this text since it was typed: the second answer stands, even with notebook or
        // planner steps in between (2026-12-02: a write between the holds let it hold three times, then stuck)
        if let typedAt = steps.lastIndex(where: { $0["action"]?.str == "type" && trim($0["text"]?.str ?? "") == text }),
           steps[(typedAt + 1)...].contains(where: { $0["action"]?.str == RepeatGuard.action
                                                      && ($0["reason"]?.str ?? "").hasPrefix("Not done: \"\(text)") }) { return nil }
        let moves = Array(steps.filter { $0["plan"] == nil && Actions.gestures.contains($0["action"]?.str ?? "") })
        // a type not read back (typedUnsure) may not be in the field: typing it again is the fix, not a repeat
        guard let at = moves.lastIndex(where: { $0["action"]?.str == "type" && trim($0["text"]?.str ?? "") == text
                                                 && $0["result"]?.str != AgentLoop.typedUnsure })
        else { return nil }
        // a clear after it took the text out again: typing it once more puts it back (2026-12-02, Notes: type, clear,
        // Return, then the retype was held until the run asked for help)
        if moves[(at + 1)...].contains(where: { $0["action"]?.str == "clear" }) { return nil }
        // a Return the app did not send ("not sent: the field holds only part of the text") committed nothing: the
        // search typed again in full was held (2026-11-27, case 20: 北京昌平 typed, Return refused, retype blocked)
        let committed = moves[(at + 1)...].contains {
            ($0["action"]?.str == "tap" || Actions.isEnter($0)) && $0["changed"] != .bool(false)
                && !($0["result"]?.str ?? "").hasPrefix("not sent")
        }
        return committed ? new : nil
    }

    static func reason(_ text: String) -> String {
        "Not done: \"\(text)\" was already typed earlier in this run and then committed (a tap or Return after it "
            + "changed the screen), so what it made may already be there (a saved item, a sent message). Look for it "
            + "on this screen first; type it again only if it is not there."
    }

    private static func trim(_ s: String) -> String { s.trimmingCharacters(in: .whitespacesAndNewlines) }
}

/// Waiting on a screen that stays on its loading state (Searching.., Loading, 加载中): the app itself is stuck, more
/// waiting won't help. After `limit` s of waits in a row with the loading words still up, the run stops and tells
/// the person why and what to do (2026-11-27, case 11: Notes sat on "Searching.." and the run waited 9 min, silent,
/// to the 600 s timeout). Words only: a spinner with no words is not caught.
enum LoadingGuard {
    static let limit = 60.0

    /// When the waits at the end of `steps` began (nil when the last move was not a wait). Holds, plans and notebook
    /// steps between waits don't break the run of waits.
    static func waitingSince(_ steps: [JObject]) -> Double? {
        var since: Double?
        for step in steps.reversed() {
            let name = step["action"]?.str ?? ""
            if name == "wait" { since = step["t"]?.double ?? since; continue }
            if name == RepeatGuard.action || step["plan"] != nil || name == "plan" || Actions.notebookActions.contains(name) { continue }
            break
        }
        return since
    }

    /// The round would wait again after `limit` s of waiting.
    static func due(_ acts: [JObject], after steps: [JObject], now: Double) -> Bool {
        guard acts.first(where: { !Actions.notebookActions.contains($0["action"]?.str ?? "") })?["action"]?.str == "wait",
              let since = waitingSince(steps) else { return false }
        return now - since >= limit
    }

    /// The loading line on the screen, if any (a short line: an article that mentions "loading" is not one).
    static func loading(_ lines: [String]) -> String? {
        let words = ["searching", "loading", "please wait", "加载中", "正在加载", "载入中", "正在载入", "搜索中", "正在搜索",
                     "请稍候", "请稍等", "正在处理"]
        return lines.first { line in
            let l = line.lowercased().trimmingCharacters(in: .whitespaces)
            return l.count <= 24 && words.contains { l.contains($0) }
        }
    }

    /// What the person reads, in the goal's language.
    static func reason(app: String?, shown: String, seconds: Double, goal: String) -> String {
        let s = Int(seconds.rounded())
        if goal.unicodeScalars.contains(where: { (0x4E00...0x9FFF).contains($0.value) }) {
            let who = app.map { "「\($0)」" } ?? "这个 App"
            return "\(who)一直停在「\(shown)」，等了 \(s) 秒没有结果，可能是 App 自身卡住了。建议在后台划掉这个 App、重新打开后再试一次。"
        }
        let who = app.map { "\($0)" } ?? "The app"
        return "\(who) stayed on \"\(shown)\" for \(s) s with no result; the app itself seems stuck. "
            + "Close it from the app switcher, open it again and retry."
    }
}

/// Held back this often in a short while: the run is stuck, ask the person rather than try again.
enum StuckGuard {
    static let limit = 3, window = 12

    /// The hold about to happen would be the limit'th.
    static func stuck(_ steps: [JObject]) -> Bool {
        steps.suffix(window).filter { $0["action"]?.str == RepeatGuard.action && !repeatHold($0["reason"]?.str ?? "") }.count >= limit - 1
    }

    /// The repeat guard's own holds: NoProgress and the stall count handle those, as before.
    static func repeatHold(_ reason: String) -> Bool { reason.hasPrefix("Not done: the same ") }

    static let reason = "stuck: the same moves kept being held back (repeated, undone or with no effect)"
}

extension AgentLoop {
    /// The screens the model saw before steps `i` and `j` look the same (pointer aside); unknown counts as the same.
    /// Each pair once, and a pair whose thumbnails already differ is not compared in full: the revisit check compared
    /// the last screen with every earlier one, full size, on the main thread, twice a round; at 61-68% CPU in the
    /// background the app was suspended for 5-85 s at a time and the video froze (2026-11-27).
    func sameShots(_ i: Int, _ j: Int) -> Bool {
        guard let a = shots[i], let b = shots[j] else { return true }
        return shotCache.same(a, b) { !Vision.changed(a, b, ignore: [pointerAt]) }
    }

    /// FirstLookDone: the screen, let settle, differs from the look a reply was made on. Can't tell (no live screen,
    /// a frame that does not decode): no, the done stands.
    func changedSinceLook(_ shot: Data?) async -> Bool {
        guard let shot, Vision.image(shot) != nil, let screen, screen.live else { return false }
        _ = await screen.settled(quiet: 0.5, least: 1.0, most: 3)
        guard let now = screen.frame, Vision.image(now) != nil else { return false }
        return Vision.changed(shot, now, ignore: [pointerAt])
    }

    /// LoadingGuard: the reason to stop when the round would wait again on a screen still loading after the limit.
    func loadingStuck(_ acts: [JObject]) async -> String? {
        guard LoadingGuard.due(acts, after: steps, now: now()), let since = LoadingGuard.waitingSince(steps),
              let jpeg = screen?.frame, let image = Vision.image(jpeg),
              let shown = LoadingGuard.loading(await UITreeOCR.lines(image, fast: true).map(\.text)) else { return nil }
        let app = steps.last { $0["action"]?.str == "open" }?["app"]?.str
        DebugLog.write(String(format: "loading guard: still \"%@\" after %.0f s of waits; stopping", shown, now() - since))
        return LoadingGuard.reason(app: app, shown: shown, seconds: now() - since, goal: task)
    }

    /// The round's actions (nextActions), asked for once more when they start with a repeat of a gesture that just
    /// changed nothing. Not after a round a pause dropped (the flag is taken here): the person may have changed the
    /// screen meanwhile.
    func decide() async throws -> [Planned] {
        let afterPause = roundDroppedByPause
        roundDroppedByPause = false
        let acts = try await nextActions()
        guard !afterPause else { return acts }
        if let stuck = await loadingStuck(acts.map(\.act)) {
            return [Planned(act: ["action": .str("fail"), "reason": .str(stuck)], shot: acts[0].shot)]
        }
        let reason: String
        var onDone = false  // a done guard holds the round's done (HeldDone)
        if let held = RepeatGuard.repeated(acts.map(\.act), after: steps) {
            let name = held["action"]?.str ?? ""
            DebugLog.write("repeat guard: the same \(name) again right after it changed nothing; asking once more")
            reason = RepeatGuard.reason(name)
        } else if ThirdTapGuard.repeated(acts.map(\.act), progress: progress) != nil {
            DebugLog.write("third tap guard: the same tap a third time on a much unchanged screen; asking once more")
            reason = ThirdTapGuard.reason
        } else if SameTapGuard.repeated(acts.map(\.act), after: steps) != nil {
            DebugLog.write("same tap guard: the same tap a seventh time in a row while the screen changes; asking once more")
            reason = SameTapGuard.reason
        } else if CommitGuard.repeated(acts.map(\.act), after: steps) != nil {
            DebugLog.write("commit guard: a tap on the confirmed step's spot again; asking once more")
            reason = CommitGuard.reason
        } else if LoopGuard.repeated(acts.map(\.act), after: steps, sameScreen: sameShots) != nil {
            DebugLog.write("loop guard: back and forth between two moves; asking once more")
            reason = LoopGuard.reason
        } else if PingPongGuard.repeated(acts.map(\.act), after: steps) != nil {
            if PingPongGuard.again(steps, acts.map(\.act)) {
                DebugLog.write("ping-pong guard: the same two taps again after a hold; asking for help")
                return [Planned(act: ["action": .str("fail"), "reason": .str(PingPongGuard.stuck)], shot: acts[0].shot)]
            }
            DebugLog.write("ping-pong guard: the same two taps in turn \(PingPongGuard.cycles) times; asking once more")
            reason = PingPongGuard.reason
        } else if ScrollGuard.repeated(acts.map(\.act), after: steps, goal: task) != nil {
            DebugLog.write("scroll guard: \(ScrollGuard.limit(task)) scrolls in a row with nothing read or tapped; asking once more")
            reason = ScrollGuard.reason
        } else if HomeSwipeGuard.repeated(acts.map(\.act), after: steps, startsOnHome: homeAtStart, goal: task) != nil {
            DebugLog.write("home swipe guard: a swipe on the Home Screen; asking once more")
            reason = HomeSwipeGuard.reason
        } else if let held = RetypeGuard.repeated(acts.map(\.act), after: steps) {
            DebugLog.write("retype guard: the same text again after it was committed; asking once more")
            reason = RetypeGuard.reason(held["text"]?.str ?? "")
        } else if TypedGuard.repeated(acts.map(\.act), after: steps) != nil {
            DebugLog.write("typed guard: a send right after a type that stopped part way; asking once more")
            reason = TypedGuard.reason(steps.last { $0["action"]?.str == "type" }?["typed"]?.str ?? "")
        } else if !acts[0].speculative, FirstLookDone.due(acts.map(\.act), after: steps), await changedSinceLook(acts[0].shot) {
            DebugLog.write("first look done: done before any move, and the screen changed since that look; asking once more")
            reason = FirstLookDone.reason
            onDone = true
        } else if DoneGuard.premature(acts.map(\.act), after: steps, earlierRuns: !chatContext.isEmpty || resultName != nil) {
            DebugLog.write("done guard: done before any move changed the screen; asking once more")
            reason = DoneGuard.reason
            onDone = true
        } else if EmptyResultGuard.premature(acts.map(\.act), after: steps) {
            DebugLog.write("empty result guard: 'nothing found' right after typing a search; asking once more")
            reason = EmptyResultGuard.reason
            onDone = true
        } else if DeliberationGuard.rambling(acts.map(\.act), after: steps) {
            DebugLog.write("deliberation guard: a done that thinks aloud; asking for the answer alone")
            reason = DeliberationGuard.reason
            onDone = true
        } else if let audit = await recordAudit(acts.map(\.act)) {
            reason = audit
            onDone = true
        } else {
            return acts
        }
        let heldDone = onDone ? HeldDone.answer(acts.map(\.act)) : nil
        if !StuckGuard.repeatHold(reason), StuckGuard.stuck(steps) {  // the third hold in a short while: another ask won't help
            if heldDone != nil {  // 2026-12-09: asking for help here would lose the answer; the done goes through
                DebugLog.write("stuck guard: \(StuckGuard.limit) holds in \(StuckGuard.window) steps; the done goes through")
                return acts
            }
            DebugLog.write("stuck guard: \(StuckGuard.limit) holds in \(StuckGuard.window) steps; asking for help")
            return [Planned(act: ["action": .str("fail"), "reason": .str(StuckGuard.reason)], shot: acts[0].shot)]
        }
        var row: JObject = ["action": .str(RepeatGuard.action), "reason": .str(reason)]
        if acts[0].act["jev"] != nil { row["jev"] = .bool(true) }
        if let heldDone { row[HeldDone.field] = .str(heldDone) }
        record(acts[0].shot, row)
        // the user's model answers this one (on both lines): Jev reads the same plan and would offer the same step
        // A held done is asked again of the actor that gave it, with its answer in the prompt (HeldDone.hint): the
        // guards' reasons ask for the same done again, and the planner, asked instead, went on acting, 4-28 s later
        // (2026-12-09). A held gesture still goes to the planner (free line).
        if heldDone == nil { checkpoints.asked = "repeat" }
        let hold = JevGate.hold
        JevGate.hold = true
        defer { JevGate.hold = hold }
        var again = try await nextActions()
        var thought = (acts[0].act["think_s"]?.double ?? 0) + (again[0].act["think_s"]?.double ?? 0)
        if StuckGuard.repeatHold(reason), let held = RepeatGuard.first(acts.map(\.act)),
           let next = RepeatGuard.first(again.map(\.act)), NoProgress.same([next], [held]) {
            let name = next["action"]?.str ?? ""
            DebugLog.write("repeat guard: the same \(name) again after the hold; asking for another kind of action")
            var insist: JObject = ["action": .str(RepeatGuard.action), "reason": .str(RepeatGuard.insist(name))]
            if again[0].act["jev"] != nil { insist["jev"] = .bool(true) }
            record(again[0].shot, insist)
            checkpoints.asked = "repeat"
            again = try await nextActions()
            thought += again[0].act["think_s"]?.double ?? 0
        }
        again[0].act["think_s"] = .num((thought * 100).rounded() / 100)  // the round's thinking: every call
        return again
    }
}

/// sameShots' memory: a small gray thumbnail per screenshot and the answer per pair, keyed by the bytes themselves
/// (a new run's step 3 is another screenshot, so another key).
final class ShotCache {
    private var thumbs: [Int: Vision.Gray] = [:]
    private var answers: [Pair: Bool] = [:]
    private struct Pair: Hashable { let a: Int, b: Int }

    func same(_ a: Data, _ b: Data, full: () -> Bool) -> Bool {
        let key = Pair(a: a.hashValue, b: b.hashValue)
        if let known = answers[key] { return known }
        if answers.count > 4000 { answers = [:]; thumbs = [:] }  // memory only; recomputed if needed
        let answer: Bool
        if let ta = thumb(a), let tb = thumb(b), !Vision.similar(ta, tb) {
            answer = false  // far apart even as thumbnails: not the same screen
        } else {
            answer = full()
        }
        answers[key] = answer
        return answer
    }

    private func thumb(_ jpeg: Data) -> Vision.Gray? {
        let key = jpeg.hashValue
        if let t = thumbs[key] { return t }
        guard let t = Vision.thumb(jpeg) else { return nil }
        thumbs[key] = t
        return t
    }
}
