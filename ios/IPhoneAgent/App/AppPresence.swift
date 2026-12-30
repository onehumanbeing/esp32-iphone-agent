import Foundation
import GameController
import UIKit

/// Whether this iPhone itself has a mouse plugged in (the board's USB HID), as iOS lists it to GameController.
/// Only a "yes" is trusted: discovery is asynchronous, so an empty list right after launch proves nothing.
@MainActor enum PhoneMouse {
    static func start() { _ = GCMouse.mice() }  // begins discovery; mice then arrive by notification
    static var connected: Bool { !GCMouse.mice().isEmpty }
}

/// The agent works on the phone this app runs on, so the app must be out of the way: Start sends it to the
/// Home Screen (and checks that iOS really put it in the background), and a run holds while it is in front.
extension AppModel {

    var appIsBackgrounded: Bool { isBackground() }

    /// Each fallback is a distinct gesture; never treat the board's ACK as a successful departure.
    func leaveApp() async throws -> Bool {
        let began = now()
        var used: AppDeparture.Method?
        var departure = AppDeparture(isBackground: { self.appIsBackgrounded },
                               isConnected: { self.board.connected }, attempt: { method in
            used = method
            switch method {
            case .homeKey:
                #if HANDSY_STORE
                if HandsyProRuntime.shared.supportsMenuHome {
                    _ = try await self.board.commands.send(HandsyProRuntime.homeCommand, timeout: 3)
                    break
                }
                #endif
                _ = try await self.board.commands.send("homescreen", timeout: 3)
            case .shortcut: _ = try await self.board.commands.send("key cmd+h", timeout: 3)
            case .swipe: try await self.pointer.homeSwipe()
            case .assistive:
                if !(try await self.pointer.assistiveHome()) { throw DeviceError(message: "no AssistiveTouch Home") }
            }
        }, waitForBackground: { try await self.waitForBackground($0, stopOnBoardLoss: true) },
           waitForConnection: {
            if self.startingAgent { try await self.waitForStartupBoard() }
            else { _ = try await self.agent.waitForScreen() }
        }, failed: { method, error in
            DebugLog.write("leave app: \(method.rawValue) failed: \(error.localizedDescription)")
            if error is BoardTimeout || !self.board.connected {
                self.startupBoardUnavailable(disconnected: !self.board.connected)
            }
        }, log: DebugLog.write)
        // iOS 16 and older: the home-bar flick, the Home key and Cmd+H over the board never leave the app (2026-11-22,
        // iPhone X), so only the AssistiveTouch menu, tried twice
        if AssistiveButton.oldIPhone { departure.methods = [.assistive, .assistive] }
        // A Home-button iPhone over Bluetooth: the flick opens Control Center and the Home key is ignored
        else if AssistiveButton.viaMenu(noHomeKey: board.status?.isWirelessHID == true) { departure.methods = [.assistive, .assistive, .shortcut] }
        // Screen Recording: the first swipe may only close iOS's sharing sheet, still over the app after Share
        // (ScreenCaptureFeed.backInFront), so one more before the keys
        else if onDeviceCapture { departure.methods = [.swipe, .swipe, .homeKey, .shortcut] }
        #if HANDSY_STORE
        if !onDeviceCapture, !AssistiveButton.oldIPhone, HandsyProRuntime.shared.supportsMenuHome {
            departure.methods = [.homeKey, .swipe, .shortcut]
        }
        #endif
        let away = try await departure.leave()
        // Which gesture really sends the app home, and how fast (a slow one shows the app switcher first).
        Analytics.capture("app_left", ["method": used?.rawValue ?? "none", "away": away,
                                       "ms": Int((now() - began) * 1000)])
        return away
    }

