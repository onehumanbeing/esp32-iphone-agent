import XCTest
@testable import IPhoneAgent

/// Check Up's rows and verdict from what it found (HealthCheck.rows / verdict).
@MainActor final class HealthCheckTests: XCTestCase {
    private func facts(hidm: String? = "usb", usb: String? = "ok", hid: String? = nil, ap: String? = "streaming",
                       frames: Bool? = true, pointer: PointerProof.Verdict?? = .some(.seen), model: Bool? = true,
                       calibrated: Bool = true) -> HealthCheck.Facts {
        var s = BoardStatus(); s.hidm = hidm; s.usb = usb; s.hid = hid; s.ap = ap
        var f = HealthCheck.Facts()
        (f.boardChecked, f.connected, f.status, f.calibrated) = (true, true, s, calibrated)
        (f.frames, f.pointer, f.model) = (frames, pointer, model)
        return f
    }
    private func level(_ f: HealthCheck.Facts, _ item: HealthCheck.Item) -> HealthCheck.Level? {
        HealthCheck.rows(f).first { $0.item == item }?.level
    }

    func testEverythingRightSaysSo() {
        let f = facts()
        XCTAssertEqual(HealthCheck.rows(f).map(\.item), HealthCheck.Item.allCases)
        XCTAssertEqual(level(f, .bluetooth), .skip, "USB input: no Bluetooth mouse to check")
        XCTAssertEqual(HealthCheck.verdict(f).level, .ok)
        XCTAssertNil(HealthCheck.verdict(f).fix)
    }

    func testBeforeTheBoardIsReadEveryRowIsChecking() {
        XCTAssertTrue(HealthCheck.rows(HealthCheck.Facts()).allSatisfy { $0.level == .checking })
    }

    func testANotConnectedBoardComesFirst() {
        var f = HealthCheck.Facts(); (f.boardChecked, f.model) = (true, false)
        XCTAssertEqual(level(f, .board), .bad)
        XCTAssertEqual(level(f, .pointer), .skip)
        XCTAssertEqual(level(f, .model), .bad, "the model is checked without a board")
        XCTAssertEqual(HealthCheck.verdict(f).fix, .connect)
    }

    func testAPowerBankUSBBoardIsNamedWithTheSwitch() {
        let f = facts(usb: "off", ap: "idle", frames: false, pointer: .some(nil))
        XCTAssertEqual(level(f, .input), .bad)
        XCTAssertEqual(HealthCheck.verdict(f).text, TouchCheck.usbNotOnPhone, "input comes before mirroring")
        XCTAssertEqual(HealthCheck.verdict(f).fix, .switchToBluetooth)
        XCTAssertNil(HealthCheck.verdict(facts(hidm: nil, usb: "off")).fix, "a USB-only board can't switch")
    }

    func testAnUnpairedBluetoothMouseAsksToPairAgain() {
        let f = facts(hidm: "ble", hid: "off", pointer: .some(.unseen))
        XCTAssertEqual(level(f, .bluetooth), .bad)
        XCTAssertEqual(HealthCheck.verdict(f).fix, .pairAgain)
    }

    func testMirroringOffFrozenOrElsewhere() {
        XCTAssertEqual(HealthCheck.verdict(facts(ap: "idle", frames: false, pointer: .some(nil))).fix, .mirroring)
        XCTAssertEqual(level(facts(frames: false, pointer: .some(nil)), .mirroring), .bad)
        XCTAssertEqual(level(facts(ap: "other", frames: false, pointer: .some(nil)), .mirroring), .bad)
        XCTAssertEqual(level(facts(frames: false, pointer: .some(nil)), .pointer), .skip, "no picture: the pointer can't be judged")
    }

    func testThePointerOnlyRedWhenSeenMissing() {
        XCTAssertEqual(level(facts(pointer: .some(.unseen)), .pointer), .bad)
        XCTAssertEqual(level(facts(pointer: .some(nil)), .pointer), .warn, "can't tell is yellow, never red")
        XCTAssertEqual(HealthCheck.verdict(facts(pointer: .some(nil))).level, .warn)
        XCTAssertEqual(HealthCheck.verdict(facts(pointer: .some(nil), calibrated: false)).fix, .calibrate)
        XCTAssertEqual(HealthCheck.verdict(facts(hidm: "ble", hid: "ok", pointer: .some(.unseen))).fix, .pairAgain,
                       "Bluetooth that looks fine but shows no pointer: another device, pair again")
    }

    func testScreenRecordingNeedsNoMirroringAndACalibratedPointerIsReady() {
        var f = facts(ap: "idle", frames: nil, pointer: .some(nil))
        f.screenRecording = true
        XCTAssertEqual(level(f, .mirroring), .skip)
        XCTAssertEqual(level(f, .pointer), .ok, "no screen between runs to look at: calibrated is ready")
        XCTAssertEqual(HealthCheck.verdict(f).level, .ok)
        f.calibrated = false
        XCTAssertEqual(level(f, .pointer), .warn)
        XCTAssertEqual(HealthCheck.verdict(f).fix, .calibrate)
        f.calibrated = true; f.pointer = .some(.unseen)
        XCTAssertEqual(level(f, .pointer), .bad, "a sure miss is still red")
    }

    func testTheAbsolutePointerNeverAsksForACalibration() {
        var f = facts(pointer: .some(nil), calibrated: false)
        f.absolute = true
        XCTAssertNotEqual(HealthCheck.rows(f).first { $0.item == .pointer }?.detail, String(localized: "Not calibrated yet"))
        XCTAssertNotEqual(HealthCheck.verdict(f).fix, .calibrate, "nothing to calibrate with the absolute mouse")
        XCTAssertNotEqual(HealthCheck.verdict(f).text, String(localized: "The pointer isn't calibrated yet."))
        XCTAssertEqual(HealthCheck.verdict(facts(pointer: .some(nil), calibrated: false)).fix, .calibrate,
                       "the relative mouse without a calibration still asks for one")
    }

    func testCalibrationShowsOnlyForARelativePointerTheBoardReports() {
        XCTAssertTrue(AutoCalibrator.showsCalibration(absolute: false, connected: true))
        XCTAssertFalse(AutoCalibrator.showsCalibration(absolute: true, connected: true), "absolute: hidden everywhere")
        XCTAssertFalse(AutoCalibrator.showsCalibration(absolute: false, connected: false), "no board: the pointer is unknown")
    }

    func testTheModelIsLast() {
        XCTAssertEqual(HealthCheck.verdict(facts(model: false)).fix, .model)
        XCTAssertEqual(HealthCheck.verdict(facts(pointer: .some(.unseen), model: false)).fix, nil,
                       "the first red item wins: the pointer (USB advice), not the model")
    }
}
