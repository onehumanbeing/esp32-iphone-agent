import XCTest
@testable import IPhoneAgent

final class PayGuardTests: XCTestCase {
    func testButtonsThatPayOrDelete() {
        XCTAssertEqual(PayGuard.kind("立即支付"), .money)
        XCTAssertEqual(PayGuard.kind("支付 ¥99.00"), .money)
        XCTAssertEqual(PayGuard.kind("Place Order"), .money)
        XCTAssertEqual(PayGuard.kind("删除"), .irreversible)
        XCTAssertEqual(PayGuard.kind("确认删除"), .irreversible)
        XCTAssertEqual(PayGuard.kind("Delete From This iPhone"), .irreversible)
        XCTAssertEqual(PayGuard.kind("同意"), .irreversible)
        XCTAssertEqual(PayGuard.kind("卸载应用"), .irreversible)
        XCTAssertEqual(PayGuard.kind("挂断"), .irreversible)
    }

    /// 2026-12-03: an App Store ad's free download was tapped during an unrelated task.
    func testInstallButtonsAskUnlessTheTaskWantsAnInstall() {
        for label in ["获取", "免费下载", "安装", "Get", "INSTALL", "立即下载"] { XCTAssertTrue(PayGuard.installs(label), label) }
        for label in ["获取验证码", "下载中心说明文字很长的一句话", "Get started now", "已下载", "g"] {
            XCTAssertFalse(PayGuard.installs(label), label)
        }
        XCTAssertNil(PayGuard.kind("获取"), "not a payment: bulk loops keep treating it as a plain tap")
        XCTAssertTrue(PayGuard.wantsInstall("打开 App Store 下载微信"))
        XCTAssertTrue(PayGuard.wantsInstall("Install Duolingo from the App Store"))
        XCTAssertFalse(PayGuard.wantsInstall("打开 App Store 看看今日推荐"))
    }

    func testLabelsThatOnlyMentionIt() {
        XCTAssertNil(PayGuard.kind("支付方式"))
        XCTAssertNil(PayGuard.kind("付款码"))
        XCTAssertNil(PayGuard.kind("删除订单后无法恢复，请谨慎操作"))
        XCTAssertNil(PayGuard.kind("全部订单"))
    }

    func testWhoIsAsked() {
        let none: [JObject] = []
        XCTAssertTrue(PayGuard.asks(.money, mode: .payments, steps: none, label: "立即支付"))
        XCTAssertTrue(PayGuard.asks(.irreversible, mode: .payments, steps: none, label: "删除"))
        XCTAssertTrue(PayGuard.asks(.irreversible, mode: .never, steps: none, label: "删除"), "never lets a delete go")
        XCTAssertTrue(PayGuard.asks(.irreversible, mode: .risky, steps: none, label: "删除"))
        XCTAssertFalse(PayGuard.asks(.money, mode: .never, steps: none, label: "立即支付"))
        let yes: [JObject] = [["action": .str("confirmed"), "reason": .str("the user said yes")]]
        XCTAssertFalse(PayGuard.asks(.money, mode: .payments, steps: yes, label: "立即支付"))
        let later = yes + Array(repeating: ["action": .str("tap")], count: PayGuard.recent)
        XCTAssertTrue(PayGuard.asks(.money, mode: .payments, steps: later, label: "立即支付"), "a payment yes is for now")
        XCTAssertFalse(PayGuard.asks(.irreversible, mode: .risky, steps: later, label: "删除"), "one yes covers a bulk delete")
    }

    /// A text tap counts by its words when the spot's label is something else or nothing (2026-11-20, 高德 清空).
    func testTextTapCountsByItsWords() {
        XCTAssertEqual(PayGuard.guarded([nil, "清空"])?.label, "清空")
        XCTAssertEqual(PayGuard.guarded(["搜索历史", "清空"])?.kind, .irreversible)
        XCTAssertEqual(PayGuard.guarded(["立即支付", "删除"])?.label, "立即支付", "the spot's label first")
        XCTAssertNil(PayGuard.guarded(["搜索历史", nil]))
        XCTAssertNil(PayGuard.guarded([nil, "搜索"]))
    }
}