    /// The app the user came from back in front (Pointer.switchToPreviousApp), checked: this app in the background.
    func backToPrevious() async -> Bool {
        if appIsBackgrounded { return true }
        do {
            try await pointer.switchToPreviousApp()
            let away = try await waitForBackground(2, stopOnBoardLoss: true)
            DebugLog.write("back to the previous app: \(away ? "done" : "this app is still in front")")
            Analytics.capture("app_switched_back", ["away": away])
            return away
        } catch {
            DebugLog.write("back to the previous app failed: \(error.localizedDescription)")
            return false
        }
    }

    /// Leave for a run. If the board took every gesture and this iPhone still shows the app, the board's USB goes
    /// to another device (a Mac, say): stop before the agent sends it anything more. Asking the user to swipe up
    /// is only for a board that isn't answering.
    func leaveForRun() async throws -> Bool {
        if try await leaveApp() { return true }
        if startupBoardIssue || !board.connected { return try await askUserToLeave() }
        // Why the gestures didn't take (2026-11-11: users with the board plugged in got "isn't controlling"):
        // its USB unused (a charger, a hub, nothing), or this iPhone has it and only the Home gestures failed.
        try? await board.refreshStatus()
        let usb = board.status?.usb ?? "?", mouse = PhoneMouse.connected
        DebugLog.write("leave app: the board took every gesture, the app stayed in front (usb \(usb), mouse on this iPhone: \(mouse))")
        Analytics.capture("app_left_failed", ["usb": usb, "mouse": mouse])
        if board.status?.needsUSBHost == true {
            throw DeviceError(message: String(localized: "The board has power, but it isn't plugged into this iPhone. Plug it into this iPhone's USB-C port and try again."))
        }
        // A newly powered USB board may drop input reports until it settles.
        if let retry = AutoCalibrator.usbStartupRetry(board.status) {
            DebugLog.write(String(format: "leave app: the board is up %.0f s; trying again in %.0f s", retry.uptime, retry.delay))
            homeHint = String(localized: "The board just started. One moment…")
            try await Task.sleep(nanoseconds: UInt64(retry.delay * 1e9))
            homeHint = nil
            if try await leaveApp() { return true }
        }
        if mouse || PhoneMouse.connected { return try await askUserToLeave() }  // the board drives this iPhone: the user swipes up once
        if board.status?.isWirelessHID == true {
            throw DeviceError(message: String(localized: "Check the Bluetooth board pairing and AssistiveTouch settings on this iPhone."))
        }
        // USB up but no mouse on this iPhone: "plug it into USB-C" is wrong for a board that is plugged in. Its
        // USB host is another device, or this iPhone has not let the accessory in yet: say which, wait for the user
        // to fix it here, then go on.
        if usb == "asleep" {
            throw DeviceError(message: String(localized: "The board's USB is asleep. Unlock this iPhone, then try again."))
        }
        if try await waitForPhoneMouse() {
            if try await leaveApp() { return true }
            return try await askUserToLeave()
        }
        throw DeviceError(message: StartupFailure.inputElsewhere)
    }

    /// Show what to check and wait up to `seconds` for this iPhone to list the board's mouse.
    func waitForPhoneMouse(_ seconds: Double = 30) async throws -> Bool {
        defer { homeHint = nil }
        homeHint = String(localized: "This iPhone isn't getting the board's input. Plug the board straight into this iPhone's USB-C port and tap Allow if iPhone asks about the accessory. I'll go on when it works.")
        let until = now() + seconds
        while now() < until {
            try Task.checkCancellation()
            if PhoneMouse.connected {
                DebugLog.write("leave app: the board's mouse is on this iPhone now; trying again")
                Analytics.capture("app_left_mouse_came", [:])
                return true
            }
            try await Task.sleep(nanoseconds: 500_000_000)
        }
        return false
    }

