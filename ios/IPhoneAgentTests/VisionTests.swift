import CoreGraphics
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import IPhoneAgent

/// Port of server/tests/test_vision.py, with the synthetic frames drawn by CoreGraphics.
final class VisionTests: XCTestCase {
    static let W = 498, H = 1080  // a mirrored iPhone frame
    var W: Double { Double(Self.W) }
    var H: Double { Double(Self.H) }

    /// A synthetic home screen: gradient background, optional button, pointer dot and checkmark.
    func screen(pointer: (Double, Double)? = nil, button: Bool = false, checked: Bool = false, island: Bool = false,
                spinner: Int? = nil) -> Data {
        let ctx = CGContext(data: nil, width: Self.W, height: Self.H, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.translateBy(x: 0, y: CGFloat(Self.H))  // draw with a top-left origin, like PIL
        ctx.scaleBy(x: 1, y: -1)
        func rgb(_ r: Int, _ g: Int, _ b: Int) -> CGColor {
            CGColor(red: CGFloat(r) / 255, green: CGFloat(g) / 255, blue: CGFloat(b) / 255, alpha: 1)
        }
        for y in 0..<Self.H {
            ctx.setFillColor(rgb(40, 60 + y / 10, 120))
            ctx.fill(CGRect(x: 0, y: y, width: Self.W, height: 1))
        }
        if button {
            ctx.setFillColor(rgb(250, 250, 250))
            ctx.fill(CGRect(x: 150, y: 400, width: 201, height: 201))
        }
        if island {  // the run's Live Activity label in the Dynamic Island, above the topMask line
            ctx.setFillColor(rgb(255, 255, 255))
            ctx.fill(CGRect(x: 120, y: 12, width: 260, height: 40))
        }
        if let spinner {  // something that animates by itself, e.g. a progress bar
            ctx.setFillColor(rgb(spinner, spinner, spinner))
            ctx.fill(CGRect(x: 300, y: 300, width: 120, height: 24))
        }
        if let (x, y) = pointer {
            ctx.setFillColor(rgb(200, 200, 200))
            ctx.fillEllipse(in: CGRect(x: x - 12, y: y - 12, width: 25, height: 25))
        }
        if checked {
            ctx.setStrokeColor(rgb(255, 149, 0))
            ctx.setLineWidth(4)
            ctx.addLines(between: [CGPoint(x: 430, y: 495), CGPoint(x: 438, y: 505), CGPoint(x: 452, y: 485)])
            ctx.strokePath()
        }
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, [kCGImageDestinationLossyCompressionQuality: 0.75] as CFDictionary)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    func p(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: x / W, y: y / H) }

    /// A list scrolled by a tenth of the screen: Vision.scroll finds the shift; a new screen or none is not a scroll.
    func testScrollIsFoundFromTheShift() {
        func list(_ offset: Int) -> Data {
            let ctx = CGContext(data: nil, width: Self.W, height: Self.H, bitsPerComponent: 8, bytesPerRow: 0,
                                space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
            ctx.translateBy(x: 0, y: CGFloat(Self.H))
            ctx.scaleBy(x: 1, y: -1)
            for y in 0..<Self.H {  // bands of unrelated grays (no period), moved up by `offset` pixels
                let k = UInt64((y + offset) / 18)
                let v = CGFloat((k &* 2_654_435_761 >> 7) % 256) / 255
                ctx.setFillColor(CGColor(gray: v, alpha: 1))
                ctx.fill(CGRect(x: 0, y: y, width: Self.W, height: 1))
            }
            let out = NSMutableData()
            let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil)!
            CGImageDestinationAddImage(dest, ctx.makeImage()!, [kCGImageDestinationLossyCompressionQuality: 0.8] as CFDictionary)
            CGImageDestinationFinalize(dest)
            return out as Data
        }
        let up = Vision.scroll(list(0), list(108))
        XCTAssertEqual(up ?? 0, 0.1, accuracy: 0.02)
        XCTAssertEqual(Vision.scroll(list(108), list(0)) ?? 0, -0.1, accuracy: 0.02)
        XCTAssertNil(Vision.scroll(list(0), list(0)), "nothing moved")
        XCTAssertNil(Vision.scroll(screen(), screen(button: true)), "a change in place is no scroll")
    }

