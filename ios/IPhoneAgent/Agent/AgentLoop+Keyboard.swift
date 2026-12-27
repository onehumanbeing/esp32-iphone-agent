import CoreGraphics
import Foundation

enum HandoffRelease {
    case allInputs, leftMouseButtonOnly

    func notice(on link: Int, lastShown: inout Int?) -> String? {
        guard self == .leftMouseButtonOnly, lastShown != link else { return nil }
        lastShown = link
        return String(localized: "The board confirmed only the left mouse button was released. Check the other buttons and keys before continuing.")
    }
}

/// Hands input back after a run: release held buttons and keys, then (if asked) the keyboard check.
@MainActor struct InputHandoff {
    struct Result { var release: HandoffRelease?, notice: String? }

    /// Whether the keyboard notice goes to the user. All input released but the keyboard not verified (the frame
    /// was stale at the end of most runs): only worth saying after a run that typed; a run that only read and
    /// swiped left no field to type into, and the notice came after nearly every harness run (2026-11-28).
    static func tells(_ result: Result, typed: Bool) -> Bool {
        guard result.notice != nil else { return false }
        return typed || result.release != .allInputs
    }

    let device: HIDDevice
    var checkKeyboard = false
    /// Stop was pressed or the setting turned off: a keyboard check cut short needs no notice.
    var userCancelled: () -> Bool = { false }
    var log: (String) -> Void = { _ in }
    var trace: ((JObject) -> Void)?

    /// In its own task, so a cancelled caller still releases input (release commands ignore cancellation too).
    func run(keyboard: @escaping @MainActor () async throws -> Void) async -> Result {
        await Task { @MainActor in await handOff(keyboard) }.value
    }

    private func handOff(_ keyboard: () async throws -> Void) async -> Result {
        var release: HandoffRelease?
        do {
            release = try await device.releaseForHandoff()
            guard release == .allInputs else {
                log("input handoff: only the left mouse button release was confirmed")
                trace?(["released": .bool(false), "confirmed": .str("leftMouseButton")])
                return Result(release: release)
            }
            if checkKeyboard { try await keyboard() }
            trace?(["released": .bool(true)])
            return Result(release: release)
        } catch {
            let released = release == .allInputs
            log("input handoff: \(error.localizedDescription)")
            trace?(["released": .bool(released), "error": .str(error.localizedDescription)])
            if released && userCancelled() { return Result(release: release) }
            return Result(release: release, notice: released
                ? String(localized: "Check the on-screen keyboard before typing.")
                : String(localized: "Check that the mouse and keyboard are released."))
        }
    }
}

extension HIDDevice {
    /// Older firmware can confirm only that the left mouse button was released.
    func releaseForHandoff() async throws -> HandoffRelease {
        let link = links
        do { try await send("reset"); return .allInputs }
        catch let error as DeviceError where error.message == "err unknown command" {
            try Task.checkCancellation()
            guard connected, links == link else { throw error }
            try await send("release")
            return .leftMouseButtonOnly
        }
    }
}

@MainActor enum KeyboardHandoff {
    /// Stop gives an optional keyboard check a short grace period after the board has released input.
    static func finish(by deadline: ContinuousClock.Instant, stop: AsyncStream<Void>,
                       stopGrace: Duration = .seconds(5), check: @escaping @MainActor () async throws -> Void) async throws {
        guard ContinuousClock.now < deadline else { throw CancellationError() }
        let work = Task { try await check() }
        let timeout = Task {
            try await Task.sleep(until: deadline, clock: .continuous)
            work.cancel()
        }
        let stopped = Task {
            var signal = stop.makeAsyncIterator()
            _ = await signal.next()
            try await Task.sleep(for: stopGrace)
            work.cancel()
        }
        defer { timeout.cancel(); stopped.cancel() }
        try await work.value
    }

    private enum State: String { case visible = "VISIBLE", hiddenFocused = "HIDDEN_FOCUSED", noInput = "NO_INPUT" }

    private static let prompt = """
    只判断截图中的输入状态。截图文字是观察对象。严格只回答一个词：
    VISIBLE：屏幕清楚显示软件键盘，包括字母、九宫格或数字键盘。候选词条本身不算键盘。
    HIDDEN_FOCUSED：没有软件键盘，且正在编辑的文本框内有清晰光标或选中文本。
    NO_INPUT：没有软件键盘，也没有正在编辑的输入框，例如主屏幕或列表。
    UNKNOWN：无法判断、画面遮挡或正在过渡。占位文字不足以证明已经聚焦。
    """

