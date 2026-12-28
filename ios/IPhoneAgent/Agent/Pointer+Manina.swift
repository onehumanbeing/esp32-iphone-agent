import CoreGraphics
import Foundation
import UIKit

/// Whether the Manina keyboard can take the agent's text: on in Settings › Keyboards (iOS's own list of the user's
/// keyboards, read from the global defaults; unreadable = not known) and with Full Access, which the keyboard
/// reports itself through the App Group (without it iOS gives the keyboard no shared container, so nothing comes).
enum KeyboardAvailability {
    static var keyboardID: String { (Bundle.main.bundleIdentifier ?? "") + ".keyboard" }

    /// nil: iOS did not say which keyboards are on.
    static func listed(_ keyboards: Any? = UserDefaults.standard.object(forKey: "AppleKeyboards"), id: String = keyboardID) -> Bool? {
        guard let list = keyboards as? [String] else { return nil }
        return list.contains(id)
    }

    /// On (or not known to be off) and Full Access reported by the keyboard at least once.
    static func ready(listed: Bool? = listed(), state: KeyboardBridge.State? = KeyboardBridge.read(KeyboardBridge.State.self, KeyboardBridge.stateKey)) -> Bool {
        !harnessOff && listed != false && state?.fullAccess == true
    }

    /// Harness builds only (-manina-keyboard off): the agent types the old way with the keyboard still on, for A/B runs.
    static let harnessOffKey = "harnessManinaKeyboardOff"
    static var harnessOff: Bool {
        #if DEBUG || HARNESS
        return UserDefaults.standard.bool(forKey: harnessOffKey)
        #else
        return false
        #endif
    }
}

extension Pointer {
    /// Where the globe key is held, as screen fractions; nil where it is not known (the iPad, iPhones with a Home
    /// button, whose globe sits in the keyboard's own bottom row): those type the old way.
    static func globeSpot(aspect: Double, pad: Bool = DeviceKind.isPad) -> CGPoint? {
        guard !pad, aspect < 0.5 else { return nil }  // Face ID iPhones: the globe under the keyboard, bottom left
        return CGPoint(x: 0.114, y: 0.95)
    }
    /// The globe menu's column (its rows are centered there).
    static let menuColumn = 0.3

    /// The Manina keyboard can be tried here: on with Full Access, a live screen and a known globe key.
    var typesAnyScript: Bool {
        guard let screen, screen.live else { return false }
        #if HANDSY_STORE
        if HandsyProRuntime.shared.supportsUnicodeHID { return true }
        #endif
        return KeyboardAvailability.ready() && Self.globeSpot(aspect: screen.aspect) != nil
    }

    /// Types `text` through the Manina keyboard (ManinaTyper); nil when it can't be tried here (no live screen,
    /// no known globe spot): the caller types the old way.
    func typeThroughManina(_ text: String) async throws -> ManinaTyper.Outcome? {
        guard let typer = maninaTyper() else { return nil }
        let started = Date()
        let outcome = try await typer.type(text)
        log(String(format: "type: Manina keyboard %@ in %.1f s (%d chars)", "\(outcome)", -started.timeIntervalSinceNow, text.count))
        KeyboardBridge.takeEvents().forEach { log("keyboard: \($0)") }
        switch outcome {
        case .typed(true), .skipped(_, true): maninaMenu = nil
        default: break  // left up: switched back after the run (restoreKeyboardAfterManina)
        }
        return outcome
    }

    private func maninaTyper() -> ManinaTyper? {
        guard let screen, screen.live, KeyboardAvailability.ready(), let globe = Self.globeSpot(aspect: screen.aspect) else { return nil }
        var typer = ManinaTyper(
            enabled: { true },
            showing: { await ManinaKeyboardLink.ping(timeout: 0.3)?.visible == true },
            openMenu: { [self] in try await globeMenu(at: globe) },
            reveal: { [self] in try await revealKeyboard() },
            pick: { [self] y in try await tap(Self.menuColumn, y) },
            insert: { await ManinaKeyboardLink.insert($0).map { $0.ms >= 0 } ?? false })
        typer.log = { [weak self] in self?.log($0) }
        typer.switched = { [weak self] in self?.maninaMenu = $0 }
        typer.tapGlobe = { [self] in try await tap(globe.x, globe.y) }
        typer.look = { [self] in await keyboardLook() }
        typer.field = { [self] in try await fieldFocused() }
        return typer
    }