    /// Keep the manual instruction visible; a normal disconnect pauses this wait and retries departure.
    func askUserToLeave() async throws -> Bool {
        var remaining = 30.0
        defer { homeHint = nil }
        while remaining > 0 {
            homeHint = startupBoardIssue
                ? String(localized: "The board isn't responding. Move it closer to your iPhone, or swipe up to continue.")
                : String(localized: "Swipe up to go to the Home Screen, and I'll start.")
            let began = now()
            if try await waitForBackground(remaining, stopOnBoardLoss: true) { return true }
            remaining -= now() - began
            guard !board.connected else { return false }
            try await waitForStartupBoard()
            if try await leaveApp() { return true }
        }
        return false
    }

    /// A startup has no AgentLoop recovery yet, so report a failed link immediately here.
    func startupBoardUnavailable(disconnected: Bool) {
        guard startingAgent, !agent.running, !MockMode.on else { return }
        startupBoardIssue = true
        let status: IslandStatus = disconnected ? .waitingForBoard : .boardSlow
        homeHint = status.full
        live.show(status, mood: .listening)
        if disconnected { recover(.init(part: .board, ask: false)) }
    }

    /// Pause a startup on normal BLE loss, then restore streaming and continue in the same task.
    func waitForStartupBoard() async throws {
        let began = now()
        var waited = false
        while true {
            while !board.connected || board.status?.inputState == nil || board.status?.needsWirelessPointer == true {
                try Task.checkCancellation()
                let part: Recovery.Part = board.connected && board.status?.isWirelessHID == true ? .pointer : .board
                guard now() < startupDeadline else { throw DeviceError(message: Recovery.reason(part)) }
                waited = true
                let stage = Recovery.Stage(part: part, ask: now() - began >= Recovery.quiet[part]!)
                if stage != recovering {
                    DebugLog.write(String(format: "startup board wait: %@ after %.1f s", stage.logLine, now() - began))
                    recover(stage)
                }
                homeHint = stage.line
                try await Task.sleep(nanoseconds: 300_000_000)
            }
            try Task.checkCancellation()
            if !onDeviceCapture && waited && FrameMode.current == .stream {
                do { try await feed.stream(true) }
                catch {
                    try Task.checkCancellation()
                    if !board.connected { continue }
                    throw error
                }
            }
            if waited {
                recover(nil)
                startupBoardIssue = false
                homeHint = nil
                live.show(.leavingApp, mood: .acting)
            }
            return
        }
    }

    func startupBoardCommand(_ operation: () async throws -> Void) async throws {
        while true {
            try await waitForStartupBoard()
            do { try await operation(); return }
            catch {
                try Task.checkCancellation()
                guard !board.connected else { throw error }
                startupBoardUnavailable(disconnected: true)
            }
        }
    }

    /// Still in front with no decoded screen: ask for Screen Mirroring here (Control Center over the app keeps it in
    /// front, so the decoder can start) and go on once a frame decodes; the stream is reopened once on the way.
    func waitForScreenInFront() async throws {
        let began = now()
        var reopened = false
        while !(feed.live && !feed.broken) {
            try Task.checkCancellation()
            guard now() < startupDeadline else { throw DeviceError(message: Recovery.reason(.frames)) }
            let stage = Recovery.Stage(part: feed.mirroring ? .frames : .mirroring, ask: true)
            if stage != recovering {
                DebugLog.write(String(format: "startup: no screen in front after %.1f s more; %@", now() - began, stage.logLine))
                recover(stage)
            }
            homeHint = stage.line
            if !reopened, feed.mirroring, now() - began > 3 {
                reopened = true
                try await startupBoardCommand {
                    try await feed.stream(false)
                    try await feed.stream(true)
                }
            }
            try await Task.sleep(nanoseconds: 200_000_000)
        }
        if recovering != nil { recover(nil) }
        homeHint = nil
        live.show(.leavingApp, mood: .acting)
    }

