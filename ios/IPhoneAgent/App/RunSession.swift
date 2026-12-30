import AVFoundation
import Combine
import Foundation
import UIKit

/// Working mode: Start → the character takes off → the phone goes to the Home Screen and the agent runs, with
/// the Live Activity as its UI, a low-fps video of the mirror stream, "needs your help" pauses, notifications,
/// and the review editor at the end.
extension AppModel {

    var moveCount: Int { agent.steps.filter { !StepText.notMoves.contains($0["action"]?.str ?? "") }.count }
    var runID: String { traces.dir?.lastPathComponent ?? "" }

    /// Start a task (or a saved intent: its checklist goes to the actor as hints).
    /// plan: steps agreed in the chat (IntentDraft.plan); the run starts from them instead of planning.
    /// words: the user's own words when the task is not (a chat's card, written by the chat's model); nil = the task is.
    func run(_ task: String, intent: SavedTask? = nil, unattended: Bool = false, plan: String? = nil, words: String? = nil) async {
        guard !startingAgent, !agent.running, !recorder.busy else {
            return say("run not started: " + (startingAgent ? "the last start is still going" : agent.running ? "a run is going" : "recording"))
        }
        if intent?.builtin == "diagnostics" { return await sendDiagnostics() }
        // an intent's own blanks still in the words (Siri, a widget): who and what are the user's to fill in first. Only
        // the intent's: any [words] is a blank now, and a typed task, or a filled-in value, may have brackets of its own
        if let intent, intent.blanks.contains(where: task.contains) {
            notice = String(localized: "Edit the parts in [brackets] first, such as who to text or call.")
            return
        }
        if Calls.isCall(task, kind: intent?.kind), CallGuide.shared.holds(task, intent: intent) { return }  // a call: the setup guide first, until Don't Show Again
        currentIntent = intent
        launchUnattended = unattended
        var task = task, resume = false
        if ChatContext.isContinue(task), let last = threads.current.turns.last {  // "continue": the last task, from where it stopped
            task = last.ask
            resume = canResume && agent.task == task  // its plan and steps are still here: go on from its screen
        }
        lastTask = task
        if !resume { agent.userWords = words }  // a resumed run keeps its own
        agent.chatContext = ChatContext.render(threads.current.turns)
        agent.hints = intent?.checklist ?? []
        // A template (FillBlanksSheet) runs with this run's words each time: no saved plan or recorded steps of an
        // earlier filling (they would text the last person again), and nothing learned from it (learnIntent below)
        let template = intent?.unfilled == true
        agent.cachedPlan = resume || template || intent?.reusesPlan == false ? nil  // PlanCache (Reuse Plan off: afresh)
            : intent.flatMap { planCache.reload(); return planCache.entry(for: $0)?.plan }
        // the chat's agreed steps, unless the intent plans afresh each time (Reuse Plan off) or is a template
        // They were written before anyone saw the screen, so they are a sketch: the planner checks them on the first
        // round, as it makes the plan of a run typed without the chat. An intent's kept plan from a run that worked
        // still skips that round. (2026-12-07: a chat's steps ran as a kept plan, the planner never looked, and the
        // actor tapped a tab that was already open and gave up.)
        agent.planSketch = false
        if let plan, !plan.isEmpty, !resume, !template, intent?.reusesPlan != false {
            let proven = intent.flatMap { planCache.entry(for: $0) }.map { !$0.run.isEmpty && $0.plan == plan } ?? false
            agent.cachedPlan = plan
            agent.planSketch = !proven
        } else if let intent, let entry = planCache.entry(for: intent), entry.run.isEmpty, agent.cachedPlan != nil {
            agent.planSketch = true  // bookmarked from a chat card and not run yet
        }
        agent.replay = template ? Replay() : intent.map(Replay.init(intent:)) ?? Replay()
        pointer.overlayStays = Calls.isCall(task, kind: intent?.kind)
        if agent.replay.steps.isEmpty, Calls.isCall(task, kind: intent?.kind) {  // a call: the fast scripted way (Calls.script)
            agent.replay = Replay(steps: Calls.script(task).compactMap { s in s.object.map { Replay.Step(action: $0, sure: true, frame: nil) } })
            DebugLog.write("call: scripted (\(agent.replay.steps.count) steps)")
        }
        if !agent.replay.steps.isEmpty { DebugLog.write("replay: \(agent.replay.steps.count) recorded steps") }
        await startAgent(task, resume: resume)
    }

    /// Own the startup task for every entry point, including shortcuts and consent/recovery retries.
    /// resume: the stopped run goes on (see RunResume.swift).
    func startAgent(_ task: String, resume: Bool = false) async {
        guard !startingAgent, !agent.running else { return }
        startingAgent = true
        stopBy = nil
        handoffStop = AsyncStream<Void>.makeStream()
        runUsage = ModelUsage()  // a failed start counts its keyboard check too
        tab = .agent
        startupBoardIssue = false
        lastRunDoing = nil
        startupDeadline = now() + Recovery.limit
        homeHint = String(localized: "Preparing the run…")
        RunMarker.set("startup")
        defer {
            if !agent.running { RunMarker.clear() }
            startingAgent = false
            departing = false
            homeHint = nil
            startupTask = nil
            if !agent.running {
                recovering = nil
                notifier.clearLinkAsks()
            }
        }
        let job = Task {
            let tappedAt = now()  // the start's phases (StepReport.phase) count from here
            await screenCleanup?.value  // the last run's capture has stopped: a new one may ask for sharing
            var usedInput = false
            await prepareAgent(task, resume: resume, tappedAt: tappedAt, usedInput: &usedInput)
            // Startup can exit after calibration but before opening a trace for this run.
            if usedInput { await returnInput(checkKeyboard: false, traceStarted: false) }
        }
        startupTask = job
        await withTaskCancellationHandler(operation: { await job.value }, onCancel: { job.cancel() })
    }