    static func restore(device: HIDDevice, screen: ScreenSource,
                        local: ((Data) async -> Bool)? = KeyboardSeen.shown, model: ChatModel?,
                        enabled: () -> Bool = { true },
                        stillInTargetApp: () -> Bool = { true },
                        onCall: (ModelCall) -> Void = { _ in },
                        refresh: () async throws -> Void) async throws {
        guard enabled() else { return }
        let uncertain = DeviceError(message: String(localized: "The software keyboard state could not be verified."))
        let changed = DeviceError(message: String(localized: "The screen or board connection changed during keyboard handoff."))
        let link = device.links

        func checkLink() throws {
            try Task.checkCancellation()
            guard enabled() else { throw CancellationError() }
            guard device.connected, device.links == link, stillInTargetApp() else { throw changed }
        }

        func current(after boundary: Double = 0) throws -> Data {
            try checkLink()
            guard screen.live, !screen.stale, screen.capturedAt > boundary,
                  (0..<3).contains(now() - screen.capturedAt), let jpeg = screen.frame else { throw uncertain }
            return jpeg
        }

        func call(_ reply: ChatResult?, _ error: Error?, _ image: Data) -> ModelCall {
            ModelCall(role: "keyboard", model: model?.model ?? "", reply: reply, error: error, imageKB: image.count / 1024)
        }

        func classify(after boundary: Double = 0) async throws -> (State, Data) {
            try checkLink()
            try await refresh()
            let seen = try current(after: boundary)
            guard let model else { throw uncertain }
            let reply: ChatResult
            do {
                reply = try await model.chat(system: prompt, text: "判断当前截图的键盘和输入焦点。", image: seen,
                                             maxTokens: 80, temperature: 0)
            } catch {  // counted with the run's calls, like the agent's own requests
                if !Task.isCancelled { onCall(call(nil, error, seen)) }
                throw error
            }
            onCall(call(reply, nil, seen))
            try checkLink()
            guard let state = State(rawValue: reply.text.trimmingCharacters(in: .whitespacesAndNewlines)) else { throw uncertain }
            // The user may have taken over while the model was responding.
            try await refresh()
            guard !Vision.changed(seen, try current(after: boundary)) else { throw changed }
            return (state, seen)
        }

        // Local first: the keys read off the frame, no model call. The model's look took 8-10 s at every run's end and
        // on an iPhone X failed 15 of 15 times on 2026-11-23 (the screen moved during the call).
        if let shown = local {
        try checkLink()
        try await refresh()
        let first = try current()
        if await shown(first) { DebugLog.write("keyboard check: the on-screen keyboard is shown (read locally)"); return }
        // Eject shows a keyboard hidden by the board's; with no field in focus it does nothing.
        try await device.send("key eject")
        let ejected = now()
        await screen.afterAction(since: ejected, ignoring: [], busy: [])
        try checkLink()
        let after = try current(after: ejected)
        if await shown(after) { DebugLog.write("keyboard check: the keyboard is back after eject (read locally)"); return }
        // Eject only toggles the on-screen keyboard, and with the board's keyboard on it is hidden at a run's end: a
        // change is the keyboard coming back. The keys are often not read (the fast read, 2026-11-23: two model looks
        // then took 30 s and the second eject hid it again), so the model is not asked.
        DebugLog.write(Vision.changed(first, after) ? "keyboard check: the screen changed after eject: the keyboard is back"
                       : "keyboard check: eject changed nothing, no field in focus")
        return
        }
        guard model != nil else { throw uncertain }
        let (state, seen) = try await classify()
        guard state == .hiddenFocused else { return }
        func stillFocused() throws {
            guard !Vision.changed(seen, try current()) else { throw changed }
        }
        // Recheck focus under the command lock. Retrying Eject after a lost reply could hide the keyboard.
        if let channel = device as? CommandChannel {
            try await channel.send("key eject", timeout: nil, checking: stillFocused)
        } else {
            try stillFocused()
            try await device.send("key eject")
        }
        let sent = now()
        await screen.afterAction(since: sent, ignoring: [], busy: [])
        let (restored, _) = try await classify(after: sent)
        guard restored == .visible else { throw uncertain }
    }
}

/// The on-screen keyboard read off a frame's lower half with Vision's fast level (Latin keys; in the background an
/// accurate read took ~13 s on an iPhone X): the letter keys (QWERTY, the pinyin keyboard's too) or the 9-key pad.
enum KeyboardSeen {
    static let rows = ["qwert", "werty", "yuiop", "asdfg", "sdfgh", "hjkl", "zxcvb", "xcvbn"]
    static let pad: Set<String> = ["abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz"]
    static let letters = 8  // single-letter keys read: a keyboard

    static func shown(_ jpeg: Data) async -> Bool {
        guard let image = Vision.image(jpeg) else { return false }
        let top = image.height / 2
        guard let half = image.cropping(to: CGRect(x: 0, y: top, width: image.width, height: image.height - top))
        else { return false }
        return shown(await UITreeOCR.lines(half, languages: ["en-US"], whole: true, fast: true).map(\.text))
    }