    /// The app came back on screen during startup. When we had asked the user to fix something (usually by
    /// tapping our Live Activity), say that, not "still on screen" (2026-10-19: mirroring had stalled).
    func onScreenError() -> DeviceError {
        if let stage = recovering, stage.ask, stage.part != .board {
            return DeviceError(message: stage.line)
        }
        return DeviceError(message: String(localized: "\(AppName.current) is still on screen. Swipe up to the Home Screen, then start the run again."))
    }

    /// Seconds a starting run waits for the person to leave the app again after they came back to it.
    static let returnWait = 10.0

    /// The app is in front again while a run starts (the person opened it to look, or tapped the Live Activity): the
    /// start used to fail at once as `on_screen`. Now it says to swipe up and waits `returnWait` s for that, then goes
    /// on; still in front after it: on_screen as before.
    func waitForReturnHome() async throws {
        guard !appIsBackgrounded else { return }
        DebugLog.write("startup: the app is in front again; waiting up to \(Int(Self.returnWait)) s for the Home Screen")
        homeHint = String(localized: "Swipe up to go to the Home Screen, and I'll start.")
        defer { homeHint = nil }
        guard try await waitForBackground(Self.returnWait) else { throw onScreenError() }
        DebugLog.write("startup: back on the Home Screen; going on")
    }

