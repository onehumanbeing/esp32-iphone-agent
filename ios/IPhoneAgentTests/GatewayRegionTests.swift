import XCTest
@testable import IPhoneAgent

/// The gateway's regions: hosts, the pick by latency, a run's pinned region, one service for consent.
final class GatewayRegionTests: XCTestCase {
    private func router(_ origin: String = "https://llm.handsy.tech") -> GatewayRouter {
        let defaults = UserDefaults(suiteName: "gateway-region-\(UUID())")!
        return GatewayRouter(origin: origin, defaults: defaults)
    }

    func testRegionHosts() {
        let r = router()
        XCTAssertTrue(r.regional)
        XCTAssertEqual(r.origin(for: .sg), "https://sg.llm.handsy.tech")
        XCTAssertEqual(r.origin(for: .us), "https://us.llm.handsy.tech")
        XCTAssertEqual(r.origin(for: nil), "https://llm.handsy.tech")
        XCTAssertEqual(r.liveOrigin, "https://sg.llm.handsy.tech", "Singapore until the first probe")
        XCTAssertEqual(router("https://llm.manina.ai").origin(for: .us), "https://us.llm.manina.ai")
    }

    func testOtherOriginsHaveNoRegions() {
        let r = router("https://gateway.example.com")
        XCTAssertFalse(r.regional)
        XCTAssertNil(r.region)
        XCTAssertEqual(r.liveOrigin, "https://gateway.example.com")
    }

    func testRoutedRewritesOnlyTheGateway() {
        let r = router()
        XCTAssertEqual(r.routed(URL(string: "https://llm.handsy.tech/v1")!).absoluteString, "https://sg.llm.handsy.tech/v1")
        XCTAssertEqual(r.routed(URL(string: "https://llm.manina.ai/recording/v1")!).absoluteString,
                       "https://sg.llm.handsy.tech/recording/v1", "the old and new name are one service")
        XCTAssertEqual(r.routed(URL(string: "https://us.llm.handsy.tech/v1")!).absoluteString, "https://sg.llm.handsy.tech/v1")
        XCTAssertEqual(r.routed(URL(string: "https://api.openai.com/v1")!).absoluteString, "https://api.openai.com/v1")
    }

    func testPickNeedsAClearlyFasterRegion() {
        XCTAssertEqual(GatewayRouter.pick(current: .sg, ms: [.sg: 120, .us: 100]), .sg, "20 ms faster: stays")
        XCTAssertEqual(GatewayRouter.pick(current: .sg, ms: [.sg: 300, .us: 240]), .sg, "60 ms but only 20%: stays")
        XCTAssertEqual(GatewayRouter.pick(current: .sg, ms: [.sg: 60, .us: 25]), .sg, "58% but only 35 ms: stays")
        XCTAssertEqual(GatewayRouter.pick(current: .sg, ms: [.sg: 250, .us: 90]), .us)
        XCTAssertEqual(GatewayRouter.pick(current: .us, ms: [.sg: 50]), .sg, "the current one didn't answer")
        XCTAssertEqual(GatewayRouter.pick(current: nil, ms: [.sg: 80, .us: 70]), .us, "no region yet: the fastest")
        XCTAssertEqual(GatewayRouter.pick(current: .us, ms: [:]), .us, "none answered: unchanged")
    }

    func testRefusedRegionIsLeftOut() {
        XCTAssertEqual(GatewayRouter.pick(current: .sg, ms: [.sg: 50, .us: 250], excluded: [.sg]), .us)
        XCTAssertEqual(GatewayRouter.pick(current: .us, ms: [.sg: 50, .us: 250], excluded: [.sg]), .us)
        XCTAssertEqual(GatewayRouter.pick(current: .us, ms: [.sg: 50], excluded: [.sg]), .sg, "a refused region beats none")
        let r = router()
        r.refuse(.sg)
        XCTAssertEqual(r.region, .us)
    }

    func testRunKeepsItsRegion() async {
        let r = router()
        r.pin(.us)
        XCTAssertEqual(r.region, .us)
        XCTAssertEqual(r.liveOrigin, "https://us.llm.handsy.tech")
        let switched = await r.probe(busy: true)
        XCTAssertFalse(switched, "never during a run")
        let failedOver = await r.failover()
        XCTAssertFalse(failedOver, "a run's lease lives in its region")
        r.unpin()
        XCTAssertEqual(r.region, .sg)
    }

    func testRegionsAreOneServiceForConsent() {
        XCTAssertEqual(AIConsent.service("sg.llm.handsy.tech"), AIConsent.service("llm.manina.ai"))
        XCTAssertEqual(AIConsent.service("US.llm.manina.ai"), AIConsent.service("llm.handsy.tech"))
        XCTAssertEqual(AIConsent.service("sg.example.com"), "sg.example.com")
    }

    func testTokenAccounts() {
        XCTAssertEqual(Trial.tokenAccount(nil), "trial-device-token", "tokens from before regions")
        XCTAssertEqual(Trial.tokenAccount(.us), "trial-device-token.us")
        XCTAssertEqual(Trial.pendingAccount(.sg), "trial-pending-token.sg")
        XCTAssertEqual(Set(Trial.tokenAccounts).count, 6)
    }
}