    func testPointerMoveIsNotAScreenChange() {
        XCTAssertFalse(Vision.changed(screen(pointer: (260, 856)), screen(pointer: (272, 856)),
                                      ignore: [p(260, 856), p(272, 856)]))
    }

    func testNewContentIsAScreenChange() {
        XCTAssertTrue(Vision.changed(screen(pointer: (260, 856)), screen(pointer: (260, 856), button: true)))
    }

    func testOurIslandLabelAndPointerAreNotAChange() {
        // 2026-11-06 Duolingo: a tap under CHECK changed nothing, but "Look" -> "Tap" in the island read as a change
        XCTAssertFalse(Vision.changed(screen(pointer: (250, 960)), screen(pointer: (250, 960), island: true),
                                      ignore: [p(250, 960)]))
        XCTAssertFalse(Vision.changed(screen(pointer: (100, 300), island: true), screen(pointer: (400, 900)),
                                      ignore: [p(100, 300), p(400, 900)]))
    }

    func testMissingFrameCountsAsChanged() {
        XCTAssertTrue(Vision.changed(nil, screen()))
    }

    func testPointerIsFoundFromANudge() throws {
        let found = try XCTUnwrap(Vision.pointer(screen(pointer: (262, 856)), screen(pointer: (274, 856)),
                                                 near: CGPoint(x: 0.5, y: 0.8), shift: 12 / W))
        XCTAssertEqual(found.x * W, 262, accuracy: 3)
        XCTAssertEqual(found.y * H, 856, accuracy: 3)
    }

    func testPointerNotFoundWhenNothingMoved() {
        let frame = screen(pointer: (262, 856))
        XCTAssertNil(Vision.pointer(frame, frame, near: CGPoint(x: 0.5, y: 0.8), shift: 12 / W))
    }

    func testSmallCheckmarkCountsAsAChange() {
        XCTAssertTrue(Vision.changed(screen(pointer: (100, 500)), screen(pointer: (100, 500), checked: true)))
    }

    func testMaskedPointerMoveIsNotAChange() {
        XCTAssertFalse(Vision.changed(screen(pointer: (100, 500)), screen(pointer: (300, 500)),
                                      ignore: [p(100, 500), p(300, 500)]))
    }

    func testThePointerOutsideItsMasksIsNotAChange() {
        // drifted off its masks: where it was and where it is now are two round spots, not a result
        XCTAssertFalse(Vision.changed(screen(pointer: (100, 500)), screen(pointer: (300, 700))))
        XCTAssertFalse(Vision.changed(screen(), screen(pointer: (300, 700))))
        XCTAssertTrue(Vision.changed(screen(pointer: (100, 500)), screen(pointer: (300, 700), checked: true)))
    }

    func testSomethingThatMovedWhileTheModelLookedIsNotAResult() {
        let seen = screen(spinner: 230), ahead = screen(spinner: 90), after = screen(spinner: 160)
        let quiet = Vision.motion(seen, ahead)
        XCTAssertFalse(quiet.isEmpty)
        XCTAssertTrue(Vision.changed(seen, after))
        XCTAssertFalse(Vision.changed(seen, after, quiet: quiet))
        XCTAssertTrue(Vision.changed(seen, screen(checked: true, spinner: 160), quiet: quiet))  // a result elsewhere
    }

    func testABigChangeLeavesNothingQuiet() {
        XCTAssertTrue(Vision.motion(screen(), screen(button: true)).isEmpty)
        XCTAssertTrue(Vision.motion(screen(), screen()).isEmpty)
    }