    /// Try a short stream wait, then explicitly snap; a static Home Screen must not stall startup.
    func waitForStartupFrame(boundary: StartupFrameBoundary, snapMode: Bool) async throws -> String {
        if onDeviceCapture {
            let nudgeAfter = now() + 0.5
            var nudged = false
            while true {
                try Task.checkCancellation()
                try screen.checkAvailability()
                try await waitForReturnHome()
                if screen.live, boundary.accepts(capturedAt: screen.capturedAt, backgroundEnteredAt: backgroundEnteredAt) {
                    await screen.settled(most: 1.5)
                    try screen.checkAvailability()
                    return "on-device"
                }
                if !nudged, now() >= nudgeAfter {
                    try await startupBoardCommand { try await nudgeStartupPointer() }
                    nudged = true
                }
                guard now() < startupDeadline else {
                    throw ScreenCaptureError(message: String(localized: "No screen image arrived. Stop sharing and try again."))
                }
                try await Task.sleep(nanoseconds: 100_000_000)
            }
        }
        let began = now()
        var recovery = Recovery(at: began, limit: max(0, startupDeadline - began))
        // A still Home Screen sends no new frame on its own: nudge the cursor almost at once instead of waiting 3 s
        // for one (2026-10-20 log: 3 s idle, then the nudge brought the frame).
        var streamDeadline = snapMode ? began : began + 0.5
        var requestedMotion = false
        var receivedSnapshot = false
        var motionAt = 0.0
        var stallLogged = false
        var streamRestarted = false
        var source = "live"
        // The board got no frame from AirPlay since before the cursor moved: the sender stalled while its
        // session stays up (heartbeats), and only restarting Screen Mirroring helps; ask for it now, not in 20 s.
        func airplayStalled() -> Bool {
            if feed.frozen { return true }  // no keyframe will come by itself
            guard motionAt > 0, now() - motionAt > 4, let vage = board.status?.vage, vage > 0 else { return false }
            return Double(vage) / 1000 > now() - motionAt + 1
        }
        func frozenFeed() -> Bool { feed.frozen && now() - feed.updated > 5 }  // a stream in step on the tail still gets units
        func hasFrame() -> Bool {
            feed.frame != nil && !feed.broken
                && boundary.accepts(capturedAt: feed.capturedAt, backgroundEnteredAt: backgroundEnteredAt)
        }
        var logged = 0.0
        var shownStage: Recovery.Stage?, shownPoll = 0.0  // for the log: transitions only
        var noVideoSince: Double?
        RunMarker.set("startup: waiting for the first frame")
        while true {
            if now() - logged >= 1 {  // why there is no usable frame yet, once a second
                logged = now()
                let threshold = boundary.threshold(backgroundEnteredAt: backgroundEnteredAt)
                DebugLog.write(String(format: "startup wait %.1f s: frame %@, captured %+.1f s vs boundary, last arrived %.1f s ago, broken %@, mirroring %@, stream %@, board %@, board's last AirPlay frame %@ ago, heap %@ KB",
                                      now() - began, feed.frame == nil ? "none" : "yes", feed.capturedAt - threshold, now() - feed.updated,
                                      "\(feed.broken)", "\(feed.mirroring)", "\(feed.streamOn)", "\(board.connected)",
                                      board.status?.vage.map { String(format: "%.1f s", Double($0) / 1000) } ?? "?",
                                      board.status?.heap.map { "\($0 / 1024)" } ?? "?"))
            }
            guard now() < startupDeadline else { throw DeviceError(message: frozenFeed() ? Recovery.frozenReason : Recovery.reason(.frames)) }
            try Task.checkCancellation()
            try await waitForReturnHome()
            if board.connected, Recovery.noVideo(ap: board.status?.ap, gop: board.status?.gop, fps: board.status?.fps,
                                                 hasFrame: feed.frame != nil) {
                let since = noVideoSince ?? now()
                if noVideoSince == nil {
                    noVideoSince = since
                    DebugLog.write("startup: mirroring connected but the board has no video (gop 0, fps 0)")
                }
                if now() - since >= Recovery.noVideoAfter {
                    DebugLog.write(String(format: "startup: still no video after %.0f s; stopping", now() - since))
                    Analytics.capture("startup_no_video", ["after": Int(now() - began)])
                    throw DeviceError(message: Recovery.noVideoReason)
                }
            } else {
                noVideoSince = nil
            }
            if hasFrame(), board.connected, board.status?.inputState != nil, board.status?.needsWirelessPointer != true, !snapMode || receivedSnapshot {
                await feed.settled(most: 1.5)  // the nudged cursor keeps fading for seconds; the Home Screen is still
                try Task.checkCancellation()
                if hasFrame(), board.connected, board.status?.inputState != nil, board.status?.needsWirelessPointer != true, appIsBackgrounded {
                    if recovering != nil { recover(nil) }
                    return source
                }
            }
            // the board's GOP is full and nothing newer comes: only a new keyframe (mirroring restarted) helps, so the
            // user is asked at once, not after 5 minutes of "no fresh screen image" (2026-11-30, twice on the 13 Pro)
            let stalled = airplayStalled() || feed.undecodable || frozenFeed()
            // Once per start, before asking the user to restart Screen Mirroring: reopen the board's stream,
            // which resends from its last keyframe; often enough without the user.
            if stalled && !streamRestarted && !snapMode && board.connected {
                streamRestarted = true
                DebugLog.write("startup: no fresh frame; reopening the stream once before asking")
                Analytics.capture("startup_stream_restarted", ["undecodable": feed.undecodable])
                do {
                    try await feed.stream(false)
                    try await feed.stream(true)
                } catch {
                    try Task.checkCancellation()
                    DebugLog.write("startup: reopening the stream failed: " + error.localizedDescription)
                }
                requestedMotion = false
                motionAt = 0
                streamDeadline = now() + 3
                continue
            }
            if stalled && !stallLogged {
                stallLogged = true
                DebugLog.write(feed.undecodable ? "startup: frames arrive but none decodes (a lost packet; no keyframe yet); Screen Mirroring has to restart"
                               : "startup: the board has had no AirPlay frame since before the cursor moved; Screen Mirroring stalled")
            }
            let link = Recovery.Link(connected: board.connected && board.status?.inputState != nil, sta: board.status?.sta, ap: board.status?.ap,
                                     net: board.status?.net,
                                     frameAt: hasFrame() ? now() : 0, stalled: stalled, needsPointer: board.status?.needsWirelessPointer == true)
            var waiting = false, stage: Recovery.Stage?
            switch recovery.next(link, at: now()) {
            case .live: break
            case .wait(let s):
                stage = s
                waiting = s.part != .frames  // board, hotspot or mirroring down
                if s != recovering { recover(s) }
                homeHint = s.line
            case .giveUp(let reason): throw DeviceError(message: frozenFeed() ? Recovery.frozenReason : reason)
            }
            let poll = Self.startupPoll(waiting: waiting)
            if stage != shownStage || poll != shownPoll {
                DebugLog.write(String(format: "startup wait: %@ at %.1f s, poll %.1f s",
                                      stage?.logLine ?? "links up", now() - began, poll))
                shownStage = stage
                shownPoll = poll
                RunMarker.set("startup: " + (stage.map { "waiting, \($0.part)\($0.ask ? ", asked the user" : "")" } ?? "waiting for a frame"))
            }
            if !board.connected || board.status?.inputState == nil || board.status?.needsWirelessPointer == true {
                try await waitForStartupBoard()
                continue
            }
            // Stalled (the stream was already reopened once above): only restarting Screen Mirroring brings a frame,
            // and the user has been asked. Nudging the cursor or snapping can't: it homed the pointer and moved it to
            // the middle every ~33 s for the whole 5 minutes, which looked broken (2026-11-23, a full GOP buffer).
            if stalled && (streamRestarted || snapMode) {
                try await Task.sleep(nanoseconds: UInt64(poll * 1e9))
                continue
            }
            if now() < streamDeadline {
                try await Task.sleep(nanoseconds: UInt64(poll * 1e9))
                continue
            }
            do {
                if !requestedMotion {
                    // A static Home frame may predate its notification. Move only the cursor to request
                    // a genuinely newer image; no tap, model call, or timestamp tolerance is involved.
                    try await nudgeStartupPointer()
                    requestedMotion = true
                    motionAt = now()
                    // The cursor change is streamed within a second; snapping the whole GOP over BLE
                    // (12-60 s) is only the fallback when that frame doesn't come.
                    if !snapMode {
                        streamDeadline = now() + 3
                        continue
                    }
                }
                try Task.checkCancellation()
                // Frames still arriving means the stream is behind (an in-app animation queued over BLE), not
                // stuck: a snap would resend the whole GOP on the same link and only add to it (17:48 log: the
                // 32 s snap ended in a BLE drop).
                if !snapMode, !feed.broken, feed.streamOn, now() - feed.updated < 2 {
                    try await Task.sleep(nanoseconds: 300_000_000)
                    continue
                }
                if !snapMode && feed.continuous() {
                    // In step over Wi-Fi: a still screen sends nothing new, so nudge the cursor again (a snap
                    // would resend the whole GOP and stall the stream).
                    requestedMotion = false
                    streamDeadline = now() + 3
                    continue
                }
                let remaining = max(0.1, startupDeadline - now())
                try await feed.snap(timeout: min(feed.snapTimeout, remaining))
                receivedSnapshot = true
                source = "snap"
            } catch {
                try Task.checkCancellation()
                guard appIsBackgrounded else { throw error }
                DebugLog.write("startup frame: " + error.localizedDescription)
                if !board.connected { startupBoardUnavailable(disconnected: true) }
            }
            try await Task.sleep(nanoseconds: 300_000_000)
        }
    }