    /// Start couldn't go ahead: log it and say so over Home (the Start button shakes). `fix`: the setup page that
    /// fixes it, opened by a tap on the note. `reason`: the coarse kind for usage stats (run_blocked, FirstRun).
    private func blocked(_ text: String, fix: SetupPage? = nil, reason: String? = nil) {
        if let reason {
            Analytics.capture("run_blocked", ["reason": reason])
            FirstRun.stopped(.runBlocked, reason)
        }
        say(text)
        Haptics.failure()
        toast = Toast(text: text, fix: fix)
        healthCheck.afterTrouble("start held back")
    }

    private func prepareAgent(_ task: String, resume: Bool, tappedAt: Double, usedInput: inout Bool) async {
        if MockMode.on {
            // Demo data sends nothing, but a run still asks first when a model is set up: the demo shows the
            // same consent a real run opens.
            let pending = settings.pendingConsent
            if settings.isConfigured, pending.model || pending.jev { aiConsentRun = task; return }
            return mockRun(task)
        }
        guard !Task.isCancelled else { return }
        guard settings.isConfigured else {
            blocked(String(localized: "No model is set up yet. Choose one and test the connection."), fix: .brain,
                    reason: "model_not_set")
            return
        }
        runModelRevision = settings.configurationRevision
        let pending = settings.pendingConsent
        guard !pending.model, !pending.jev else {
            Analytics.capture("run_blocked", ["reason": "ai_consent"])
            FirstRun.stopped(.runBlocked, "ai_consent")
            aiConsentRun = task
            return
        }
        // The board has power but no USB host (a charger, a power bank, a hub): nothing it sends reaches this
        // iPhone. Say so now, not after the leave-app gestures fail.
        if board.connected, board.status?.needsUSBHost == true {
            try? await board.refreshStatus()  // the last status may be older than the plug
            if board.connected, board.status?.needsUSBHost == true {
                blocked(String(localized: "The board has power, but it isn't plugged into this iPhone. Plug it into this iPhone's USB-C port and try again."),
                        fix: .connect, reason: "usb_off")
                return
            }
        }
        if board.connected && board.status?.inputState == nil {
            blocked(String(localized: "The board's mouse isn't ready yet. Open the pointer setup to see what is missing."),
                    fix: .act, reason: "mouse_not_ready")
            return
        }
        if board.status?.needsWirelessPointer == true {
            blocked(String(localized: "Pair the Bluetooth pointer on this iPhone in AssistiveTouch settings."), fix: .act,
                    reason: "wireless_pointer")
            return
        }
        // No Start block on UIAccessibility.isAssistiveTouchRunning: on the 13 Pro (iOS 27) it says false with
        // AssistiveTouch on and its button on screen, even after a relaunch (2026-11-29). Only the pointer's own
        // evidence may only inform; nothing on its own holds a run back.
        // Screen Recording: the system asks to share the screen now, while the app is in front (it cannot later).
        // Whatever ends the start without a running agent stops the sharing again.
        defer { if onDeviceCapture && !agent.running { finishScreen() } }
        if onDeviceCapture {
            do {
                try await prepareLocalCapture()
                FirstRun.reached(.screenShared)
                startupDeadline = now() + Recovery.limit
            } catch {
                if !(error is CancellationError) { blocked(error.localizedDescription, reason: "screen_capture") }
                return
            }
        }
        await loadOwedPace()
        usedInput = calibrator.busy || (!pointer.calibrated && calibrator.boardReady)
        let calibrating = now()
        guard await calibrator.ensureCalibrated() else {
            blocked(String(localized: "The pointer isn't calibrated yet. Open the pointer setup and tap Calibrate."), fix: .act,
                    reason: "not_calibrated")
            return
        }
        let calibrated = now() - calibrating
        guard !Task.isCancelled else { return }
        // No pointer look at Start (2026-11-29, 13 Pro): with the pointer plainly on screen next to Start, two
        // looks found nothing, said "unseen" and held the run, and the look cost 3.4 s. Home looks on its own
        // (PointerHelp); during a run TouchCheck still stops when taps change nothing.
        do {
            if settings.provider == .handsyTrial { try await Trial.shared.precheck() }  // free line: open? (lease later)
            let actor = try await settings.client("actor")
            let jev = settings.jevActor(around: actor)  // Jev on, asked from the app
            jev?.onNotice = { [weak self] in self?.tell($0) }
            // fetched now, not inside the first step; beside the rest of the start (leaving the app takes seconds), not before it
            if jev != nil, !JevConfig.ownActive { Task { _ = try? await Trial.shared.jevTicket() } }
            agent.actor = jev ?? actor
            agent.planner = try await settings.client("planner")
            agent.checkpointModel = try await settings.checkpointClient()
            let reader = try? await settings.client("reader")  // RECORD fields read in the background
            reader?.retriesBusy = false
            agent.reader = reader
            // the connections the first calls go over, opened now: the start's seconds hide TCP + TLS (NetPool)
            actor.warm()
            (agent.planner as? LLMClient)?.warm()
            jev?.jev.warm()
            #if HANDSY_STORE
            HandsyActPredictCoordinator.shared.resetForNewRun()
            if settings.provider == .handsyTrial { HandsyActPredictClient.shared.warm() }
            #endif
            agent.screenTree = settings.provider == .handsyTrial || jev != nil  // the tree also helps the model
            agent.serverTree = jev == nil && Settings.serverTree(settings.provider)
            agent.compactTree = settings.provider == .handsyTrial && TreeSource.current == .device  // Debug only
            if settings.provider == .handsyTrial { DebugLog.write("tree source: \(agent.serverTree ? "server" : "device")") }
        } catch is CancellationError {
            return  // Cancel while waiting for the free line
        } catch {
            say("LLM: \(error.localizedDescription)")
            if (error as? TrialError)?.ownText == true { blocked(error.localizedDescription, reason: "model_client") }
            else if settings.provider == .handsyTrial { blocked(TrialError.busy.localizedDescription, reason: "model_client") }  // the line's side
            else { blocked(error.localizedDescription, fix: .brain, reason: "model_client") }  // the endpoint or key
            return
        }
        guard !Task.isCancelled else { return }
        // free line: the lease from now on, beside the stream, leaving the app and the first frame (Henry 2026-11-27:
        // a start that fails on the way costs a free run, given back at once below; Trial.precheck)
        let lease = StartupLease(claim: settings.provider == .handsyTrial
            ? { onWait in try await Trial.shared.begin(wait: Recovery.limit) { onWait() } } : nil)
        // Start is tapped in this app, so: Live Activity, go Home, let the screen settle, THEN the first
        // frame for the planner. Each sub-step is timed in the log.
        let t0 = now()
        StepReport.shared.runStarted(at: t0)
        func mark(_ what: String) { DebugLog.write(String(format: "start: %@ (+%.0f ms)", what, (now() - t0) * 1000)) }
        // Where the start's time went, sent with the run's first request (StepReport.take): each phase from the last.
        var phaseFrom = t0
        func phase(_ key: String) { StepReport.shared.phase(key, seconds: now() - phaseFrom); phaseFrom = now() }
        StepReport.shared.phase("prep", seconds: t0 - tappedAt)  // consent, board checks, calibration, line check, clients
        StepReport.shared.phase("cal", seconds: calibrated)  // of prep
        // the run folder exists from here: a failed start keeps its log and video. A resumed run goes on in its own.
        if !(resume && traces.dir != nil) { traces.start(task: task, intent: currentIntent) }
        if !resume { videoHealth = VideoHealth(metrics) }
        Analytics.capture("run_started", settings.analyticsModel.merging(
            ["from_intent": currentIntent != nil, "frame_mode": FrameMode.current == .snap ? "snap" : "stream",
             "plan_cached": agent.cachedPlan != nil]) { $1 }.merging(BoardStatus.analytics(board.status)) { $1 })
        FirstRun.reached(.runStarted)
        startVideo()
        FrameMode.fallback = nil  // each run starts in the chosen mode
        // Henry 2026-11-13: asked from the island, Siri or the quick sheet while another app is in front: the run
        // works on that screen, and with no decoded stream in hand it snaps (the decoder can't start in the background).
        let startedAway = appIsBackgrounded && !resume
        if !onDeviceCapture && startedAway && !(feed.live && !feed.broken) { FrameMode.fallback = .snap }
        let snapMode = !onDeviceCapture && FrameMode.current == .snap
        live.start(task: task, runID: runID, limit: agent.stepLimit(for: task))
        progressNote(String(localized: "Starting…"), first: true)
        mark("Live Activity requested")
        var step = StartupFailure.Step.stream  // where a failed start stopped (run_ended)
        do {
            // Ready the screen while still in front: iOS cannot start the video decoder in the background.
            if onDeviceCapture {
                mark("on-device capture ready")
            } else if snapMode {
                if feed.streamOn { try await startupBoardCommand { try await feed.stream(false) } }
                mark("snap-per-step mode (stream off)")
            } else {
                try await startupBoardCommand { try await feed.stream(true) }  // reconnect before resuming startup
                mark("stream on")
                // Leave only with a decoded screen in hand: right after mirroring starts the stream needs a
                // moment (pre-warm took ~2 s in the 2026-10-19 log); without it the run waits for a snap.
                let readyBy = now() + 10
                while (prewarmJob != nil || !feed.live || feed.broken) && now() < readyBy {
                    try await Task.sleep(nanoseconds: 200_000_000)
                }
                if feed.live && !feed.broken {
                    mark("screen ready")
                } else {
                    // Leaving without a decoded screen got going in 16 of 228 starts (user diagnostics 11-01..29): iOS
                    // cannot start the decoder in the background, so the run waited minutes and failed there. Stay in
                    // front: snap once, then ask for Screen Mirroring here, where the decoder can still start.
                    mark("no screen after 10 s; snapping in front")
                    _ = try? await feed.currentFrame(maxAge: 2, wait: 3)
                    try await waitForScreenInFront()
                    mark("screen ready after the snap")
                }
            }
            phase("screen")
            try Task.checkCancellation()
            usedInput = true
            step = .homeBar
            // started here, a task naming one app with a known scheme: straight into it (AppNames.schemes)
            let schemeApp = (resume ? agent.currentApp : startedAway ? nil : AppNames.only(in: task)).flatMap { AppNames.schemeURLs($0).isEmpty ? nil : $0 }  // resume: back into the run's app
            // resuming waits for the user to switch back: a pointer parked on the home bar only invites a stray stroke
            // there (2026-11-12). Started away: the task's screen is already in front, nothing to leave.
            if !resume && schemeApp == nil && !startedAway {
                try? await pointer.aimHomeBar()  // the flick then starts with "See you later!"
                mark("pointer on the home bar")
            }
            backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "agent") { [weak self] in
                self?.say("iOS is ending background time; BLE status keeps the run going")
                self?.endBackgroundTask()
            }
            departing = true  // "See you later!" and the flick together
            homeHint = nil
            live.show(.leavingApp, mood: .acting)
            let requestedAt = appIsBackgrounded && backgroundEnteredAt > 0 ? backgroundEnteredAt : now()
            let frameBoundary = StartupFrameBoundary(requestedAt: requestedAt)
            step = .leaveApp
            var openedAtStart: String?
            if !resume || agent.guides.isEmpty { AppGuides.shared.prefetch() }  // answered while the app opens and the first frame comes
            if let schemeApp, await openByScheme(schemeApp) {
                openedAtStart = schemeApp
                mark("opened \(schemeApp) by scheme")
            } else if schemeApp != nil {
                try? await pointer.aimHomeBar()
            }
            let away = try await (openedAtStart != nil ? true : resume ? waitForSwitchBack() : leaveForRun())
            try Task.checkCancellation()
            guard away else {  // never let the agent start on its own app
                throw DeviceError(message: String(localized: "\(AppName.current) is still on screen"))
            }
            departing = false
            homeHint = nil
            mark("app in background")
            phase("leave")
            if let prewarm = prewarmJob { await prewarm.value; mark("pre-warm done") }  // its snap holds the board
            step = .firstFrame
            var frameSource = try await waitForStartupFrame(boundary: frameBoundary, snapMode: snapMode)
            try Task.checkCancellation()
            if !appIsBackgrounded {  // back in front just as the frame came: wait for the Home Screen, then a new frame
                try await waitForReturnHome()
                frameSource = try await waitForStartupFrame(boundary: frameBoundary, snapMode: snapMode)
                try Task.checkCancellation()
            }
            guard appIsBackgrounded,
                  frameBoundary.accepts(capturedAt: screen.capturedAt, backgroundEnteredAt: backgroundEnteredAt) else {
                if !appIsBackgrounded { throw onScreenError() }
                if onDeviceCapture {
                    throw ScreenCaptureError(message: String(localized: "No screen image arrived. Stop sharing and try again."))
                }
                throw DeviceError(message: String(localized: "The board answered, but no new screen image arrived. Keep Screen Mirroring connected and try again."))
            }
            mark("first frame: " + frameSource)
            if openedAtStart != nil, schemePrompted {
                // iOS's "Open in …?" prompt is still fading out when the app comes up: the model's first look caught it
                // and tapped "Open" on Fiverr's own screen (2026-11-22). Let the screen go still first. Only after the
                // prompt (an app's first scheme open): every other open cost 3.4 s for nothing (Henry 2026-11-22).
                await screen.settled(quiet: 0.4, least: 1, most: 3)
                mark("screen still after the scheme open")
            }
            phase("first")
            if settings.provider == .handsyTrial {  // claimed meanwhile (StartupLease): mostly here already
                step = .trialClaim
                if lease.queued { live.show(.waiting, mood: .thinking) }
                try await lease.value()
                try Task.checkCancellation()
                mark(Trial.shared.keyed ? "Manina AI key run (no lease)" : "free line lease")
                phase("lease")
                // the first call comes next: the connection opened at the start may have closed since
                (((agent.actor as? JevDeciderModel)?.inner ?? agent.actor) as? LLMClient)?.warm()
            }
            agent.policy = (launchUnattended || settings.unattendedMode)
                ? .unattended(repairMirroring: MirrorSpots.load()?.validNow == true) : .attended
            agent.speculate = settings.speculativeLook
            // A run resumed after a relaunch has no list yet: without it the app's guide was gone from step one of the
            // resumed part (2026-11-18, a food-order run tapped shop names again after each Continue).
            if !resume || agent.guides.isEmpty { agent.guides = await AppGuides.shared.list() }  // prefetched; none when unreachable
            // Mirroring repair runs only after Settings has learned the Control Center taps for this screen.
            launchUnattended = false
            agent.startsOnHome = !resume && !startedAway  // leaveForRun went to the Home Screen
            agent.openedAtStart = openedAtStart  // or the scheme went straight to the task's app
            if !resume {
                agent.resultName = currentIntent?.name
                // a chat card that is not kept yet: its name, not the task's first words
                agent.folderTitle = threads.current.notes?.last { $0.draft?.prompt == task }?.draft?.name
            }  // names the folder the notes go to (LiveNotes)
            if !resume { pointer.forgetPosition() }  // the first gesture homes the pointer
            if startedAway { agent.hints.insert(Self.hereHint, at: 0) }
            step = .agentStart
            try validateRunGeometry()
            try agent.start(task, traceStarted: true, resume: resume)
            RunMarker.set("running")
            usedInput = false  // The running agent now owns cleanup.
            mark("agent started")
            phase("go")
            say("started: \(task)")
            began(task, early: true)
        } catch {
            let cancelled = Task.isCancelled || error is CancellationError
            if usedInput {  // before the lease ends: the keyboard check may still ask the model
                await returnInput(checkKeyboard: appIsBackgrounded)
                usedInput = false
            }
            let kind = StartupFailure.kind(error, cancelled: cancelled, step: step, boardConnected: board.connected,
                                           status: board.status, mirroring: board.status?.ap == "streaming",
                                           inFront: !appIsBackgrounded)
            var end = RunEnd(reason: cancelled ? .userStop : .startFailed, stage: .startup, firmware: board.status?.fw?.plain)
            end.step = step.rawValue
            if !cancelled {
                end.error = kind
                healthCheck.afterTrouble("start failed: \(kind)")
                FirstRun.stopped(.startFailed, kind)
            }
            if cancelled { end.by = stopBy ?? "unknown" }
            await lease.settle()  // a claim on its way lands first, so the line gets it back now
            Trial.shared.end(end)  // free line
            Analytics.capture("run_ended", runUsage.props.merging([
                "outcome": cancelled ? "stopped" : "failed", "phase": "startup", "steps": 0,
                "seconds": Int(now() - t0), "from_intent": currentIntent != nil, "stage": step.rawValue, "error": kind
            ]) { $1 }.merging(runHealthProps) { $1 })
            Analytics.flush()
            say(cancelled ? String(localized: "Run start cancelled.") : "cannot start: \(error.localizedDescription)")
            traces.write(screen.frame, kind: "step", ["action": .str(cancelled ? "stopped" : "error"),
                                                    "reason": .str(cancelled ? "cancelled before agent start" : "cannot start: \(error.localizedDescription)")])
            videoSink = nil
            saveVideoFrame(screen.frame)
            videoDir = nil
            live.end(cancelled ? (.idle, String(localized: "Stopped")) : (.failure, error.localizedDescription))
            notifier.clearProgress()
            endBackgroundTask()
            if !onDeviceCapture {  // Screen Recording: the defer above stops the sharing
                await Task { try? await self.feed.stream(false) }.value
                prewarmStream()
            }
            runs.reload()
            runMood = cancelled ? nil : .failure
            if !cancelled {
                notifier.post(.trouble, title: String(localized: "Could not start"),
                              body: error.localizedDescription + "\n" + String(localized: "Tap to send diagnostics to the developer."),
                              run: runID)
                openReview(run: runID)
            }
        }
    }

    /// Wait for whichever task owns input to finish cleanup ("Stopping…" until then).
    func stopAgent(by: String = "app") async {
        DebugLog.write("stop: asked by \(by) (running \(agent.running), starting \(startingAgent))")
        if stopBy == nil { stopBy = by }
        stopping = true
        defer { stopping = false }
        handoffStop.continuation.finish()
        let startup = startupTask
        startup?.cancel()
        if startingAgent && calibrator.busy { calibrator.cancel(releasePointer: false) }
        answerHelp(.stop)
        mockJob?.cancel()
        let owned = startup != nil || agent.running  // that owner's cleanup returns input
        agent.stop()
        await agent.waitUntilStopped()
        await startup?.value
        if !owned && board.connected && !MockMode.on {  // nothing owned input (calibration, harness): release here
            do { try await pointer.reset() } catch { say("release failed: \(error.localizedDescription)") }
        }
    }

    /// Return input to the user while preserving the plan, steps, and notebook for resume.
    func returnInput(checkKeyboard: Bool, traceStarted: Bool = true) async {
        guard !MockMode.on else { return }
        returningInput = true
        defer { returningInput = false }
        let deadline = ContinuousClock.now + .seconds(30)
        let link = board.commands.links
        await pointer.restoreKeyboardAfterManina()  // a switch back to the user's keyboard that failed during the run
        let handoff = InputHandoff(device: board.commands, checkKeyboard: checkKeyboard,
                                   userCancelled: { self.stopping || !self.settings.restoreKeyboardAfterRun },
                                   log: { self.say($0) },
                                   trace: traceStarted ? { self.traces.write(kind: "handoff", $0) } : nil)
        let result = await handoff.run {
            guard self.appIsBackgrounded && self.settings.restoreKeyboardAfterRun else { return }
            guard self.board.connected, self.board.commands.links == link else { throw DeviceError(message: "board reconnected") }
            try await KeyboardHandoff.finish(by: deadline, stop: self.handoffStop.stream) {
                try await KeyboardHandoff.restore(device: self.board.commands, screen: self.screen, model: self.agent.actor,
                                                  enabled: { self.settings.restoreKeyboardAfterRun },
                                                  stillInTargetApp: {
                    self.appIsBackgrounded && self.runModelRevision == self.settings.configurationRevision
                        && !self.settings.pendingConsent.model
                }, onCall: { self.modelCalled($0) }) {
                    try await self.refreshScreen()
                }
            }
        }
        if let message = result.release?.notice(on: link, lastShown: &lastPartialReleaseNoticeLink) { tell(message) }
        let typed = agent.steps.contains { ["type", "key", "clear", "say"].contains($0["action"]?.str ?? "") }
        if let message = result.notice, InputHandoff.tells(result, typed: typed) { tell(message) }
    }

    /// A run began: the character thinks, the Live Activity appears, the video starts.
    /// early: the Live Activity and the video were started before the agent (a real run's start sequence).
    func began(_ task: String, early: Bool = false) {
        moodReset?.cancel()
        runMood = .thinking
        paused = false
        runStarted = Date()
        board.commands.runTimes = (runStarted, nil)  // the StopWatch's timer
        runUsage = ModelUsage()
        if !early {
            live.start(task: task, runID: runID, limit: agent.stepLimit(for: task))
        progressNote(String(localized: "Starting…"), first: true)
            if !MockMode.on { startVideo() }  // always: the review needs it, even for a run that stops at once
        }
        runs.reload()
    }

    /// After each recorded step: a short "acting" hop, then back to thinking while the model looks again.
    func stepped() {
        runs.reload()
        guard agent.running, let last = agent.steps.last, help == nil else { return }
        let moved = !StepText.notMoves.contains(last["action"]?.str ?? "")
        runMood = moved ? .acting : .thinking
        let count = agent.notebook.count.flatMap { c in c.total.map { (done: c.done, total: $0) } }
        progressNote(StepText.line(last))
        live.update(mood: runMood ?? .thinking, step: moveCount, line: StepText.line(last), phase: paused ? .paused : .running,
                    count: count)
        if moved {
            moodReset?.cancel()
            moodReset = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 700_000_000)
                guard !Task.isCancelled, self?.agent.running == true, self?.help == nil else { return }
                self?.runMood = .thinking
            }
        }
    }

    /// Between steps: what the character says in the Dynamic Island and where its eyes go.
    func doing(_ d: AgentLoop.Doing) {
        lastRunDoing = d
        guard agent.running, help == nil, recovering == nil else { return }
        switch d {
        case .looking: live.show(.looking, mood: .thinking)
        case .waiting: live.show(.waiting, mood: .thinking)
        case .planning: live.show(.planning, mood: .thinking)
        case .thinking: live.show(.thinking, mood: .thinking)
        case .retrying: live.show(.retrying, mood: .thinking)
        case .wrapping: live.show(.wrapping, mood: .thinking)
        case .acting(let act): live.show(.acting(act), mood: .acting)
        }
    }

    /// A model request finished or failed: counted for the run, and one usage-stats event (no content).
    func modelCalled(_ call: ModelCall) {
        runUsage.add(call)
        Analytics.capture("model_request", settings.analyticsModel(call))
        Analytics.flush()
    }

    /// The run ended: outcome on the character, Live Activity and a notification; then the review opens.
    func ended() {
        RunMarker.clear()
        let seen = board.status ?? board.lastStatus  // the board may be gone by now (board_lost): what it last said
        var runEnd = RunEnd(steps: agent.steps, moves: moveCount, calls: runUsage.calls, firmware: seen?.fw?.plain)
        runEnd.transport = seen?.hidTransport
        runEnd.note(network: phoneHostsBoard ? "phone_hotspot" : lanMode ? "lan" : "ap")
        if runEnd.outcome == "stopped" {  // a question's own stop says user or policy; a cancel, where it came from
            runEnd.by = stopBy ?? agent.steps.last(where: { $0["action"]?.str == "stopped" })?["by"]?.str ?? "unknown"
        }
        let plan = endLine(runEnd)  // free line (held while the plan is judged)
        videoSink = nil
        saveVideoFrame(screen.frame)  // the last screen too, however the run ended
        videoDir = nil
        help = nil
        helpSince = nil
        board.commands.uiConfirm = false
        board.commands.uiWarn = nil
        takingOver = false
        recovering = nil
        notifier.clearHelp()
        notifier.clearLinkAsks()
        speaker.stop()  // an ask still being read out
        let last = agent.steps.last
        let outcome = Outcome(last: last?["action"]?.str, running: false)
        let seconds = Date().timeIntervalSince(runStarted)
        board.commands.runTimes = (runStarted, Date())
        Analytics.capture("run_ended", runUsage.props.merging(["outcome": "\(outcome)", "steps": moveCount,
                                                               "seconds": Int(seconds), "from_intent": currentIntent != nil,
                                                               "cached_steps": agent.cachedSteps,
                                                               "plan_cached": agent.usedCachedPlan, "plan_kept": plan.step.telemetry,
                                                               "steered": agent.steps.filter { $0["action"]?.str == "steer" }.count]) { $1 }
                                    .merging(runHealthProps) { $1 })
        if outcome == .done { FirstRun.reached(.runDone) } else { FirstRun.stopped(.runNotDone, runEnd.reason.rawValue) }
        Analytics.flush()
        DebugLog.write("run usage: \(runUsage.summaryLine)")
        runMood = outcome.mood
        live.end((outcome.mood, last.map(StepText.line) ?? ""), asksVerdict: outcome == .done)
        notifier.clearProgress()
        if outcome == .done, let answer = last?["answer"]?.str ?? last?["message"]?.str, !answer.isEmpty {
            board.commands.sendAnswer(answer)  // a StopWatch shows it (StopWatchUI); other boards: nothing
        }
        runs.reload()
        let summary = String(localized: "\(moveCount) steps · \(seconds.durationText)")
        switch outcome {
        case .done:
            Haptics.success()
            let answer = last?["answer"]?.str ?? agent.task
            notifier.post(.done, title: String(localized: "Done: \(answer)"), body: summary, run: runID)
            speak(String(localized: "Done: \(answer)"))
        case .failed:
            let why = last?["reason"]?.str ?? ""
            notifier.post(.failed, title: String(localized: "Not finished: \(why)"), body: summary, run: runID)
            speak(String(localized: "Not finished: \(why)"))
        default: break
        }
        if let intent = currentIntent {
            intents.record(intent.id, RunStat(run: runID, ok: outcome == .done, seconds: seconds))
            if !intent.unfilled {  // a template's run had this run's words: its plan and steps are not the intent's
                learnIntent(intent, run: runID, steps: agent.steps, done: outcome == .done, failed: outcome == .failed,
                            missed: agent.replay.missed, plan: plan)
            }
        }
        threads.append(ChatTurn(ask: agent.task, run: runID, outcome: last?["action"]?.str ?? "stopped",
                                answer: last?["answer"]?.str ?? last?["reason"]?.str ?? "",
                                // what it listed and what it noted: the chat shows every row, whatever the answer says
                                items: agent.notebook.items + agent.notebook.notes,
                                folder: agent.liveNotes.folder ?? agent.runFolder,
                                summary: outcome == .done ? "" : ChatContext.stopSummary(steps: agent.steps, plan: agent.plan,
                                                                                         notebook: agent.notebook),
                                stats: Run.statsText(steps: moveCount, seconds: seconds, calls: runUsage.calls,
                                                     tokens: runUsage.tokens)))
        // Back on the chat, where the run's card and the agent's answer are; the replay opens from
        // the card, the notification or the Runs list. Before, the replay came up over the chat by itself.
        if review == nil { tab = .agent }
        moodReset?.cancel()
        moodReset = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            guard !Task.isCancelled, self?.agent.running == false else { return }
            self?.runMood = nil
        }
    }

    func agentFinished() {
        ended()
        MediaStop.afterRun(goal: agent.task)
        if let last = agent.steps.last { say("finished: \(last["action"]?.str ?? "") \(last["reason"]?.str ?? last["answer"]?.str ?? "")") }
        if onDeviceCapture { finishScreen() } else { prewarmStream() }
        endBackgroundTask()
    }

    func endBackgroundTask() {
        if backgroundTask != .invalid { UIApplication.shared.endBackgroundTask(backgroundTask) }
        backgroundTask = .invalid
    }

    // MARK: - review

    func outcome(for run: Run) -> Outcome {
        run.outcome(isActive: run.id == runID && (startingAgent || agent.running))
    }

    /// Opens the review editor for a run (with its intent, if it ran one).
    func openReview(run id: String) {
        runs.reload()
        guard let run = runs.run(id) else { return }
        // The same run's review is up with the same steps: keep it. A new draft (a new id) makes the cover close and
        // present again, and a second open while the first is still animating in can leave it closed (2026-11-13:
        // the review of a stopped run showed for ~1 s, then Home).
        if let open = review, reviewShown, open.runID == id, open.steps.count == run.steps.count { return }
        let draft = ReviewDraft(run: run, intent: intents.intent(of: run))
        let show: @MainActor () -> Void = { [weak self] in self?.review = draft }
        guard review != nil else { presentWhenClear("review", show); return }
        // Never swap the item of a cover on screen: SwiftUI presents the new one from the old one's dismissal, which
        // iOS 16 aborts. Close it, and open the new one once it has gone.
        let shown = reviewShown
        review = nil
        if shown { presentWhenClear("review", show); return }
        // set with no cover up (set in the background): cleared first, so the cover presents again
        DebugLog.write("review: a review was set with no cover up; opening \(id) again")
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 300_000_000)
            self?.presentWhenClear("review", show)
        }
    }

    /// The model rewrites the prompt and checklist from the trace and the user's corrections.
    func optimize(_ draft: ReviewDraft) async throws -> (prompt: String, hints: [String]) {
        if MockMode.on {
            try await Task.sleep(nanoseconds: 1_400_000_000)
            return (String(localized: "Open Clock › Alarms, tap +, type 0700 for the time, set Repeat to every day, then tap Save"),
                    [String(localized: "Type the time instead of scrolling the wheel"),
                     String(localized: "The + button is at the top right of Alarms"),
                     String(localized: "Check all seven days under Repeat, then tap Back")])
        }
        // one's own model answers at once; the free line and Manina AI keys go through the server's job (Trial)
        let text: String
        if settings.provider == .handsyTrial {
            text = try await Trial.shared.optimize(system: ReviewDraft.optimizerPrompt, input: draft.optimizerInput())
        } else {
            text = try await settings.client("planner").chat(system: ReviewDraft.optimizerPrompt, text: draft.optimizerInput(),
                                                             image: nil, maxTokens: 8000, temperature: 0.2).text
        }
        guard let result = ReviewDraft.parseOptimized(text) else {
            throw LLMError(message: String(localized: "The model gave no improved prompt."))
        }
        return result
    }

    // MARK: - needs your help

    /// The agent is stuck, or asks before a risky step: pause, tell the user (Live Activity + a notification
    /// whose buttons answer it) and wait for their choice.
    func needsHelp(_ reason: String, confirm: Bool = false) async -> AgentLoop.HelpChoice {
        help = reason.isEmpty ? String(localized: "I'm stuck on this step.") : reason
        board.commands.uiConfirm = confirm  // the StopWatch: blue skips a confirm, stops otherwise
        runMood = confirm ? .listening : .failure
        if reason == TouchCheck.reason { healthCheck.afterTrouble("touch check") }
        if reason == TouchCheck.reason {  // a sure probe: the Pointer chip turns red until the pointer is seen again
            calibrator.proof.record(.unseen, link: board.commands.links)
        }
        let assistiveTouch = UIApplication.shared.applicationState == .active ? UIAccessibility.isAssistiveTouchRunning : nil
        let worded = [TouchCheck.reason: TouchCheck.diagnosis(assistiveTouch: assistiveTouch, status: board.status),
                      NoProgress.reason: NoProgress.advice]
        let shown = worded[reason] ?? agent.helpMessage ?? help ?? ""  // the panel words it from the reason
        let line = confirm ? String(localized: "OK to do this? \(shown)") : String(localized: "Needs your help: \(shown)")
        live.update(mood: runMood ?? .failure, step: moveCount, line: line, phase: .help, status: confirm ? .confirm : .help)
        let kind: Notifier.Kind = confirm ? .confirm : .help
        let title = confirm ? String(localized: "OK to go on?") : String(localized: "Needs your help")
        let body = confirm ? String(localized: "\(shown) Press and hold for Continue, Skip or Stop.")
                           : String(localized: "\(shown) Press and hold for Take Over, Skip or Stop.")
        notifier.post(kind, title: title, body: body, run: runID)
        speak(line)
        notifier.remind(Self.reminders(title: title, body: body, leaseEnds: Trial.shared.leaseEnds, keyIdle: Trial.shared.keyRunIdle),
                        kind: kind, run: runID)
        helpSince = Date()
        return await withCheckedContinuation { helpWait = $0 }
    }

    /// The ask again at 2, 10 and 30 minutes, and on the free line 10 minutes before its lease ends (#1395).
    /// `keyIdle`: a Manina AI key run, which the gateway closes after this long without a model call: warned 2 minutes
    /// before (about 58 minutes into the wait), and no reminder after it, when the run is closed anyway.
    nonisolated static func reminders(title: String, body: String, leaseEnds: Date?, keyIdle: TimeInterval? = nil,
                                      now: Date = Date()) -> [(after: TimeInterval, title: String, body: String)] {
        var out = [120.0, 600, 1800].map { (after: $0, title: title, body: body) }
        if let keyIdle {
            out = out.filter { $0.after < keyIdle - 180 }
            out.append((keyIdle - 120, String(localized: "Run pauses in 2 minutes"),
                        String(localized: "It's waiting for you: \(body) A run with no answer for 60 minutes is paused; Continue goes on after that.")))
        }
        if let leaseEnds {
            let left = leaseEnds.timeIntervalSince(now)
            out = out.filter { $0.after < left - 60 }  // past the end the run is paused anyway
            let warn = left - 600
            if warn > 0 {
                out.append((warn, String(localized: "Free run ends in 10 minutes"),
                            String(localized: "It's waiting for you: \(body) A free run stops at its time limit; Continue goes on after that.")))
            }
        }
        return out.sorted { $0.after < $1.after }
    }

    /// The free line ended this run's lease (its time, or idle) while it waits for the user: say so now, not when
    /// they come back to a run that looks like it's still waiting (#1395).
    func freeLineEndedWhileWaiting(_ reason: String) {
        guard helpWait != nil else { return }
        say("free line ended the lease while waiting for the user: \(reason)")
        notifier.clearHelp()
        let keyed = Trial.shared.keyed
        let message = LLMError.leaseEnded(reason, keyed: keyed).message
        live.update(mood: .idle, step: moveCount, line: message, phase: .help, status: board.commands.uiConfirm ? .confirm : .help)
        notifier.post(board.commands.uiConfirm ? .confirm : .help,
                      title: keyed ? String(localized: "Run paused") : String(localized: "Free run paused"), body: message, run: runID)
    }

    func answerHelp(_ choice: AgentLoop.HelpChoice) {
        guard let wait = helpWait else { return }
        board.commands.uiConfirm = false
        resumeAsked = now()  // Continue tapped in this app: the run sends it away before looking again
        helpWait = nil
        helpSince = nil
        help = nil
        speaker.stop()  // answered: the ask being read out is stale
        takingOver = false
        notifier.clearHelp()
        runMood = choice == .stop ? .idle : .thinking
        live.update(mood: runMood ?? .thinking, step: moveCount, line: String(localized: "Going on from here…"), phase: .running,
                    status: .looking)
        wait.resume(returning: choice)
    }

    /// The user does the step by hand, then taps Continue.
    func takeOver() {
        guard help != nil else { return }
        takingOver = true
        live.update(mood: .listening, step: moveCount, line: String(localized: "Your turn. Tap Continue when you're done."),
                    phase: .help, status: .yourTurn)
        notifier.post(.takeover, title: String(localized: "Your turn"),
                      body: String(localized: "Do the step yourself, then tap Continue."), run: runID)
    }

    /// Live Activity buttons.
    func control(_ command: AgentCommand) async {
        switch command {
        case .stop: await stopAgent(by: "live_activity")
        case .resume: answerHelp(.resume)
        case .skip: answerHelp(.skip)
        case .takeOver: takeOver()
        case .stopRecording: await recorder.stop()
        case .pause: pause()
        case .unpause: unpause()
        }
    }

    /// Notification actions; tapping the notification itself opens the chat (the Review action opens the replay).
    func notificationAction(_ action: Notifier.Action?, run: String, kind: Notifier.Kind? = nil) {
        if action == .report || (action == nil && kind == .trouble) {
            // the confirmation sits on the root view: asked once the review cover is gone. Both in one tick, iOS 16
            // presented it from the cover's dismissal and could abort (Organizer, 1.0.13 (29), iPhone X 16.7.12: an
            // NSException in -presentViewController run from a transition's completion)
            review = nil
            presentWhenClear("diagnostics") { [weak self] in self?.askDiagnostics = true }
            return
        }
        switch action {
        case .stop?: Task { await stopAgent(by: "notification") }
        case .resume?: answerHelp(.resume)
        case .skip?: answerHelp(.skip)
        case .takeOver?: takeOver()
        case .retry?: Task { await self.run(lastTask, intent: currentIntent) }
        case .report?: break  // handled above
        case .review?:
            if agent.running { tab = .agent } else if !run.hasPrefix("rec-") && review == nil { openReview(run: run) }
        case nil:  // a tap on the notification itself: the chat, where the run's card and the answer are
            if !run.hasPrefix("rec-") { tab = .agent }
        }
    }

    // MARK: - recording the run

    /// Saves the mirror stream at ~2 fps into the run folder (video/<ms>.jpg), for the review's video view.
    /// Debug builds only (Henry 2026-11-19): a release build keeps each step's screenshot, not the stream (one
    /// long run: 10,335 frames at 2 fps against 389 step screenshots).
    static var recordsVideo: Bool {
        #if DEBUG
        true
        #else
        false
        #endif
    }

    private static let videoWrites = DispatchQueue(label: "video.frames", qos: .utility)

    private func startVideo() {
        guard Self.recordsVideo, let dir = traces.dir?.appendingPathComponent("video") else { return }
        traces.pruneVideo()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        videoDir = dir
        videoSink = screen.$frame.compactMap { $0 }
            .throttle(for: .milliseconds(500), scheduler: RunLoop.main, latest: true)
            .sink { [weak self] jpeg in self?.saveVideoFrame(jpeg) }
    }

    /// Each frame is written at once, so a run that stops or fails early still has its video.
    /// While paused the person has the phone; those frames are not part of the run.
    func saveVideoFrame(_ jpeg: Data?) {
        guard !paused else { return }
        guard let jpeg, let dir = videoDir else { return }
        let file = dir.appendingPathComponent("\(Int(Date().timeIntervalSince1970 * 1000)).jpg")
        Self.videoWrites.async { try? jpeg.write(to: file) }  // off the main thread, which carries the board's replies
    }

    /// The built-in "Send diagnostics" intent: no board, model or free line slot needed.
    private func sendDiagnostics() async {
        guard Trial.available else { notice = String(localized: "Diagnostics can't be sent from this build."); return }
        startingAgent = true
        defer { startingAgent = false }
        tell(await DiagnosticReport.send(self))
    }
}

/// A goal that says not to play a video ended with one playing (a tap on a cover opened it): its sound is stopped by
/// taking the audio session for a moment, which pauses the other app. A Bilibili video played on after case 43 and
/// into the next runs until Henry closed it (2026-11-27). Only for such goals: a user's own music is left alone.
enum MediaStop {
    static func forbidsPlaying(_ goal: String) -> Bool {
        let g = goal.lowercased()
        return ["不要播放", "别播放", "不要点开视频", "不播放", "don't play", "do not play", "without playing"].contains { g.contains($0) }
    }

    @MainActor static func afterRun(goal: String) {
        let session = AVAudioSession.sharedInstance()
        guard forbidsPlaying(goal), session.isOtherAudioPlaying else { return }
        DebugLog.write("media: the goal said not to play and another app is playing; pausing it")
        try? session.setCategory(.playback, mode: .default, options: [])
        try? session.setActive(true)
        try? session.setActive(false)  // without notifyOthersOnDeactivation: the other app stays paused
    }
}
