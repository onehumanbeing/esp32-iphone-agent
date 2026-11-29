import SwiftUI
import XCTest
@testable import IPhoneAgent

/// Draws Check Up's states to PNGs (CHECKUP_SHOTS=dir) for a look at the layout; asserts only that they draw.
@MainActor final class HealthCheckRenderTests: XCTestCase {
    func testTheStatesDraw() throws {
        var s = BoardStatus(); (s.hidm, s.usb, s.hid, s.ap) = ("ble", "off", "ok", "streaming")
        var f = HealthCheck.Facts()
        (f.boardChecked, f.connected, f.status, f.calibrated, f.frames, f.pointer, f.model) = (true, true, s, true, true, .some(.unseen), true)
        var ok = f; ok.pointer = .some(.seen)
        var midway = f; (midway.frames, midway.pointer, midway.model) = (true, nil, nil)
        let states: [(String, HealthCheck.Facts, Bool, Bool)] = [
            ("problem", f, false, false), ("problem-open", f, false, true), ("all-ok", ok, false, false), ("checking", midway, true, false)]
        let dir = ProcessInfo.processInfo.environment["CHECKUP_SHOTS"].map { URL(fileURLWithPath: $0) }
        for (name, facts, running, open) in states {
            for scheme in [ColorScheme.light, .dark] {
                let view = HealthCheckContent(rows: HealthCheck.rows(facts), verdict: running ? nil : HealthCheck.verdict(facts),
                                              running: running, reportLine: nil, fix: { _ in }, again: {}, send: {},
                                              scrolls: false, fineOpen: open)
                    .frame(width: 390).environment(\.colorScheme, scheme)
                let renderer = ImageRenderer(content: view)
                renderer.scale = 3
                let image = try XCTUnwrap(renderer.uiImage, name)
                if let dir, let png = image.pngData() {
                    try png.write(to: dir.appendingPathComponent("checkup-\(name)-\(scheme == .dark ? "dark" : "light").png"))
                }
            }
        }
    }
}
