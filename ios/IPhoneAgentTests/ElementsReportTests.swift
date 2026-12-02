import CryptoKit
import XCTest
@testable import IPhoneAgent

/// The tree never holds a look (FramePrep.treeWait 0), the tap checks still get it, and its boxes go out once
/// as X-Handsy-Elements (Henry 2026-11-29).
@MainActor final class ElementsReportTests: XCTestCase {
    func testValueHasTheImageShaRolesAndBoxesInThousandths() throws {
        let a = UINode("button", [100, 200, 300, 260], label: "Sign in")
        let tree = UITree(w: 540, h: 1170, nodes: [a])
        let image = Data([1, 2, 3])
        let value = ElementsReport.value(tree, image: image)
        let sha = SHA256.hash(data: image).map { String(format: "%02x", $0) }.joined()
        XCTAssertEqual(value, "{\"img\":\"\(sha)\",\"e\":[[1,\"button\",185,170,555,222]]}")
        XCTAssertFalse(value.contains("Sign in"), "no screen text")
        let parsed = try JSONSerialization.jsonObject(with: Data(value.utf8)) as? [String: Any]
        XCTAssertEqual((parsed?["e"] as? [Any])?.count, 1)
    }

    func testValueStaysUnderTheGatewayLimit() {
        let nodes = (0..<150).map { UINode("icon", [$0, $0, $0 + 10, $0 + 10]) }
        let value = ElementsReport.value(UITree(w: 540, h: 1170, nodes: nodes), image: Data([0]))
        XCTAssertLessThanOrEqual(value.utf8.count, ElementsReport.maxBytes)
        XCTAssertTrue(value.hasSuffix("]]}"))
    }

    func testTakeKeepsTheBoxesUntilTheNextLookReplacesThem() {
        // a cancelled look ahead took them, and the request that counted went without (2026-12-01)
        let report = ElementsReport()
        report.set(UITree(w: 540, h: 1170, nodes: [UINode("icon", [0, 0, 10, 10])]), image: Data([0]))
        let first = report.take()[ElementsReport.header]
        XCTAssertNotNil(first)
        XCTAssertEqual(report.take()[ElementsReport.header], first)
        report.set(UITree(w: 540, h: 1170, nodes: [UINode("button", [0, 0, 20, 20])]), image: Data([1]))
        XCTAssertNotEqual(report.take()[ElementsReport.header], first)
        report.clear()
        XCTAssertTrue(report.take().isEmpty)
    }

    func testLookGoesWithoutWaitingAndTheTreeArrivesLater() async throws {
        let prep = FramePrep(), frame = UITreeTests.screen()
        prep.start(frame, wantTree: true)
        let taken = await prep.take(frame, wantTree: true, treeWait: 0)
        let ready = try XCTUnwrap(taken)
        XCTAssertTrue(ready.treeLate, "a look with treeWait 0 does not wait for the tree")
        XCTAssertNil(ready.tree)
        let later = await prep.tree(for: frame, within: 30)
        XCTAssertNotNil(later, "the tree keeps building for the tap checks")
    }
}