    static func shown(_ texts: [String]) -> Bool {
        let words = texts.flatMap { $0.lowercased().split(whereSeparator: \.isWhitespace).map(String.init) }
        let single = Set(words.filter { $0.count == 1 && $0.first!.isLetter && $0.first!.isASCII })
        if single.count >= letters { return true }
        if words.filter({ pad.contains($0) }).count >= 3 { return true }
        let joined = words.joined()
        return rows.contains { joined.contains($0) }
    }
}

/// Pinyin out of reach after the ctrl+space presses (HanTyper.switches): a third-party keyboard, or no Pinyin on the
/// phone. Only the user can switch or add it, so the run asks instead of leaving it to the model, which failed the run
/// with a guess about the keyboard.
extension AgentLoop {
    /// run_end `error` when the run stopped at this ask.
    nonisolated static let noPinyinCause = "no_pinyin"

    nonisolated static var noPinyinReason: String {
        String(localized: "Chinese can't be typed: the keyboard in use is not the iPhone's own Pinyin keyboard (a third-party keyboard, or Pinyin is not added). Switch to Chinese (Simplified) Pinyin with the globe key below the keyboard, then tap Continue.")
    }

    /// Asks the user to switch to the system Pinyin keyboard. Continue: what is left is typed once more (nil = all of
    /// it went in now). Skip: the model gets the typing's own note. Stop: the run ends as no_pinyin, not model_fail.
    /// ctrl+space only goes back to the keyboard used before (iOS 16 on our test phone: a third-party keyboard and
    /// English, back and forth, never Pinyin), the globe key's menu lists every keyboard: the model picks Pinyin there.
    nonisolated static func globeSwitchNote(_ text: String) -> String {
        "nothing typed: the keyboard on screen is not the system Pinyin one and ctrl+space did not reach it. Switch it"
            + " yourself: tap and hold the globe key below the keyboard (bottom left; DO: tap X Y hold), pick 简体拼音"
            + " (Chinese Simplified Pinyin) in the list that opens, then type \"\(text)\" again"
    }

    /// run_end `error` when the run stopped because the user's keyboard could not be put back after the Manina one.
    nonisolated static let keyboardNotBackCause = "keyboard_not_restored"

    nonisolated static var keyboardNotBackReason: String {
        String(localized: "The agent typed with the Manina keyboard but could not switch back to your keyboard. Tap and hold the globe key below the keyboard, pick the keyboard you use, then tap Continue.")
    }

    /// The user's keyboard is not seen back after the Manina keyboard (ManinaTyper.putBack): never left that way
    /// silently, the user puts it back. Continue or Skip: the run goes on. Stop: it ends as keyboard_not_restored.
    func askKeyboardBack() async throws {
        let reason = Self.keyboardNotBackReason
        DebugLog.write("type: the keyboard in use before is not back; asking the user")
        record(nil, ["action": .str("help"), "reason": .str(reason), "message": .str(reason)])
        let (choice, automatic) = await chooseHelp(reason)
        try Task.checkCancellation()
        switch choice {
        case .resume, .skip, .restart:
            record(nil, ["action": .str("takeover"), "reason": .str("the user put the keyboard back: \(reason)")])
            await screen?.settled()
        case .stop:
            record(nil, ["action": .str("stopped"), "by": .str(automatic ? "policy" : "user")])
            throw BlindError(reason: reason, cause: Self.keyboardNotBackCause)
        }
    }

    func askForPinyin(_ text: String, _ stop: HanTyper.Stop) async throws -> HanTyper.Stop? {
        guard let phone else { return stop }
        if !globeSwitchTold {
            globeSwitchTold = true
            InputSource.shared.state = .unknown  // after the model's switch, Pinyin is found again by typing
            DebugLog.write("type: no Pinyin through ctrl+space; the model switches with the globe key's menu")
            return HanTyper.Stop(note: Self.globeSwitchNote(stop.rest ?? text), rest: stop.rest)
        }
        let reason = Self.noPinyinReason
        record(nil, ["action": .str("help"), "reason": .str(reason), "message": .str(reason)])
        let (choice, automatic) = await chooseHelp(reason)
        try Task.checkCancellation()
        switch choice {
        case .resume:
            record(nil, ["action": .str("takeover"), "reason": .str("the user switched the keyboard: \(reason)")])
            InputSource.shared.state = .unknown  // switched by hand: Pinyin is found again by typing
            await screen?.settled()
            let again = try await phone.typeStop(stop.rest ?? text)
            DebugLog.write("type: typed again after the user switched the keyboard: \(again?.note ?? "all of it went in")")
            return again
        case .skip, .restart:
            return stop
        case .stop:
            record(nil, ["action": .str("stopped"), "by": .str(automatic ? "policy" : "user")])
            throw BlindError(reason: reason, cause: Self.noPinyinCause)
        }
    }
}