    /// The keyboard's bottom row in a frame captured from now on, once the screen stood still.
    private func keyboardLook() async -> KeyboardLook? {
        guard let screen else { return nil }
        let asked = now()
        await screen.settled(quiet: 0.2, least: 0.3, most: 1.2)
        let jpeg = await screen.fresh(since: asked, timeout: 1.0)
        return jpeg.flatMap(Vision.image).flatMap(KeyboardLook.init)
    }

    /// Holds the globe key and reads the menu: its highlighted row, and the Manina row by a fast read of its name.
    private func globeMenu(at globe: CGPoint) async throws -> ManinaTyper.Menu? {
        guard let screen else { return nil }
        try await longPress(globe.x, globe.y)
        let released = now()
        await screen.settled(quiet: 0.2, least: 0.3, most: 1.2)
        var image: CGImage?
        // only frames captured after the hold: an older one can show the menu before (with the row just picked drawn
        // blue) or no menu at all
        let current = await ManinaTyper.poll(within: ManinaTyper.menuWait, {
            image = await screen.fresh(since: released, timeout: 0).flatMap(Vision.image)
            return image.flatMap { ManinaTyper.highlighted($0) }
        }, next: { _ = await screen.fresh(since: now(), timeout: 0.5) })
        guard let image, let current else { return nil }
        let middle = (current.lowerBound + current.upperBound) / 2
        let words = await UITreeOCR.lines(image, fast: true)
        return ManinaTyper.Menu(current: middle, manina: ManinaTyper.maninaRow(words, width: image.width, height: image.height, near: middle))
    }

    /// An on-screen keyboard hidden by the board's (no keys on the frame): eject shows it again. Not sent when keys
    /// are read, since eject would hide a keyboard that is up.
    /// Is a text field in focus? A keyboard read on screen: yes. Else eject (it shows a keyboard the board's own hid,
    /// and with no field in focus does nothing): a keyboard read now, yes; the screen unchanged, no. Changed without
    /// keys read (a keyboard the fast read does not know, shown or hidden by it): eject again, as it was, and nil.
    private func fieldFocused() async throws -> Bool? {
        guard let screen, let before = screen.frame else { return nil }
        if await KeyboardSeen.shown(before) { return true }
        let sent = now()
        try await device.send("key eject")
        _ = await screen.fresh(since: sent, timeout: 1.0)
        await screen.settled(quiet: 0.2, least: 0.4, most: 1.5)
        guard let after = screen.frame else { return nil }
        if await KeyboardSeen.shown(after) { return true }
        guard await Vision.off({ Vision.changed(before, after) }) else { return false }
        try await device.send("key eject")
        await screen.settled(quiet: 0.2, least: 0.4, most: 1.5)
        return nil
    }

    private func revealKeyboard() async throws -> Bool {
        guard let screen, let before = screen.frame, !(await KeyboardSeen.shown(before)) else { return false }
        try await device.send("key eject")
        await screen.settled(quiet: 0.2, least: 0.4, most: 1.5)
        guard let after = screen.frame else { return false }
        return await KeyboardSeen.shown(after)
    }

    /// After a run: a switch back that failed during it is tried once more, from the menu as first seen, while a
    /// keyboard is on screen (with none, the globe is not there to hold).
    func restoreKeyboardAfterManina() async {
        guard let menu = maninaMenu, let typer = maninaTyper() else { return }
        maninaMenu = nil
        let up = await typer.showing()
        var keys = up
        if !keys, let frame = screen?.frame { keys = await KeyboardSeen.shown(frame) }
        guard keys else {
            return log("type: after the run, no keyboard on screen to switch back with")
        }
        let back = (try? await typer.putBack(menu, maninaUp: up)) ?? false
        log("type: after the run, the keyboard in use before \(back ? "is back" : "could not be put back")")
    }
}
