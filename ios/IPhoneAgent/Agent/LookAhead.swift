import Foundation

/// The shrunk model image (and, when the on-device tree is on, the tree) for a frame, built off the main thread
/// while the step is still deciding whether the screen changed. Reused only when the next look sends that frame.
/// 2026-11-18 (Meituan run): the tree took 5.1 s (p50) and held every look. A new frame never stopped the read of
/// the one before (up to four ran at once), and 14 of 21 looks sent a newer frame than the prepared one, so the
/// tree was built again while the look waited. Now: a new frame cancels the old work, a look sends the prepared
/// frame when the screen has not changed since (AgentLoop.ask), and waits for its tree at most `treeWait`.
/// 2026-11-29 (Henry): the tree never holds a look. `treeWait` is 0: a look takes the tree only when it is already
/// built; otherwise it goes at once and the tree keeps building alongside the model call, for the tap checks
/// (`tree(for:within:)`, AgentLoop.lookLines) and the element report.
@MainActor final class FramePrep {
    struct Ready {
        var token: Int
        var image: Data
        var tree: UITree?
        var imageMs: Double
        var treeMs: Double
        var treeLate = false  // not built within treeWait: the look went without it
    }

    /// The longest a look waits for the tree of its frame: 0, none (it took 0.8-2.9 s in real runs, 5 s and more
    /// on old phones). Tests on a slow simulator set AgentLoop.treeWait to wait.
    static let treeWait = 0.0
    /// The longest a tap check waits for the look's tree still being built, before reading the screen itself.
    /// Normal 0.8-2.9 s, an iPhone X up to 7 s.
    static let lateTreeWait = 10.0
    /// A tree still this far behind the model's reply counts as late (the old look wait, 1.2 s, now after the reply).
    static let behind = 1.2
    static let lateLimit = 2  // trees late (or slow) in a row: AgentLoop.treesLate / slowTrees
    /// A tree that took longer than this to build is a slow phone's (an iPhone X: 3.4-7 s; a 13 Pro ~2 s).
    static let slowTree = 3.0
    /// How long the element report waits for a look's tree in the background (it never holds the run).
    static let reportTreeWait = 10.0

    private var imageTask: Task<(Data, Double), Never>?
    private var treeTask: Task<(UITree?, Double), Never>?
    private var token: Int?
    /// The tree of `token` once built (a look with `treeWait` 0 takes it only from here).
    private var built: (token: Int, tree: UITree?, ms: Double)?
    /// The frame being prepared (or prepared): a look may send it instead of a newer copy of the same screen.
    private(set) var frame: Data?

    static func token(for jpeg: Data) -> Int {
        var hasher = Hasher()
        hasher.combine(jpeg.count)
        hasher.combine(jpeg.prefix(64))
        hasher.combine(jpeg.suffix(64))
        return hasher.finalize()
    }

    /// The run ended: nothing waits for the frame in hand any more.
    func stop() {
        imageTask?.cancel()
        treeTask?.cancel()
        (imageTask, treeTask, token, frame, built) = (nil, nil, nil, nil, nil)
    }

    /// The already-built tree of `jpeg` if ready now (0 ms wait), else nil.
    func builtTree(for jpeg: Data) -> UITree? {
        let token = Self.token(for: jpeg)
        guard token == self.token, let built, built.token == token else { return nil }
        return built.tree
    }

    /// Starts preparing `jpeg` unless it is the frame already in hand; a different frame cancels the earlier work.
    func start(_ jpeg: Data, wantTree: Bool) {
        let token = Self.token(for: jpeg)
        if token == self.token, treeTask != nil || !wantTree { return }
        imageTask?.cancel()
        treeTask?.cancel()
        (self.token, frame, built) = (token, jpeg, nil)
        let image = Task.detached(priority: .userInitiated) { () -> (Data, Double) in
            let started = now()
            let data = ModelImage.forModel(jpeg)
            return (data, (now() - started) * 1000)
        }
        imageTask = image
        treeTask = wantTree ? Task.detached(priority: .userInitiated) { [weak self] () -> (UITree?, Double) in
            let (data, _) = await image.value
            guard !Task.isCancelled else { return (nil, 0) }
            let started = now()
            let tree = await UITree.build(jpeg: data)
            let result = (Task.isCancelled ? nil : tree, (now() - started) * 1000)
            await self?.keep(token, result.0, result.1)
            return result
        } : nil
    }