    /// iPad: the calibration was made in another orientation or mirrored shape than the screen has now, so every
    /// tap would land elsewhere. Never on iPhone (no geometry).
    func validateRunGeometry() throws {
        guard let geometry = screen.geometry else { return }
        if FrameTurn.sideways(geometry) { throw BlindError(reason: FrameTurn.reason) }
        guard calibrator.rotated else { return }
        throw BlindError(reason: Self.rotatedReason)
    }

    nonisolated static var rotatedReason: String {
        String(localized: "The iPad was rotated since the pointer was calibrated. Stop, calibrate it in this orientation, and try again.")
    }

    /// Request a genuinely new image of a static Home Screen without tapping anything.
    /// In front again: no nudge (it would move the pointer over this app); the frame wait asks for the Home Screen.
    private func nudgeStartupPointer() async throws {
        guard appIsBackgrounded else { return }
        try await pointer.point(0.5, 0.5, aim: false)
        try Task.checkCancellation()
        guard appIsBackgrounded else { return }
        try await pointer.point(0.55, 0.5, aim: false)
    }

    /// Before each look and gesture of a run. If the agent itself brought the app to the front (it tapped our
    /// Live Activity, a notification or an intent), or Continue was just tapped here, send the app away at once;
    /// if the user opened it, wait until they leave. The model never sees or taps this app's own screens.
    func holdWhileInFront() async throws {
        guard !appIsBackgrounded, agent.running, !MockMode.on else { return }
        let stuckTap = live.takeStuckTap()  // the user tapped a stale Live Activity: "tap to continue"
        let ours = stuckTap || now() - agent.lastActed < 3 || now() - resumeAsked < 5
        DebugLog.write("run: ESP32 Agent is in front (\(stuckTap ? "tapped a stale Live Activity" : ours ? "after an agent action" : "opened by the user")); holding")
        let since = now()
        var away = false
        if ours { away = try await leaveApp() }
        if !away {
            homeHint = String(localized: "Paused while you're here. Go to the Home Screen and I'll go on.")
            live.show(.pausedInApp, mood: .thinking)
            defer { homeHint = nil }
            while !appIsBackgrounded {
                try Task.checkCancellation()
                if !screen.live {
                    _ = try await agent.waitForScreen()
                    live.show(.pausedInApp, mood: .thinking)
                }
                try await Task.sleep(nanoseconds: 300_000_000)
            }
        }
        _ = await screen.fresh(since: since, timeout: 3)  // a frame of the screen that is in front now
        await screen.settled()
        DebugLog.write("run: app in background again, going on")
    }

