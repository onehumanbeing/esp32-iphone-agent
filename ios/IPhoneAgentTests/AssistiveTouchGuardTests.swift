import XCTest
@testable import IPhoneAgent

final class AssistiveTouchGuardTests: XCTestCase {
    let size = CGSize(width: 1000, height: 2000)

    func testTheMenuIsSeenByTwoOfItsItemsMidScreen() {
        let menu: [(text: String, box: [Int])] = [("通知中心", [300, 800, 450, 840]), ("主屏幕", [500, 1100, 620, 1140]),
                                                  ("设备", [700, 1100, 780, 1140])]
        XCTAssertTrue(AssistiveTouchGuard.menuShown(menu, size: size))
        XCTAssertTrue(AssistiveTouchGuard.menuShown([("Home", [500, 1000, 600, 1040]), ("Control Center", [200, 1000, 400, 1040])], size: size))
        // one word alone, or the words at the top or bottom edge (a tab bar's 首页 / a settings row), is not the menu
        XCTAssertFalse(AssistiveTouchGuard.menuShown([("设备", [500, 1000, 600, 1040])], size: size))
        XCTAssertFalse(AssistiveTouchGuard.menuShown([("Home", [100, 1900, 200, 1950]), ("Device", [400, 1900, 500, 1950])], size: size))
    }

    func testOnlyEdgeTapsAreChecked() {
        XCTAssertTrue(AssistiveTouchGuard.nearEdge(910, 487))
        XCTAssertTrue(AssistiveTouchGuard.nearEdge(60, 80))
        XCTAssertFalse(AssistiveTouchGuard.nearEdge(500, 500))
    }

    func testATapOnAHitSpotIsHeldWithAWayAround() {
        let hits = [CGPoint(x: 910, y: 487)]
        let held = AssistiveTouchGuard.held(890, 470, hits: hits)
        XCTAssertTrue(held?.hasPrefix("not tapped: 890, 470 is on the AssistiveTouch button") == true, held ?? "")
        XCTAssertTrue(held?.contains("swipe the content") == true)
        XCTAssertNil(AssistiveTouchGuard.held(700, 470, hits: hits))
        XCTAssertNil(AssistiveTouchGuard.held(910, 487, hits: []))  // spots of earlier runs are not guarded
    }

    /// 2026-12-03: the button sat on Phone's Contacts tab; a tab bar does not scroll, so the tap goes and the button
    /// is dragged aside from where it was hit instead.
    func testATapInTheBottomBarIsNotHeld() {
        let hits = [CGPoint(x: 497, y: 943)]
        XCTAssertNil(AssistiveTouchGuard.held(500, 945, hits: hits))
        XCTAssertTrue(AssistiveTouchGuard.bar(945))
        XCTAssertFalse(AssistiveTouchGuard.bar(487))
    }
}

@MainActor final class AssistiveSkipTests: XCTestCase {
    private func solidOrMenuFrame(menuBox: Bool, topBarChanged: Bool = false) -> Data {
        let w = 360, h = 640
        let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        ctx.translateBy(x: 0, y: CGFloat(h))
        ctx.scaleBy(x: 1, y: -1)
        ctx.setFillColor(CGColor(red: 0.92, green: 0.92, blue: 0.94, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        if topBarChanged {
            ctx.setFillColor(CGColor(red: 0.2, green: 0.45, blue: 0.9, alpha: 1))
            ctx.fill(CGRect(x: 0, y: 44, width: w, height: 48))
        }
        if menuBox {
            ctx.setFillColor(CGColor(red: 0.15, green: 0.15, blue: 0.18, alpha: 1))
            ctx.fill(CGRect(x: 84, y: 196, width: 192, height: 240))
        }
        let out = NSMutableData()
        let dest = CGImageDestinationCreateWithData(out, "public.jpeg" as CFString, 1, nil)!
        CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
        CGImageDestinationFinalize(dest)
        return out as Data
    }

    func testDirectTouchSkipsAssistiveButtonAndMenuChecksInZeroMs() async throws {
        let screen = FakeScreen()
        screen.frame = solidOrMenuFrame(menuBox: true)
        let phone = FakeGestures()
        phone.directTouch = true
        let agent = AgentLoop(phone: phone, screen: screen, actor: FakeModel { _ in "" }, planner: nil, trace: nil)
        agent.steps = [["action": .str("tap"), "x": .int(920), "y": .int(500)]]

        let t0 = Date()
        try await agent.moveAssistiveButton(awayFrom: CGPoint(x: 0.92, y: 0.5))
        let closed = try await agent.closedAssistiveMenu(seen: solidOrMenuFrame(menuBox: false))
        let elapsedMs = Date().timeIntervalSince(t0) * 1000
        XCTAssertFalse(closed)
        XCTAssertLessThan(elapsedMs, 15.0)
    }

    func testUnseenAssistiveButtonOnlyReadsMenuAfterAnEdgeTapAndCenterFastCheckGatesEdgeOCR() async throws {
        let screen = FakeScreen()
        let base = solidOrMenuFrame(menuBox: false, topBarChanged: false)
        let topOnly = solidOrMenuFrame(menuBox: false, topBarChanged: true)
        let centerMenu = solidOrMenuFrame(menuBox: true, topBarChanged: false)

        XCTAssertFalse(AssistiveTouchGuard.centerMenuRegionChanged(before: base, after: topOnly),
                       "a header or tab change leaves the center menu region untouched")
        XCTAssertTrue(AssistiveTouchGuard.centerMenuRegionChanged(before: base, after: centerMenu),
                      "an expanded AssistiveTouch menu changes the center region")

        let agent = AgentLoop(phone: FakeGestures(), screen: screen, actor: FakeModel { _ in "" }, planner: nil, trace: nil)
        XCTAssertFalse(agent.shouldReadScreenForAssistiveMenu(), "no prior edge tap -> never run full-screen menu OCR")
        agent.steps = [["action": .str("tap"), "x": .int(500), "y": .int(500)]]
        XCTAssertFalse(agent.shouldReadScreenForAssistiveMenu(), "center tap -> never run full-screen menu OCR")
        agent.steps = [["action": .str("tap"), "x": .int(940), "y": .int(500)]]
        XCTAssertTrue(agent.shouldReadScreenForAssistiveMenu(), "edge tap -> allowed to check for open menu")

        // Edge tap that only changed top navigation bar returns false without full-screen accurate OCR
        screen.frame = topOnly
        agent.steps = [["action": .str("tap"), "x": .int(60), "y": .int(70)]]
        let closed = try await agent.closedAssistiveMenu(seen: base)
        XCTAssertFalse(closed)
    }
}