    /// The prepared copy when `jpeg` is the frame that was started, else nil. The tree is waited for `treeWait`
    /// at most; a late one keeps building (a retry on the same frame gets it) until a new frame cancels it.
    func take(_ jpeg: Data, wantTree: Bool, treeWait: Double = FramePrep.treeWait) async -> Ready? {
        let token = Self.token(for: jpeg)
        guard token == self.token, let imageTask else { return nil }
        let (image, imageMs) = await imageTask.value
        var ready = Ready(token: token, image: image, tree: nil, imageMs: imageMs, treeMs: 0)
        guard wantTree, let treeTask else { return ready }
        let waited = now()
        if treeWait <= 0 {
            if let built, built.token == token { (ready.tree, ready.treeMs) = (built.tree, built.ms) } else { ready.treeLate = true }
            return ready
        }
        if let (tree, ms) = await Self.value(of: treeTask, within: treeWait) {
            (ready.tree, ready.treeMs) = (tree, ms)
        } else {
            ready.treeLate = true
            ready.treeMs = (now() - waited) * 1000
        }
        return ready
    }

    /// The tree of `jpeg` that came too late for its look but went on building: by the tap checks (after the model
    /// answered) it is usually there. nil when it is another frame, was never started, or is still not built in `wait`.
    func lateTree(for jpeg: Data, within wait: Double) async -> UITree? {
        guard Self.token(for: jpeg) == token, let treeTask else { return nil }
        return await Self.value(of: treeTask, within: wait)?.0
    }

    private func keep(_ token: Int, _ tree: UITree?, _ ms: Double) {
        if token == self.token { built = (token, tree, ms) }
    }

    /// The tree of `jpeg` when it is the frame being prepared: built, or waited for at most `seconds`; nil otherwise.
    func tree(for jpeg: Data, within seconds: Double) async -> UITree? {
        let token = Self.token(for: jpeg)
        guard token == self.token else { return nil }
        if let built, built.token == token { return built.tree }
        guard let treeTask else { return nil }
        return await Self.value(of: treeTask, within: seconds)?.0
    }

    /// `task`'s value, or nil when it is not there within `seconds` (the task itself goes on).
    nonisolated static func value<T: Sendable>(of task: Task<T, Never>, within seconds: Double) async -> T? {
        let once = Vision.Once()
        return await withCheckedContinuation { (done: CheckedContinuation<T?, Never>) in
            Task.detached { let value = await task.value; if once.take() { done.resume(returning: value) } }
            Task.detached {
                try? await Task.sleep(nanoseconds: UInt64(seconds * 1e9))
                if once.take() { done.resume(returning: nil) }
            }
        }
    }
}

extension AgentLoop {
    struct PendingLook {
        var prompt: String
        var task: Task<(String, Double, Data?), Error>
    }

    /// The actor's user prompt, without taking queued steering. Speculative and the real look must match.
    func actorUserPrompt() -> String {
        let hidden: Set<String> = ["t", "plan", "plan_zh", "think_s", "act_s", "shot", "thought", "thought_zh", "changed",
                                   "replay", "jev", "planner", "landed", "opened", "typed", "again", "slide", "demo", "sure", "cached",
                                   "timing", "repaired", "stale", "recorded", "still", "noframe", HeldDone.field]
        let history = steps.suffix(8).filter {
            $0["plan"] == nil && $0["action"]?.str != Self.steerAction && $0["action"]?.str != Self.checkpointAction
        }.map { s -> String in
            String(PyJSON.dumps(s.without(hidden)).prefix(300)) + Self.effect(s)
        }.joined(separator: "\n")
        let older = steps.dropLast(8).filter { $0["action"]?.str == "confirmed" }.suffix(3)  // the user's yes stays in view
        let pinned = older.isEmpty ? "" : "\n\nThe user confirmed earlier (still holds):\n"
            + older.map { "- " + ($0["reason"]?.str ?? "") }.joined(separator: "\n")
        let collected = (notebook.isEmpty ? "" : "\n\n" + notebook.summary())  // looked-up text and files show without notes too
            + (lookedUp.isEmpty ? "" : "\n\nLooked up:\n" + lookedUp.suffix(3).joined(separator: "\n\n"))
            + (fileView.map { "\n\nYour files:\n" + $0 } ?? "")
            + (autoResult.map { "\n\n" + Collect.saved($0.path, items: notebook.items.count) + "." } ?? "")  // not cut like a history line
        let guide = guided.map { "\n\nGuide for \($0.names.joined(separator: " / ")):\n" + ($0.text ?? "") }.joined()
        let sound = heard?() ?? ""
        return "Goal: \(task)\(steeredSection)\(guide)\n\nPlan:\n\(plan.isEmpty ? "(none yet: write one)" : plan)\n\nRecent actions:\n"
            + (history.isEmpty ? "(none)" : history) + pinned + collected + (sound.isEmpty ? "" : "\n\n" + sound)
            // no frame after the last action (an iPad's held frames, or a stalled stream: confirmStill)
            // a black screen the user chose to go on over: not a stall, so no "prefer wait" (ProtectedScreen)
            + (protectedAsked ? ProtectedScreen.note
               : steps.last?["stale"] == .bool(true) || steps.last?["noframe"] == .bool(true) ? Self.staleNote : "")
            + (handedBack ? HandBack.note(saved: savedInRunFolder()) : "")
            + recordHint
            + StillRepeat.hint(steps)
            + HeldDone.hint(steps)  // the held done's answer, in full (a history line is cut at 300)
            + "\n\n" + Self.replyFormat
    }