    /// How often the startup wait looks for its first frame: often while frames may be on the way, slower
    /// while a link is down (no frame can come until it is back, and the app is in the background).
    static func startupPoll(waiting: Bool) -> Double { waiting ? 0.5 : 0.1 }

    /// Opens `app` by its URL scheme while this app is in front (AppNames.schemes). False: no scheme, not in front,
    /// not installed, or the app did not leave within 2 s; the caller then goes the old way.
    /// More seconds for an app whose scheme iOS took to come up (a cold start).
    static let coldStart = 5.0

    func openByScheme(_ app: String) async -> Bool {
        let began = now()
        for url in AppNames.schemeURLs(app) {
            guard !appIsBackgrounded, !Task.isCancelled else { return false }
            // Not awaited: while iOS asks "Open in X?", open's answer waits for that tap, and the tap below never came
            // (a harness run hung 30 min on it, 2026-11-26). An app that isn't there answers false within the wait.
            let answer = OpenAnswer()
            UIApplication.shared.open(url, options: [:]) { answer.value = $0 }
            var away = (try? await waitForBackground(0.8)) ?? false
            if !away, answer.value == false { continue }
            // Still here: most likely iOS asks first. Said in the middle of the screen until the app leaves (a toast
            // went unseen under the take-off screen, Henry 2026-11-20).
            let hint = homeHint
            if !away { homeHint = Self.openPromptNote(app) }
            defer { homeHint = hint }
            // iOS asks "在“美团外卖”中打开？" for a scheme: the board taps 打开 / Open (Henry 2026-11-17: tapped by
            // hand each time). Only a prompt line that is just that word, read on the mirrored screen.
            schemePrompted = false
            if !away, await tapOpenPrompt() {
                schemePrompted = true
                away = (try? await waitForBackground(3)) ?? false
            }
            if !away { away = (try? await waitForBackground(1.2)) ?? false }
            // iOS took the URL (the app is there) and it is still starting: a cold start of a big app takes longer.
            // Given up at 2.4 s, JD came up after it, the Spotlight keys went into JD and the open failed
            // (2026-11-27, case 50)
            if !away, answer.value == true { away = (try? await waitForBackground(Self.coldStart)) ?? false }
            DebugLog.write(String(format: "open %@ by scheme: %@ (%.0f ms)", app, away ? "opened" : "did not leave", (now() - began) * 1000))
            Analytics.capture("app_left", ["method": "scheme", "away": away, "ms": Int((now() - began) * 1000)])
            return away
        }
        return false
    }