    func testPointerFarFromTheTargetIsFoundWithAFullScreenSearch() throws {
        let before = screen(pointer: (354, 136)), after = screen(pointer: (366, 136))
        XCTAssertNil(Vision.pointer(before, after, near: CGPoint(x: 0.9, y: 0.1), shift: 12 / W))  // outside the window
        let found = try XCTUnwrap(Vision.pointer(before, after, near: CGPoint(x: 0.5, y: 0.5), shift: 12 / W,
                                                 reach: CGPoint(x: 0.5, y: 0.5)))
        XCTAssertEqual(found.x * W, 354, accuracy: 3)
        XCTAssertEqual(found.y * H, 136, accuracy: 3)
    }

    func testSomethingMovingByItselfIsNeverThePointer() throws {
        // a pointer-sized element that moves on its own (a clock hand) also moves during the nudge
        let base = screen(pointer: (250, 500)), before = screen(pointer: (262, 500)), after = screen(pointer: (274, 500))
        XCTAssertNotNil(Vision.pointer(before, after, near: CGPoint(x: 0.5, y: 0.46), shift: 12 / W))
        let quiet = Vision.motion(base, before)
        XCTAssertNil(Vision.pointer(before, after, near: CGPoint(x: 0.5, y: 0.46), shift: 12 / W, quiet: quiet))
        // what moved elsewhere leaves the real pointer findable
        let elsewhere = Vision.motion(screen(spinner: 230), screen(spinner: 90))
        let found = try XCTUnwrap(Vision.pointer(screen(pointer: (262, 856)), screen(pointer: (274, 856)),
                                                 near: CGPoint(x: 0.5, y: 0.8), shift: 12 / W, quiet: elsewhere))
        XCTAssertEqual(found.x * W, 262, accuracy: 3)
    }

    func testChangedAtLooksOnlyAroundThePoint() {
        let before = screen(), after = screen(button: true)  // the button covers x 150-351, y 400-601
        XCTAssertTrue(Vision.changed(before, after, at: CGPoint(x: 250 / W, y: 500 / H)))
        XCTAssertFalse(Vision.changed(before, after, at: CGPoint(x: 0.5, y: 0.9)))  // a tile elsewhere still there
        let moved = screen(pointer: (100, 900))
        XCTAssertFalse(Vision.changed(before, moved, at: CGPoint(x: 100 / W, y: 900 / H), ignore: [CGPoint(x: 100 / W, y: 900 / H)]))
        // frames that cannot be compared: the caller says what that means (a first tap goes ahead)
        XCTAssertTrue(Vision.changed(before, Data([1]), at: CGPoint(x: 0.5, y: 0.5)))
        XCTAssertFalse(Vision.changed(before, Data([1]), at: CGPoint(x: 0.5, y: 0.5), unknown: false))
        XCTAssertTrue(Vision.changed(before, after, at: CGPoint(x: 250 / W, y: 500 / H), unknown: false))
    }

    /// Issue #111: Vision's completion handler and a throwing `perform` both try to resume; only one may.
    func testOnceLetsExactlyOneCallerThrough() {
        let once = Vision.Once(), lock = NSLock()
        var wins = 0
        DispatchQueue.concurrentPerform(iterations: 64) { _ in
            if once.take() { lock.lock(); wins += 1; lock.unlock() }
        }
        XCTAssertEqual(wins, 1)
        XCTAssertFalse(once.take())
    }
}