    /// RECORD is on and no each ran lately: say next to the reply that a list goes through each (2026-11-19: a resumed
    /// run opened orders one tap at a time; the rule alone, 14k characters up, was not followed).
    var recordHint: String {
        guard reader != nil, !recordFields.isEmpty else { return "" }
        if let old = recorder.beforeStart {
            return "\n\nThe reader saw \"\(old.prefix(80))\", older than the goal's dates" + NoteCheck.pastStart + "."
                + (steps.suffix(8).contains(where: { $0["action"]?.str == "each" }) ? "" : Self.eachLine)
        }
        guard !steps.suffix(8).contains(where: { $0["action"]?.str == "each" }) else { return "" }
        return Self.eachLine
    }

    static let eachLine = "\n\nRECORD is on: on a list of items, give each \"ANCHOR\" [open \"X\"] as the only DO line "
        + "(no read \"WHAT\"), not one tap per item; the reader copies the RECORD facts off every item it opens."

    /// The prompt's last line: the reply format, next to where the reply starts (the system prompt's is 14k characters
    /// away; 2026-11-17: 16% of replies were JSON, tool calls or a description of the screen).
    static let replyFormat = "Next action? Reply with THINK: (PLAN: only when it changes) and DO: lines, nothing else."

    /// Shorter quiet window before a speculative look. Initial estimates, under the normal settle.
    static let earlyQuiet = 0.25, earlyLeast = 0.15

    var canSpeculate: Bool { speculateBlocker == nil }

    /// Why no look-ahead starts this round (nil: it may). Logged per round: 2026-11-29, 34 of 612 rounds used one and
    /// the log did not say why the other 474 never tried.
    var speculateBlocker: String? {
        if !speculate { return "off in Settings" }
        if inventory.needed { return "inventory" }
        if FrameMode.current == .snap { return "snap frames" }
        if StepWaits.moving { return "screen moving" }
        if roundDroppedByPause { return "paused" }
        if JevGate.hold { return "model looks next" }
        if !steering.isEmpty { return "steering" }
        if connectionChanged(since: acceptedLookLinks) { return "connection changed" }
        if checkpointReason != nil { return "checkpoint" }
        return nil
    }

    /// Whether a look-ahead started now, from the early frame, would stand. 2026-11-27: 201 of the day's Hy calls
    /// (16%, 19% on an iPhone 8 Plus) were look-aheads thrown away and sent again: the screen was still moving at the
    /// early settle and moved on in the rest of the wait ("screen moved"), or no frame from after the action had come
    /// yet, so the early verdict was a guess the later one replaced ("prompt changed"; confirmStill's `noframe`).
    /// Either way the early prompt is superseded: skip it, and the round looks once after the full settle, as it does
    /// when a tap needs landing. A screen that stood still with a frame from after the action keeps its look-ahead.
    func lookAheadStands(stood: Bool) -> Bool {
        guard stood else {
            DebugLog.write("look-ahead skipped: the screen was still moving at the early settle")
            return false
        }
        guard frameSince(lastActed) else { return false }  // awaitFrameSinceAction logged it
        return true
    }