    /// Over Home while iOS asks "Open in “X”?" (only the first time a scheme opens that app), so the tap is no surprise.
    static func openPromptNote(_ app: String) -> String {
        String(localized: "The first time \(app) opens this way, iOS asks first: the agent taps Open.")
    }

    /// The system prompt that asks before another app opens: its 打开 / Open button, tapped by the board.
    static let openWords = ["打开", "Open", "開啟", "打開"]
    private func tapOpenPrompt() async -> Bool {
        guard board.connected, let frame = screen.frame, let image = Vision.image(frame) else { return false }
        let lines = await UITreeOCR.lines(image, whole: true)
        let size = CGSize(width: image.width, height: image.height)
        for word in Self.openWords {
            guard case .at(let x, let y) = TapText.find(word, in: lines.filter { $0.text.count <= word.count + 1 }, size: size)
            else { continue }
            DebugLog.write("open by scheme: iOS asks first; tapping \(word) at \(x) \(y)")
            do { try await pointer.tap(Double(x) / 1000, Double(y) / 1000) } catch { return false }
            return true
        }
        return false
    }

    private func waitForBackground(_ seconds: Double, stopOnBoardLoss: Bool = false) async throws -> Bool {
        let deadline = now() + seconds
        while !appIsBackgrounded {
            try Task.checkCancellation()
            if stopOnBoardLoss && !board.connected { return false }
            if now() > deadline { return false }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        try Task.checkCancellation()
        return true
    }
}

/// Why a run's start failed, for the `run_ended` event (phase startup): fixed words only, never an error's text, the
/// task or anything the user typed (2026-11-13: 42 startup failures in three days said no more than "failed").
enum StartupFailure {
    /// prepareAgent's steps after the run folder exists, in order.
    enum Step: String, CaseIterable {
        case stream, homeBar = "home_bar", leaveApp = "leave_app", firstFrame = "first_frame",
             trialClaim = "trial_claim", agentStart = "agent_start"
    }

    /// The board took the gestures over USB but none reached this iPhone (a computer, hub or charger in between).
    static var inputElsewhere: String {
        String(localized: "The board is plugged in by USB, but this iPhone isn't getting its input. Plug it straight into this iPhone (not a computer, hub or charger), tap Allow if iPhone asks about the accessory, then try again.")
    }

    static func kind(_ error: Error, cancelled: Bool, step: Step, boardConnected: Bool, status: BoardStatus?, mirroring: Bool,
                     inFront: Bool) -> String {
        if cancelled || error is CancellationError { return "cancelled" }
        if (error as? DeviceError)?.message == inputElsewhere { return "input_elsewhere" }
        if let trial = error as? TrialError { return trial.ownText ? "trial_refused" : "busy" }
        if !boardConnected { return "board_lost" }
        if status?.needsUSBHost == true { return "usb_off" }
        if !mirroring { return "mirroring_off" }
        if inFront, step == .leaveApp || step == .firstFrame { return "on_screen" }  // the app never left the front
        if error is URLError || (error as? DeviceError)?.message == "timeout" { return "timeout" }
        if step == .firstFrame { return "no_frame" }
        return "other"
    }
}

/// open(url)'s answer, set when iOS gives it (after the "Open in X?" prompt, if one is shown).
@MainActor private final class OpenAnswer { var value: Bool? }