/// An iPad's 1200 px frame is searched at 720 px (Vision.pointerWidth): still found, in the frame's fractions.
final class LargeFramePointerTests: XCTestCase {
    func testPointerIsFoundOnAnIPadFrame() throws {
        let w = 1200, h = 834
        func frame(_ x: Double) throws -> Data {
            let ctx = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                                              space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
            ctx.setFillColor(CGColor(red: 0.2, green: 0.3, blue: 0.5, alpha: 1))
            ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
            ctx.setFillColor(CGColor(red: 0.8, green: 0.8, blue: 0.8, alpha: 1))
            ctx.fillEllipse(in: CGRect(x: x - 12, y: Double(h) - 600 - 12, width: 25, height: 25))  // y 600 from the top
            let out = NSMutableData()
            let dest = try XCTUnwrap(CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil))
            CGImageDestinationAddImage(dest, try XCTUnwrap(ctx.makeImage()), [kCGImageDestinationLossyCompressionQuality: 0.75] as CFDictionary)
            XCTAssertTrue(CGImageDestinationFinalize(dest))
            return out as Data
        }
        let found = try XCTUnwrap(Vision.pointer(try frame(700), try frame(712), near: CGPoint(x: 0.6, y: 0.7),
                                                 shift: 12 / Double(w)))
        XCTAssertEqual(found.x * Double(w), 700, accuracy: 6)
        XCTAssertEqual(found.y * Double(h), 600, accuracy: 6)
    }

    /// An iPad's display is a 1200 px square, the same pixels either way round; the landscape one of its own shape stays
    /// as the alternative.
    func testIPadDisplayIsA1200Square() {
        XCTAssertTrue(DeviceCaps.padDisplay(nativeSize: CGSize(width: 1640, height: 2360)) == (1200, 1200))
        XCTAssertTrue(DeviceCaps.padDisplay(nativeSize: CGSize(width: 1640, height: 2360), square: false) == (1200, 834))  // 11", Air
        XCTAssertTrue(DeviceCaps.padDisplay(nativeSize: CGSize(width: 2360, height: 1640), square: false) == (1200, 834))  // either way
        XCTAssertTrue(DeviceCaps.padDisplay(nativeSize: CGSize(width: 2064, height: 2752), square: false) == (1200, 900))  // 13" Pro
        XCTAssertTrue(DeviceCaps.phoneDisplay == (480, 1040))
    }

    /// matchMirrorDisplay on an iPhone: only a display an iPad left (square or landscape) goes back to the default.
    func testIPhoneResetsOnlyAnIPadsDisplay() {
        XCTAssertTrue(DeviceCaps.iPadsDisplay(w: 1200, h: 1200))
        XCTAssertTrue(DeviceCaps.iPadsDisplay(w: 1200, h: 834))
        XCTAssertFalse(DeviceCaps.iPadsDisplay(w: 480, h: 1040))
        XCTAssertFalse(DeviceCaps.iPadsDisplay(w: 720, h: 1560))
    }
}

