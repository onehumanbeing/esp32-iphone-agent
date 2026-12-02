import XCTest
@testable import IPhoneAgent

/// A phone whose screen changes a little (the caption moves) after each tap or swipe, as a video feed or a long
/// list does: every gesture reads as "changed", none as a big change.
@MainActor private final class FeedPhone: Gestures {
    let device: HIDDevice = FakeDevice()
    let screen: FakeScreen
    private var caption = false
    private(set) var taps = 0, swipes = 0
    init(_ screen: FakeScreen) { self.screen = screen; draw() }
    /// A mirrored video feed: the video area looks the same from item to item (one dark block); a swipe brings the
    /// next item, whose only visible change is its caption line. Two swipes on, the screen looks as it did.
    private func draw() {
        let size = CGSize(width: 180, height: 390)
        screen.frame = UIGraphicsImageRenderer(size: size).image { ctx in
            UIColor.white.setFill(); ctx.fill(CGRect(origin: .zero, size: size))
            UIColor.black.setFill(); ctx.fill(CGRect(x: 18, y: 60, width: 144, height: 220))
            ctx.fill(CGRect(x: 18, y: caption ? 300 : 330, width: caption ? 120 : 80, height: 8))
        }.jpegData(compressionQuality: 0.9)!
    }
    func tap(_ x: Double, _ y: Double, aim: Bool) async throws { taps += 1; caption.toggle(); draw() }
    func clickAgain() async throws {}
    func longPress(_ x: Double, _ y: Double) async throws {}
    func pressDrag(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double) async throws {}
    func switchApp() async throws {}
    func swipe(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double, hold: Bool) async throws { swipes += 1; caption.toggle(); draw() }
    func drag(_ points: [CGPoint], hold: Bool) async throws {}
    func type(_ text: String) async throws -> String? { nil }
    func key(_ combo: String) async throws {}
    func goHome(again: Bool) async throws {}
    func openApp(_ name: String) async throws -> OpenResult { .opened }
    func goBack() async throws {}
    func reset() async throws {}
}

@MainActor final class LongPartTests: XCTestCase {
    private func ai(_ goal: String, budget: Int? = nil) -> Replay.Step {
        var a: JObject = ["action": .str("ai"), "goal": .str(goal)]
        if let budget { a["budget"] = .int(budget) }
        return .init(action: a, sure: true, frame: nil)
    }

    /// 2026-12-02: a saved task's "watch TikTok for 15 minutes" part was cut at 12 rounds (~3 min) and called a
    /// model failure. A part with no budget of its own goes on while the screen moves.
    func testAPartWithoutABudgetGoesPastTwelveRounds() async {
        let screen = FakeScreen()
        let phone = FeedPhone(screen)
        let model = FakeModel { n in
            n <= 15 ? "THINK: next one\nDO: tap \(100 + (n % 8) * 100) \(200 + (n % 5) * 120)" : "THINK: watched long enough\nDO: done watched"
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil)
        agent.replay = Replay(steps: [ai("Watch the feed and like the listed creators")])
        await agent.run()
        XCTAssertFalse(agent.steps.contains { ($0["reason"]?.str ?? "").hasPrefix("part not done") }, "\(agent.steps.compactMap { $0["reason"]?.str })")
        XCTAssertGreaterThanOrEqual(phone.taps, 15)
        XCTAssertTrue(agent.steps.contains { $0["action"] == .str("ai done") })
    }

    /// A budget an intent's author gave (a call's parts) still ends the part.
    func testAnAuthorsBudgetStillEndsThePart() async {
        let screen = FakeScreen()
        let phone = FeedPhone(screen)
        let model = FakeModel { n in "THINK: again\nDO: tap \(100 + n * 90) 500" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: model, planner: model, trace: nil)
        agent.replay = Replay(steps: [ai("Close the panel", budget: 3)])
        await agent.run()
        XCTAssertTrue(agent.steps.contains { $0["reason"]?.str == "part not done in 3 steps: Close the panel" })
    }

    /// Douyin 2026-12-02: "double tap the video, swipe up" for five videos was held as back and forth (A, B, A, B)
    /// after the third video: the mirrored feed looks alike from video to video, so the screens matched. A swipe up
    /// that changed the screen goes on to new content; it does not undo the tap.
    func testLikeThenSwipeUpIsNotBackAndForth() {
        let tap: JObject = ["action": .str("tap"), "x": .int(500), "y": .int(500), "changed": .bool(true)]
        let up: JObject = ["action": .str("swipe"), "x1": .int(500), "y1": .int(850), "x2": .int(500), "y2": .int(150), "changed": .bool(true)]
        XCTAssertNil(LoopGuard.repeated([up], after: [tap, up, tap], sameScreen: { _, _ in true }))
        // a tap that opens a sheet and a swipe down that closes it, again and again, is still held
        let down: JObject = ["action": .str("swipe"), "x1": .int(500), "y1": .int(300), "x2": .int(500), "y2": .int(900), "changed": .bool(true)]
        XCTAssertNotNil(LoopGuard.repeated([down], after: [tap, down, tap], sameScreen: { _, _ in true }))
        // a swipe up that changed nothing (a list's end) is not new content
        var stuck = up; stuck["changed"] = .bool(false)
        XCTAssertNotNil(LoopGuard.repeated([stuck], after: [tap, stuck, tap], sameScreen: { _, _ in true }))
    }

    /// Calls: Control Center's buttons are found by name unless someone marked their spots.
    func testCallButtonsAreFoundByNameByDefault() {
        UserDefaults.standard.removeObject(forKey: "callTestCaptions")
        UserDefaults.standard.removeObject(forKey: "callTestSpeech")
        XCTAssertNil(Calls.spots.captions)
        XCTAssertNil(Calls.spots.speech)
        let taps = Calls.script("Call 10086 and ask the balance").compactMap(\.object).filter { $0["action"]?.str == "tap" }
        XCTAssertFalse(taps.contains { $0["blind"] == .bool(true) }, "\(taps)")
    }
}
