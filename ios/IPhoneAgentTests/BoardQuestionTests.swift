import XCTest
@testable import IPhoneAgent

/// First launch asks once whether the user has a board; the answer is kept and sent only with stats on.
@MainActor final class BoardQuestionTests: XCTestCase {
    private var defaults: UserDefaults!
    private let suite = "BoardQuestionTests"

    override func setUp() {
        super.setUp()
        UserDefaults().removePersistentDomain(forName: suite)
        defaults = UserDefaults(suiteName: suite)
    }

    override func tearDown() {
        UserDefaults().removePersistentDomain(forName: suite)
        super.tearDown()
    }

    func testAskedOnceOnFirstLaunch() {
        XCTAssertTrue(BoardQuestion.shouldAsk(onboarded: false, defaults: defaults))
        BoardQuestion.record(.yes, defaults: defaults, statsOn: false)
        XCTAssertFalse(BoardQuestion.shouldAsk(onboarded: false, defaults: defaults), "answered: not again")
    }

    func testUsersWhoFinishedSetupAreNeverAsked() {
        XCTAssertFalse(BoardQuestion.shouldAsk(onboarded: true, defaults: defaults))
        BoardQuestion.skipIfOnboarded(false, defaults: defaults)
        XCTAssertTrue(BoardQuestion.shouldAsk(onboarded: false, defaults: defaults), "a new user is still asked")
        BoardQuestion.skipIfOnboarded(true, defaults: defaults)
        XCTAssertFalse(BoardQuestion.shouldAsk(onboarded: false, defaults: defaults), "Run setup again doesn't ask")
    }

    func testAnswerIsStored() {
        BoardQuestion.record(.yes, defaults: defaults, statsOn: false)
        XCTAssertEqual(defaults.string(forKey: BoardQuestion.key), "yes")
        BoardQuestion.record(.no, defaults: defaults, statsOn: false)
        XCTAssertEqual(defaults.string(forKey: BoardQuestion.key), "no")
        BoardQuestion.skipIfOnboarded(true, defaults: defaults)
        XCTAssertEqual(defaults.string(forKey: BoardQuestion.key), "no", "an answer is never overwritten")
    }

    func testEventOnlyWithStatsOn() {
        var sent: [(String, [String: Any])] = []
        BoardQuestion.record(.no, defaults: defaults, statsOn: false) { sent.append(($0, $1)) }
        XCTAssertTrue(sent.isEmpty, "stats off: nothing is sent")
        BoardQuestion.record(.no, defaults: defaults, statsOn: true) { sent.append(($0, $1)) }
        BoardQuestion.record(.yes, defaults: defaults, statsOn: true) { sent.append(($0, $1)) }
        XCTAssertEqual(sent.map(\.0), ["has_board_answer", "has_board_answer"])
        XCTAssertEqual(sent.map { $0.1 as? [String: String] }, [["answer": "no"], ["answer": "yes"]], "only the answer")
    }

    func testLinkFollowsTheAppLanguage() {
        XCTAssertEqual(BoardQuestion.url(language: "zh-Hans").absoluteString,
                       "https://manina.ai/zh/where-to-buy-esp32?from=app")
        XCTAssertEqual(BoardQuestion.url(language: "en").absoluteString, "https://manina.ai/where-to-buy-esp32?from=app")
        XCTAssertEqual(BoardQuestion.url(language: nil).absoluteString, "https://manina.ai/where-to-buy-esp32?from=app")
        XCTAssertEqual(BoardQuestion.desktopURL(language: "zh-Hans").absoluteString, "https://manina.ai/zh/cli?from=app")
        XCTAssertEqual(BoardQuestion.desktopURL(language: "en").absoluteString, "https://manina.ai/cli?from=app")
    }

    /// The pointer setup page names the first missing thing, in the order the user fixes them.
    func testPointerPageWaitsForTheFirstMissingThing() {
        func wait(_ mouse: Bool, _ mirror: Bool, calibrated: Bool = false, busy: Bool = false) -> ActPage.Wait {
            ActPage.wait(mouse: mouse, mirroring: mirror, calibrated: calibrated, busy: busy)
        }
        XCTAssertEqual(wait(false, true), .mouse)
        XCTAssertEqual(wait(true, false), .mirroring)
        XCTAssertEqual(wait(true, true), .calibrate, "all ready: tap Calibrate (AssistiveTouch's API is no gate, iOS 27)")
        XCTAssertEqual(wait(true, true, busy: true), .none, "calibrating: nothing to wait for")
        XCTAssertEqual(wait(false, false, calibrated: true), .none)
    }

    // FirstRun: where setup and the first task stop, as usage stats

    private func firstRun(_ step: FirstRun.Step, _ error: String? = nil, enabled: Bool = true,
                          into sent: inout [[String: Any]]) {
        var got: [[String: Any]] = []
        FirstRun.record(step, error: error, enabled: enabled, defaults: defaults) { got.append($0) }
        sent += got
    }

    func testFirstRunSendsEachStepOnceWithOnlyStepAndErrorKind() {
        var sent: [[String: Any]] = []
        firstRun(.boardConnected, into: &sent)
        firstRun(.boardConnected, into: &sent)
        firstRun(.runBlocked, "not_calibrated", into: &sent)
        firstRun(.runBlocked, "not_calibrated", into: &sent)
        firstRun(.runBlocked, "mouse_not_ready", into: &sent)
        XCTAssertEqual(sent.map { $0 as? [String: String] }, [
            ["step": "board_connected"],
            ["step": "run_blocked", "error": "not_calibrated"],
            ["step": "run_blocked", "error": "mouse_not_ready"],
        ], "once per step and kind, nothing but the step and the kind")
    }

    func testFirstRunNothingWithStatsOff() {
        var sent: [[String: Any]] = []
        firstRun(.setupOpened, enabled: false, into: &sent)
        XCTAssertTrue(sent.isEmpty)
        firstRun(.setupOpened, into: &sent)
        XCTAssertEqual(sent.count, 1, "turned on later: the step is sent when next reached")
    }

    func testFirstRunEndsAtTheFirstDoneTask() {
        var sent: [[String: Any]] = []
        firstRun(.runStarted, into: &sent)
        firstRun(.runNotDone, "stall", into: &sent)
        firstRun(.runDone, into: &sent)
        firstRun(.runStarted, into: &sent)
        firstRun(.runNotDone, "model_fail", into: &sent)
        XCTAssertEqual(sent.compactMap { $0["step"] as? String }, ["run_started", "run_not_done", "run_done"])
        XCTAssertNil(defaults.stringArray(forKey: FirstRun.sentKey), "nothing left behind once done")
    }

    func testFirstRunSkipsInstallsSetUpBeforeIt() {
        var sent: [[String: Any]] = []
        FirstRun.begin(onboarded: true, defaults: defaults)
        firstRun(.boardConnected, into: &sent)
        XCTAssertTrue(sent.isEmpty, "set up before this version: not a first run")

        UserDefaults().removePersistentDomain(forName: suite)
        FirstRun.begin(onboarded: false, defaults: defaults)
        FirstRun.begin(onboarded: true, defaults: defaults)  // a later launch after finishing setup
        firstRun(.boardConnected, into: &sent)
        XCTAssertEqual(sent.count, 1, "a new install keeps counting after its own setup")
    }
}