extension VisionTests {
    /// A page: a title bar near the top, a carousel image, timers lower down. `blocks`: (y from, y to, gray).
    private func page(_ blocks: [(Double, Double, Double)]) -> Data {
        let ctx = CGContext(data: nil, width: Self.W, height: Self.H, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.setFillColor(CGColor(gray: 0.95, alpha: 1)); ctx.fill(CGRect(x: 0, y: 0, width: W, height: H))
        for (from, to, g) in blocks {  // CoreGraphics' y goes up: flip to screen fractions
            ctx.setFillColor(CGColor(gray: g, alpha: 1))
            ctx.fill(CGRect(x: 0.1 * W, y: (1 - to) * H, width: 0.8 * W, height: (to - from) * H))
        }
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    /// Back is judged by the top bar: timers or a carousel changing lower down are a back that did nothing.
    func testABackIsTakenOnlyWhenTheTopBarOrMostOfTheScreenChanges() {
        let detail = page([(0.07, 0.11, 0.2), (0.14, 0.50, 0.4), (0.70, 0.72, 0.1)])
        let timersTicked = page([(0.07, 0.11, 0.2), (0.14, 0.50, 0.4), (0.70, 0.72, 0.6)])
        let carouselSlid = page([(0.07, 0.11, 0.2), (0.14, 0.50, 0.75), (0.70, 0.72, 0.1)])
        let list = page([(0.07, 0.11, 0.7), (0.20, 0.30, 0.3), (0.40, 0.90, 0.6)])
        XCTAssertFalse(Vision.backTaken(detail, timersTicked))
        XCTAssertFalse(Vision.backTaken(detail, carouselSlid))
        XCTAssertTrue(Vision.backTaken(detail, list), "the title bar changed")
        XCTAssertTrue(Vision.backTaken(detail, page([(0.12, 0.98, 0.1)])), "most of the screen changed")
        XCTAssertTrue(Vision.backTaken(detail, nil), "frames that cannot be compared: taken, nothing tapped blind")
        XCTAssertEqual(pointerPath(["action": .str("back")]), [CGPoint(x: 0.005, y: 0.68), CGPoint(x: 0.6, y: 0.68)])
    }
}

/// The pointer on a black page (Clock, Calculator): a gray-28 disc on gray 1, measured on our test phone's mirrored
/// screen. The strong search missed it and the touch check stopped a run whose tap had worked.
final class FaintPointerTests: XCTestCase {
    static let w = 720, h = 1560

    func frame(background: CGFloat, disc: CGFloat, at x: Double?, y: Double = 1448) throws -> Data {
        let (w, h) = (Self.w, Self.h)
        let ctx = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                                          space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
        // RGB, not CGColor(gray:): a gray color space lifts dark values on the way into the RGB frame
        ctx.setFillColor(CGColor(red: background / 255, green: background / 255, blue: background / 255, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        if let x {
            ctx.setFillColor(CGColor(red: disc / 255, green: disc / 255, blue: disc / 255, alpha: 1))
            ctx.fillEllipse(in: CGRect(x: x - 18, y: Double(h) - y - 18, width: 36, height: 36))
        }
        let out = NSMutableData()
        let dest = try XCTUnwrap(CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil))
        CGImageDestinationAddImage(dest, try XCTUnwrap(ctx.makeImage()), [kCGImageDestinationLossyCompressionQuality: 0.75] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return out as Data
    }

    /// 21 drawn reads back as gray 27 on gray 1 in the frame (the test host's color matching lifts dark grays).
    func testThePointerOnABlackPageIsFound() throws {
        let shift = 15 / Double(Self.w)
        let found = try XCTUnwrap(Vision.pointer(try frame(background: 1, disc: 21, at: 637),
                                                 try frame(background: 1, disc: 21, at: 652),
                                                 near: CGPoint(x: 0.885, y: 0.928), shift: shift))
        XCTAssertEqual(found.x * Double(Self.w), 637, accuracy: 4)
        XCTAssertEqual(found.y * Double(Self.h), 1448, accuracy: 4)
    }

    func testThePointerOnAMidGrayPageIsFound() throws {
        let found = try XCTUnwrap(Vision.pointer(try frame(background: 128, disc: 104, at: 360, y: 800),
                                                 try frame(background: 128, disc: 104, at: 375, y: 800),
                                                 near: CGPoint(x: 0.5, y: 0.5), shift: 15 / Double(Self.w)))
        XCTAssertEqual(found.x * Double(Self.w), 360, accuracy: 4)
    }

    /// The faint search finds nothing where nothing moved: a black page stays "not seen" without the pointer.
    func testABlackPageWithoutThePointerFindsNothing() throws {
        let a = try frame(background: 1, disc: 28, at: nil), b = try frame(background: 2, disc: 28, at: nil)
        XCTAssertNil(Vision.pointer(a, b, near: CGPoint(x: 0.5, y: 0.5), shift: 15 / Double(Self.w),
                                    reach: CGPoint(x: 0.5, y: 0.5)))
    }
}

/// Home Screen edit-mode icon jiggle (±1.5° in-place micro-oscillation across 20+ icons) settles quickly without
/// marking StepWaits.moving, while single controls, pointers and real icon displacements still count as motion.
final class MicroOscillationTests: XCTestCase {
    private func homeGridFrame(angleDegrees: Double, movedFirstIconTo: (Double, Double)? = nil,
                               modalShown: Bool = false) -> Data {
        let w = 480, h = 1040
        let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.translateBy(x: 0, y: CGFloat(h))
        ctx.scaleBy(x: 1, y: -1)
        ctx.setFillColor(CGColor(red: 0.08, green: 0.11, blue: 0.18, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        let rad = CGFloat(angleDegrees * .pi / 180.0)
        for row in 0..<5 {
            for col in 0..<4 {
                let idx = row * 4 + col
                var cx = 72.0 + Double(col) * 112.0
                var cy = 148.0 + Double(row) * 144.0
                if idx == 0, let moved = movedFirstIconTo {
                    (cx, cy) = moved
                }
                let sign: CGFloat = (idx % 2 == 0) ? 1 : -1
                ctx.saveGState()
                ctx.translateBy(x: CGFloat(cx), y: CGFloat(cy))
                ctx.rotate(by: rad * sign)
                let c = CGFloat(170 + (idx * 17) % 80) / 255.0
                ctx.setFillColor(CGColor(red: c, green: 0.72, blue: 0.92, alpha: 1))
                ctx.fill(CGRect(x: -34, y: -34, width: 68, height: 68))
                ctx.restoreGState()
            }
        }
        if modalShown {
            ctx.setFillColor(CGColor(red: 0.95, green: 0.95, blue: 0.97, alpha: 1))
            ctx.fill(CGRect(x: 70, y: 340, width: 340, height: 260))
        }
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, [kCGImageDestinationLossyCompressionQuality: 0.85] as CFDictionary)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    func testJigglingHomeScreenIsClassifiedAsMicroOscillationButRealTransitionsAreNot() {
        let jiggleA = homeGridFrame(angleDegrees: -1.5)
        let jiggleB = homeGridFrame(angleDegrees: 1.5)
        XCTAssertTrue(Vision.changed(jiggleA, jiggleB), "raw pixel diff sees 20 icon edge rings")
        XCTAssertTrue(Vision.isMicroOscillation(jiggleA, jiggleB), "in-place ±1.5° jiggle has zero macro-grid ΔL > 16")

        let dragged = homeGridFrame(angleDegrees: 1.5, movedFirstIconTo: (296, 436))
        XCTAssertFalse(Vision.isMicroOscillation(jiggleA, dragged), "an icon moving to another slot changes macro luminance")

        let modal = homeGridFrame(angleDegrees: 1.5, modalShown: true)
        XCTAssertFalse(Vision.isMicroOscillation(jiggleA, modal), "a folder or alert opening is never micro-oscillation")

        let vt = VisionTests()
        XCTAssertFalse(Vision.isMicroOscillation(vt.screen(), vt.screen(checked: true)),
                       "a single small checkmark (< 6 patches) is never treated as jiggle")
    }

    @MainActor func testJigglingHomeScreenSettlesFastWithoutDisablingLookAhead() async {
        StepWaits.reset()
        StepWaits.movingSteps = 0
        StepWaits.lastMoving = -1000
        let feed = VideoFeed()
        let f1 = homeGridFrame(angleDegrees: -1.5)
        let f2 = homeGridFrame(angleDegrees: 1.5)
        feed.show(f1, width: 480, height: 1040)
        let ticker = Task { @MainActor in
            var toggle = false
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 90_000_000)
                toggle.toggle()
                feed.show(toggle ? f2 : f1, width: 480, height: 1040)
            }
        }
        defer { ticker.cancel(); StepWaits.reset(); StepWaits.movingSteps = 0 }
        let t0 = Date()
        let stood = await feed.settled(quiet: 0.25, least: 0.15, most: 1.5, ignoring: [CGPoint(x: 0.5, y: 0.5)])
        let elapsed = Date().timeIntervalSince(t0)
        XCTAssertTrue(stood, "jiggle settles instead of hitting the 1.5 s cap")
        XCTAssertLessThan(elapsed, 0.85)
        XCTAssertFalse(StepWaits.moving, "LookAhead remains active during Home Screen jiggle")
    }
}