    /// Waits up to `most` s for a frame captured after the last action. 2026-11-29: 27 look-aheads were skipped for
    /// want of one, at ~4 fps the next frame is usually a few hundred ms away.
    func awaitFrameSinceAction(most: Double = 0.5) async -> Bool {
        let started = now()
        while !frameSince(lastActed) {
            if now() - started >= most || Task.isCancelled {
                DebugLog.write("look-ahead skipped: no frame from after the action yet")
                return false
            }
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        return true
    }

    func prepareFrame(_ jpeg: Data?) {
        guard let jpeg else { return }
        framePrep.start(jpeg, wantTree: wantsTree)
    }

    func startSpeculative() {
        guard let actor, pendingLook == nil else { return }
        let prompt = actorUserPrompt()
        let task = Task { @MainActor in try await self.ask("actor", actor, self.actorPrompt, prompt) }
        pendingLook = PendingLook(prompt: prompt, task: task)
    }

    func cancelSpeculative(_ reason: String) {
        guard let pending = pendingLook else { return }
        pending.task.cancel()
        pendingLook = nil
        #if HANDSY_STORE
        HandsyActPredictCoordinator.shared.discardPendingSpeculative()
        #endif
        specCancelled = true
        trace?.write(kind: "llm_cancelled", ["reason": .str(reason)])
        DebugLog.write("speculative look cancelled: \(reason)")
    }

    /// The in-flight look when the prompt is still the one it was built from and the screen has not moved.
    func takeSpeculative(_ prompt: String) async throws -> [Planned]? {
        guard let pending = pendingLook else { return nil }
        pendingLook = nil
        guard pending.prompt == prompt else {
            pending.task.cancel()
            #if HANDSY_STORE
            HandsyActPredictCoordinator.shared.discardPendingSpeculative()
            #endif
            specCancelled = true
            trace?.write(kind: "llm_cancelled", ["reason": .str("prompt changed")])
            return nil
        }
        var text: String, seconds: Double, frame: Data?
        do { (text, seconds, frame) = try await pending.task.value }
        catch {
            if !(error is CancellationError) { DebugLog.write("speculative look dropped: \(error.localizedDescription)") }
            return nil
        }
        var acts: [JObject]
        do { acts = try Actions.parseActions(text) } catch { return nil }
        guard !acts.isEmpty else { return nil }
        let pointer = pointerAt
        if let frame, let nowFrame = screen?.frame, frame != nowFrame,
           await Vision.off({ Vision.changed(frame, nowFrame, ignore: [pointer])
                              && !Vision.isMicroOscillation(frame, nowFrame, ignore: [pointer]) }) {
            // A done sends nothing, so a screen that moved after the look cannot make it miss. Dropped, it was asked
            // again and came back done every time on the test phone: the
            // run sat at its end and a person who saw the goal done stopped it first. Taken now (Actions.onlyDone).
            guard Actions.onlyDone(acts) else {
                specCancelled = true
                trace?.write(kind: "llm_cancelled", ["reason": .str("screen moved")])
                return nil
            }
            DebugLog.write("speculative look: its done is taken though the screen moved after it (a done sends nothing)")
            trace?.write(kind: "spec_done_kept", ["reason": .str("screen moved")])
        }
        // a tap whose only change was beside its target can be the pointer's hover highlight, the press not taken:
        // a run ended "done" reading the screen from before it (Calculator's "=", 2026-12-07, harness on the test
        // phone). The look after the full settle and the tap's landing check decides instead; only this case waits.
        if specAfterNearChange, acts.contains(where: { $0["action"]?.str == "done" }) {
            specCancelled = true
            trace?.write(kind: "llm_cancelled", ["reason": .str("done after a change beside the tap")])
            DebugLog.write("speculative look dropped: done right after a tap that changed only beside its target")
            return nil
        }
        if !inPart, let checked = try await confirmDone(acts, prompt),
           let theirs = try? Actions.parseActions(checked.0) {
            (text, seconds, frame, acts) = (checked.0, seconds + checked.1, checked.2 ?? frame, theirs)
            guard !acts.isEmpty else { return nil }
        }
        if let new = Actions.planBlock(text), new != plan {
            plan = new
            record(frame, ["action": .str("plan"), "plan": .str(new), "plan_zh": .str(new)])
        }
        acts[0]["think_s"] = .num(seconds)
        if lastServed == "handsy-jev" { acts[0]["jev"] = .bool(true) }
        specUsed = true
        DebugLog.write("speculative look used")
        var planned = acts.map { Planned(act: $0, shot: frame, speculative: true) }
        #if HANDSY_STORE
        planned = HandsyProRuntime.shared.enrichPlanned(planned)
        #endif
        return planned
    }
}
