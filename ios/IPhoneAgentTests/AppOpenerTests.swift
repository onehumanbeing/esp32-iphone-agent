import XCTest
@testable import IPhoneAgent

/// `open APP` by code: Spotlight, Return only when the results list the name, read back that the app came up.
@MainActor final class AppOpenerTests: XCTestCase {
    /// 2026-11-27, case 50: JD's scheme was given up at 2.4 s, JD came up after it and the Spotlight keys went into
    /// JD. A scheme iOS took gets a cold start's time.
    func testASchemeIOSTookGetsAColdStartsTime() {
        XCTAssertGreaterThanOrEqual(AppModel.coldStart, 5)
    }

    /// 2026-11-27, build 25: 5 of 30 failed opens landed on an App Store page, and the same name was opened 7 times.
    func testAnAppStorePageIsNotInstalledAndTwoFailedOpensStopTheName() {
        XCTAssertTrue(AppOpener.storePage(["小红书", "获取", "App 内购买", "3.2万个评分", "4.7", "年龄", "17+", "排行榜", "开发者"]))
        XCTAssertTrue(AppOpener.storePage(["Kuaishou", "Get", "In-App Purchases", "12K Ratings", "Age", "Chart", "Developer"]))
        XCTAssertFalse(AppOpener.storePage(["Settings", "General", "Developer", "Privacy"]), "no Get button")
        XCTAssertTrue(AppOpener.isAppStore("App Store"))
        func open(_ app: String, _ result: OpenResult) -> JObject { ["action": .str("open"), "app": .str(app), "opened": .str(result.rawValue)] }
        XCTAssertFalse(OpenRetry.given("时钟", after: [open("时钟", .notFound)]))
        XCTAssertTrue(OpenRetry.given("时钟", after: [open("时钟", .notFound), ["action": .str("home")], open("时钟", .notOpened)]))
        XCTAssertFalse(OpenRetry.given("时钟", after: [open("时钟", .notFound), open("时钟", .opened)]), "an open that worked does not count")
        XCTAssertTrue(AgentLoop.effect(["changed": .bool(true), "app": .str("时钟"), "opened": .str(OpenResult.failedBefore.rawValue)]).contains("App Library"))
    }

    private let home = Data([1]), spotlight = Data([2]), app = Data([3])

    /// A phone whose screens come in order (one per look) and whose OCR reads `lines` on Spotlight.
    private func opener(_ frames: [Data?], lines: [String] = ["Notes", "Notes"], homeLines: [String]? = nil, appLines: [String]? = nil,
                        own: Bool = false, log: @escaping (String) -> Void) -> AppOpener {
        var queue = frames
        return AppOpener(home: { log("home") }, key: { log("key \($0)") }, type: { log("type \($0)") },
                         look: { queue.isEmpty ? nil : queue.removeFirst() }, read: { [home, app] in $0 == home ? homeLines ?? lines : $0 == app ? appLines ?? lines : lines },
                         ownAppInFront: { own }, same: { $0 == $1 }, pause: { _ in })
    }

    func testOpensWithReturnOnceTheResultsListTheApp() async throws {
        var sent: [String] = []
        let result = try await opener([home, spotlight, app]) { sent.append($0) }.open("Notes")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent, ["home", "key cmd+space", "key cmd+a", "key backspace", "type Notes", "key enter"])
    }

    /// A plain wallpaper and no on-screen keyboard: Spotlight looks like the Home Screen and the app like both,
    /// so what the screen says decides (2026-11-11: WeChat judged "Spotlight did not come up" twice).
    func testPlainWallpaperIsJudgedByWhatTheScreenSays() async throws {
        var sent: [String] = []
        var queue: [Data?] = [home, spotlight, app]
        let opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") }, type: { sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [app] in $0 == app ? ["微信", "文件传输助手"] : ["WeChat", "WeChat"] },
                               same: { _, _ in true }, pause: { _ in })
        let result = try await opener.open("WeChat")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0 == "key enter" }.count, 1)
    }

    /// A Chinese name goes in as its pinyin letters first: no input method.
    func testChineseNameIsTypedAsPinyinLettersFirst() async throws {
        var sent: [String] = []
        var zh = opener([home, spotlight, app], lines: ["shizhong", "时钟"], homeLines: [], appLines: ["时钟"]) { sent.append($0) }
        zh.language = "zh"  // a Chinese iPhone (an English one types the app's English name first)
        let result = try await zh.open("时钟")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent, ["home", "key cmd+space", "key cmd+a", "key backspace", "type shizhong", "key enter"])
    }

    /// An English iPhone: 计算器 goes in as Calculator, and the results listing Calculator are the app (2026-11-27:
    /// judged by 计算器 alone, never found, and the pinyin after it failed too).
    func testAChineseNameTypedInTheIPhonesLanguageIsFoundByThatName() async throws {
        var sent: [String] = []
        var en = opener([home, spotlight, app], lines: ["Calculator", "Calculator"], homeLines: [], appLines: ["AC", "%"]) { sent.append($0) }
        en.language = "en"
        let result = try await en.open("计算器")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0.hasPrefix("type") }, ["type Calculator"], "\(sent)")
    }

    /// The letters list nothing: the name itself, through the pinyin keyboard, after Home.
    func testChineseNameItselfWhenThePinyinListsNothing() async throws {
        var sent: [String] = [], typed = ""
        var queue = [home, spotlight, spotlight, spotlight, home, spotlight, app]
        let opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") },
                               type: { typed = $0; sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home] in $0 == home ? [] : typed == "时钟" ? ["时钟", "时钟"] : [typed] },
                               same: { $0 == $1 }, pause: { _ in }, language: "zh")
        let result = try await opener.open("时钟")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0.hasPrefix("type") }, ["type shizhong", "type 时钟"])
    }

    func testOnlyAChineseNameGetsItsLettersFirst() {
        XCTAssertEqual(AppOpener.queries("微信", pasting: false, language: "zh"), ["weixin", "微信"])
        XCTAssertEqual(AppOpener.queries("WeChat", pasting: false, language: "zh"), ["WeChat"])
        XCTAssertEqual(AppOpener.queries("微信", pasting: true, language: "zh"), ["微信"])
        // an English iPhone lists them by their English names: pinyin found nothing there
        XCTAssertEqual(AppOpener.queries("地图", pasting: false, language: "en"), ["Maps", "ditu"])
        XCTAssertEqual(AppOpener.queries("小红书", pasting: false, language: "en"), ["rednote", "xiaohongshu"])
    }

    /// A name Spotlight does not list goes back to the model; code never types other names (2026-11-13).
    func testANameSpotlightDoesNotKnowGoesBackToTheModel() async throws {
        var sent: [String] = [], typed = ""
        var queue = [home, spotlight, spotlight, spotlight, home, spotlight, spotlight, spotlight]  // 闹钟, letters then itself: never listed
        let opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") },
                               type: { typed = $0; sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home] in $0 == home ? [] : [typed] },
                               same: { $0 == $1 }, pause: { _ in }, language: "zh")
        let result = try await opener.open("闹钟")
        XCTAssertEqual(result, .notFound)
        XCTAssertEqual(sent.filter { $0.hasPrefix("type") }, ["type naozhong", "type 闹钟"], "the same name, never another")
        XCTAssertFalse(sent.contains("key enter"))
    }

    func testAliasesNameTheSystemAppsChineseFirst() {
        XCTAssertEqual(AppNames.alternatives("闹钟", language: "zh"), ["时钟", "Clock"])
        XCTAssertEqual(AppNames.alternatives("clock", language: "zh"), ["时钟"])
        XCTAssertEqual(AppNames.alternatives("时钟", language: "zh"), ["Clock"])
        XCTAssertEqual(AppNames.alternatives("Voice Memos", language: "zh"), ["语音备忘录"])
        XCTAssertEqual(AppNames.alternatives("App Store", language: "zh"), [])
        XCTAssertEqual(AppNames.alternatives("Duolingo", language: "zh"), [])
    }

    func testNoSuchAppLeavesSpotlightForTheModelWithoutReturn() async throws {
        var sent: [String] = []
        let result = try await opener([home, spotlight], lines: ["Notes", "Messages"], homeLines: []) { sent.append($0) }.open("Notes")
        XCTAssertEqual(result, .notFound)
        XCTAssertFalse(sent.contains("key enter"), "Return would open whatever matched instead")
    }

    /// Home could not leave the app in front: no cmd+space over it (it typed the name into the app and burnt the
    /// whole budget before), and the result says so instead of "Spotlight stayed up".
    func testAnOpenStuckInAnAppDoesNotTypeOverIt() async throws {
        var sent: [String] = []
        var queue: [Data?] = [app, app]
        let opener = AppOpener(home: { sent.append("home"); throw AppOpener.StuckInApp() }, key: { sent.append("key \($0)") },
                               type: { sent.append("type \($0)") }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { _ in ["Cart", "Checkout"] }, same: { $0 == $1 }, pause: { _ in })
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .stuckInApp)
        XCTAssertEqual(sent, ["home"])
        XCTAssertTrue(AgentLoop.effect(["changed": .bool(false), "app": .str("Notes"), "opened": .str(result.rawValue)])
            .contains("Home did not leave the app in front"))
        XCTAssertTrue(OpenRetry.failed.contains(result.rawValue))
    }

    func testLateHomeScreenOnTheFirstOrSecondGestureCheckCanOpenNotes() async throws {
        for retry in [false, true] {
            var sent: [String] = []
            var phone = opener(retry ? [home, home, spotlight, app] : [home, spotlight, app]) { sent.append($0) }
            var foreground = true
            phone.ownAppInFront = { foreground }
            phone.home = {
                let first = foreground
                foreground = false
                if !first || !retry { throw AppOpener.StuckInApp() }
            }
            if retry {
                phone.glance = { [home] in home }
                phone.searchButton = { sent.append("search"); return true }
            }
            phone.freshAfter = { [home] _ in home }
            phone.readBoxes = { [home] frame in
                XCTAssertEqual(frame, home)
                return ([("Search", [435, 1645, 565, 1690])], CGSize(width: 1000, height: 2000))
            }
            let result = try await phone.open("Notes")
            XCTAssertEqual(result, .opened)
            XCTAssertEqual(sent, ["key cmd+space"] + (retry ? ["search"] : []) +
                           ["key cmd+a", "key backspace", "type Notes", "key enter"])
        }
    }

    func testStuckHomeNeedsFreshEvidenceBeforeSendingAnyKeys() async throws {
        for (start, end, fresh, x) in [(true, false, false, 500), (true, true, true, 500),
                                        (false, false, true, 500), (true, false, true, 180)] {
            var sent: [String] = []
            var phone = opener([home, spotlight, app]) { sent.append($0) }
            var foreground = start
            phone.ownAppInFront = { foreground }
            phone.home = { foreground = end; throw AppOpener.StuckInApp() }
            phone.freshAfter = { [home] _ in fresh ? home : nil }
            phone.readBoxes = { _ in ([("Search", [x - 65, 1645, x + 65, 1690])], CGSize(width: 1000, height: 2000)) }
            let result = try await phone.open("Notes")
            XCTAssertEqual(result, .stuckInApp)
            XCTAssertTrue(sent.isEmpty)
        }
    }

    /// Spotlight never came up on either try: not_up, with its own words (it read "Spotlight stayed up" before).
    func testSpotlightThatNeverCameUpSaysSo() async throws {
        var sent: [String] = []
        let result = try await opener([home, home, home, home], lines: []) { sent.append($0) }.open("Notes")
        XCTAssertEqual(result, .notUp)
        XCTAssertFalse(AgentLoop.effect(["changed": .bool(false), "app": .str("Notes"), "opened": .str(result.rawValue)])
            .contains("Spotlight stayed up"))
    }

    func testStillOnSpotlightAfterReturnRetriesOnceThenGivesUp() async throws {
        var sent: [String] = []
        let frames = [home, spotlight, spotlight, home, spotlight, home]  // try 1: Return did nothing; try 2: back home
        let result = try await opener(frames) { sent.append($0) }.open("Notes")
        XCTAssertEqual(result, .notOpened)
        XCTAssertEqual(sent.filter { $0 == "key enter" }.count, AppOpener.tries)
    }

    /// The picture ran behind: the look after typing still shows Siri Suggestions, whose icon grid lists the app.
    /// No tap there (it landed on another result, 2026-11-27 case 37); looked at again until the results are in.
    func testNoTapOnSiriSuggestionsFromBeforeTheResults() async throws {
        let suggestions = Data([7])
        var queue: [Data?] = [home, suggestions, spotlight, app]
        var tapped: [CGPoint] = []
        var opener = AppOpener(home: {}, key: { _ in }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home, app, suggestions] in
                                   $0 == home ? [] : $0 == app ? ["Shopping list"]
                                       : $0 == suggestions ? ["Siri Suggestions", "Notes", "Notes", "Settings", "Q Search"] : ["Notes", "Notes", "Apps"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.readBoxes = { [suggestions] frame in
            (frame == suggestions ? [("Siri Suggestions", [40, 180, 400, 220]), ("Notes", [760, 620, 900, 660])]
                                  : [("Notes", [100, 600, 300, 640])], CGSize(width: 1000, height: 2000))
        }
        opener.tapAt = { tapped.append($0) }
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(tapped.count, 1)
        XCTAssertEqual(Double(tapped[0].x), 0.2, accuracy: 0.001, "the results row, not the suggestions grid")
    }

    func testSuggestingIsTheHeaderWithoutATopHit() {
        XCTAssertTrue(AppOpener.suggesting(["Siri Suggestions", "Reminders", "Q Search"]))
        XCTAssertTrue(AppOpener.suggesting(["Siri Suggestions", "Show Less", "Reminders", "Q Reminders"]),
                      "the last query brought back over the grid, 2026-11-27")
        XCTAssertFalse(AppOpener.suggesting(["Top Hit", "Reminders", "Suggestions", "Reminders"]))
        XCTAssertFalse(AppOpener.suggesting(["Q Search", "Reminders"]))
    }

    func testJapaneseLabelWithAnEnglishQueryAndSharedContent() async throws {
        for name in ["メモ", "Notes"] {
            var sent: [String] = [], taps: [CGPoint] = []
            var ja = opener([home, spotlight, app], lines: ["Notes", "メモ", "Packing list"], homeLines: [],
                            appLines: ["メモ", "すべてのメモ", "Packing list"]) { sent.append($0) }
            ja.language = "ja"
            ja.readBoxes = { _ in ([("Notes", [120, 160, 300, 200]), ("メモ", [140, 560, 260, 600])],
                                    CGSize(width: 1000, height: 2000)) }
            ja.tapAt = { taps.append($0) }
            let result = try await ja.open(name)
            XCTAssertEqual(result, .opened)
            XCTAssertEqual(sent, ["home", "key cmd+space", "key cmd+a", "key backspace", "type Notes"])
            XCTAssertEqual(taps.map(\.y), [0.29])
        }
    }

    func testQueryDoesNotHideATopHitOrAWebOnlyResult() {
        let size = CGSize(width: 1000, height: 2000)
        let field = ("Notes", [120, 160, 300, 200])
        let row = ("メモ", [140, 560, 260, 600])
        let labels = ["Notes", "メモ"]
        let top = AppOpener.resultRows([field, ("トップヒット", [40, 300, 400, 340]), row], labels: labels, size: size)
        XCTAssertTrue(AppOpener.isTopHit(top))
        let web = [field, ("候補", [40, 300, 400, 340]), row]
        XCTAssertTrue(AppOpener.onlyOnTheWeb(web, labels: labels, size: size))
        XCTAssertTrue(AppOpener.resultSpots(web, labels: labels, size: size).isEmpty)
    }

    func testAppSectionBeatsAnEarlierSiriSearchWithTheSameName() async throws {
        let boxes: [(text: String, box: [Int])] = [
            ("Siriからの提案", [25, 150, 380, 190]), ("Files", [160, 380, 260, 420]),
            ("App", [25, 500, 125, 540]), ("ファイル", [260, 660, 440, 700]),
            ("設定", [25, 840, 130, 880]), ("Files", [140, 1190, 240, 1230])
        ]
        var sent: [String] = [], taps: [CGPoint] = []
        var ja = opener([home, spotlight, app], lines: boxes.map(\.text), homeLines: [],
                        appLines: ["ブラウズ", "最近使った項目"]) { sent.append($0) }
        ja.language = "ja"
        ja.readBoxes = { _ in (boxes, CGSize(width: 1000, height: 2000)) }
        ja.tapAt = { taps.append($0) }
        let result = try await ja.open("ファイル")
        XCTAssertEqual(result, .opened)
        XCTAssertTrue(sent.contains("type Files"))
        XCTAssertFalse(sent.contains("key enter"))
        XCTAssertEqual(taps, [CGPoint(x: 0.35, y: 0.34)])
    }

    func testSiriSearchWithoutAnAppRowIsNotTapped() {
        let size = CGSize(width: 1000, height: 2000)
        let siri = [("Siri Suggestions", [25, 150, 380, 190]), ("Files", [160, 380, 260, 420])]
        XCTAssertTrue(AppOpener.resultSpots(siri, labels: ["Files"], size: size).isEmpty)
        let apps = [("Apps", [25, 500, 125, 540]), ("Files", [260, 660, 440, 700])]
        XCTAssertEqual(AppOpener.resultSpots(siri + apps, labels: ["Files"], size: size), [CGPoint(x: 0.35, y: 0.34)])
    }

    func testAQueryAndAPartialTitleDoNotOpenAnything() async throws {
        var sent: [String] = []
        var ja = opener([home, spotlight], lines: ["Notes", "Notes for Friday"], homeLines: []) { sent.append($0) }
        ja.language = "ja"
        ja.readBoxes = { _ in ([("Notes", [120, 160, 300, 200]), ("Notes for Friday", [140, 520, 580, 560])],
                                CGSize(width: 1000, height: 2000)) }
        ja.tapAt = { _ in XCTFail("Unexpected tap") }
        let result = try await ja.open("メモ")
        XCTAssertEqual(result, .notFound)
        XCTAssertFalse(sent.contains("key enter"))
    }

    func testUnconfirmedSpotlightGetsNoSecondInput() async throws {
        for last in [app, spotlight] {
            var sent: [String] = [], taps = 0
            var test = opener([home, spotlight, spotlight, last], lines: ["Notes", "Notes"], homeLines: [],
                              appLines: ["Notes", "Notes", "Folders"]) { sent.append($0) }
            test.readBoxes = { _ in ([("Notes", [140, 500, 340, 540]), ("Notes", [140, 700, 340, 740])],
                                      CGSize(width: 1000, height: 2000)) }
            test.tapAt = { _ in taps += 1 }
            let result = try await test.open("Notes")
            XCTAssertEqual(result, last == app ? .opened : .spotlightStayed)
            XCTAssertEqual(taps, 1)
            XCTAssertFalse(sent.contains("key enter"))
        }
    }

    func testAListedResultIsTappedNotReturn() async throws {
        for field in [false, true] {
            var queue: [Data?] = [home, spotlight, app]
            var tapped: [CGPoint] = [], sent: [String] = []
            var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                                   read: { [home, app] in $0 == home ? [] : $0 == app ? ["Shopping list"] : ["Notes", "Notes"] },
                                   same: { $0 == $1 }, pause: { _ in })
            let rows: [(text: String, box: [Int])] = field
                ? [("Notes", [100, 200, 300, 240]), ("Notes", [100, 600, 300, 640]), ("Notes from Mike", [100, 900, 500, 940])]
                : [("Notes", [100, 600, 300, 640]), ("Notes from Mike", [100, 900, 500, 940])]
            opener.readBoxes = { _ in (rows, CGSize(width: 1000, height: 2000)) }
            opener.tapAt = { tapped.append($0) }
            var logs: [String] = []
            opener.log = { logs.append($0) }
            let result = try await opener.open("Notes")
            XCTAssertEqual(result, .opened)
            XCTAssertFalse(sent.contains("enter"), "Return commits pinyin letters instead of opening the top hit")
            XCTAssertEqual(tapped.count, 1)
            XCTAssertEqual(Double(tapped.last!.y), 0.31, accuracy: 0.001, "the result row, never the line that only contains the name")
            XCTAssertEqual(logs.last, "open Notes via Spotlight: typed, result row read at (0.20,0.31) → tapped")
        }
    }

    /// The pinyin letters stayed composing and the name is only in the candidate bar: space, never a tap there
    /// (2026-11-26: the tap's pointer search and settle took 13 s). Then the web-only result says not installed.
    func testTheNameInTheCandidateBarIsPutInWithSpace() async throws {
        let committed = Data([5])
        var queue: [Data?] = [home, spotlight, committed]
        var sent: [String] = [], tapped = 0
        var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home] in $0 == home ? [] : ["汽水音乐", "qi shui yin yue"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.language = "zh-Hans"
        opener.readBoxes = { [committed] frame in
            (frame == committed ? [("Suggestions", [40, 300, 300, 340]), ("汽水音乐", [140, 400, 400, 440])]
                                : [("汽水音乐", [20, 1270, 240, 1300])], CGSize(width: 1000, height: 2000))
        }
        opener.tapAt = { _ in tapped += 1 }
        let result = try await opener.open("汽水音乐")
        XCTAssertEqual(result, .notFound)
        XCTAssertEqual(tapped, 0)
        XCTAssertTrue(sent.contains("space"))
    }

    /// The app's row is the Top Hit and the name went in as letters: Return opens it, no pointer search for a tap
    /// (2026-11-26: the tap's pointer search was 5 s of an 18.6 s open). Letters still composing (Return only
    /// commits them, Spotlight stays): the row is tapped after all. A name under another header is tapped.
    func testTheTopHitIsOpenedWithReturn() async throws {
        let committed = Data([5])
        let topHit: [(text: String, box: [Int])] = [("Top Hit", [40, 150, 300, 190]), ("Settings", [140, 400, 400, 440]),
                                                    ("Settings", [140, 1100, 400, 1140])]
        // a look before another Return or a tap (`cameUp`) sees the same screen again: the repeated frames
        for (frames, keys, taps) in [([home, spotlight, app], ["enter"], 0),
                                     ([home, spotlight, committed, committed, app], ["enter", "enter"], 0),
                                     ([home, spotlight, spotlight, spotlight, app], ["enter", "enter"], 0),
                                     ([home, spotlight, committed, committed, committed, committed, app], ["enter", "enter"], 1)] {
            var queue: [Data?] = frames
            var sent: [String] = [], tapped = 0
            var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                                   read: { [home, app] in $0 == home ? [] : $0 == app ? ["General", "Privacy"] : ["Settings", "Settings", "Top Hit"] },
                                   same: { $0 == $1 }, pause: { _ in })
            opener.readBoxes = { _ in (topHit, CGSize(width: 1000, height: 2000)) }
            opener.tapAt = { _ in tapped += 1 }
            let result = try await opener.open("Settings")
            XCTAssertEqual(result, .opened)
            XCTAssertEqual(sent.filter { $0 == "enter" }, keys)
            XCTAssertEqual(tapped, taps)
        }
        let size = CGSize(width: 1000, height: 2000)
        let other: [(text: String, box: [Int])] = [("Top Hit", [40, 150, 300, 190]), ("BlockThreat", [140, 250, 400, 290]),
                                                   ("Applications", [40, 350, 300, 390]), ("Settings", [140, 450, 400, 490])]
        XCTAssertFalse(AppOpener.isTopHit(AppOpener.resultRows(other, labels: ["Settings"], size: size)))
        XCTAssertTrue(AppOpener.isTopHit(AppOpener.resultRows(topHit, labels: ["Settings"], size: size)))
        XCTAssertFalse(AppOpener.isTopHit(AppOpener.resultRows([("Settings", [140, 400, 400, 440])], labels: ["Settings"], size: size)))
    }

    /// The device run of 2026-12-01: the small picture read Spotlight's Top Hit "Safari" as "Satan", only the web
    /// suggestion below read "Safari", and the open said "not installed" (36 times since 11-29). The Top Hit band read
    /// again at 3x is "Safari": Return opens it. A band that still reads something else stays "not installed".
    func testAMisreadTopHitIsReadAgainBeforeNotInstalled() async throws {
        let shown: [(text: String, box: [Int])] = [("Top Hit", [29, 112, 126, 142]), ("Lifestyle", [543, 239, 663, 269]),
                                                   ("Satan", [83, 314, 149, 335]), ("Suggestions", [26, 412, 194, 442]),
                                                   ("Safari", [101, 491, 194, 524])]
        let size = CGSize(width: 720, height: 1558)
        let band = AppOpener.topHitBand(shown, size: size)
        XCTAssertEqual(band?.top, 142)
        XCTAssertEqual(band?.bottom, 412)
        for (again, result, keys) in [("Safari", OpenResult.opened, ["enter"]), ("Satan", OpenResult.notFound, [])] {
            var queue: [Data?] = [home, spotlight, app]
            var sent: [String] = [], bands: [(Int, Int)] = []
            var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                                   read: { [home, app] in $0 == home ? [] : $0 == app ? ["Favorites", "Privacy Report"] : ["Safari", "Safari", "Top Hit", "Suggestions"] },
                                   same: { $0 == $1 }, pause: { _ in })
            opener.readBoxes = { _ in (shown, size) }
            opener.readBand = { _, top, bottom in bands.append((top, bottom)); return [(again, [83, 314, 149, 335])] }
            opener.tapAt = { _ in XCTFail("no tap") }
            let opened = try await opener.open("Safari")
            XCTAssertEqual(opened, result, again)
            XCTAssertEqual(sent.filter { $0 == "enter" }, keys, again)
            XCTAssertEqual(bands.first?.0, 142, again)
        }
        XCTAssertNil(AppOpener.topHitBand([("Suggestions", [26, 412, 194, 442])], size: size))
    }

    /// The first Return only put composing letters in: a frame captured after it is Spotlight still, so the second
    /// Return goes at once, without a settled look and a read first (2026-11-27: ~9 s). One that changed: no quick one.
    func testAnUnchangedFrameAfterTheFirstReturnGetsTheSecondAtOnce() async throws {
        let topHit: [(text: String, box: [Int])] = [("Top Hit", [40, 150, 300, 190]), ("Calendar", [140, 400, 400, 440])]
        for (quick, keys, looks) in [(spotlight, ["enter", "enter"], 3), (app, ["enter"], 3)] {
            var queue: [Data?] = [home, spotlight, app]
            var sent: [String] = [], looked = 0
            var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in },
                                   look: { looked += 1; return queue.isEmpty ? nil : queue.removeFirst() },
                                   read: { [home, app] in $0 == home ? [] : $0 == app ? ["November", "Today"] : ["Calendar", "Calendar", "Top Hit"] },
                                   same: { $0 == $1 }, pause: { _ in })
            opener.readBoxes = { _ in (topHit, CGSize(width: 1000, height: 2000)) }
            opener.tapAt = { _ in XCTFail("no tap") }
            opener.freshAfter = { _ in quick }
            let result = try await opener.open("Calendar")
            XCTAssertEqual(result, .opened)
            XCTAssertEqual(sent.filter { $0 == "enter" }, keys)
            XCTAssertEqual(looked, looks)
        }
    }

    /// The device run of 2026-11-26: Settings came up on Return, and its title and its "Apps" and "Watch" rows were
    /// all words Spotlight had shown too. Spotlight's Top Hit header is gone: opened, no tap on the old row spot.
    func testAnAppSharingSpotlightsWordsIsOpenedOnceTheTopHitHeaderIsGone() async throws {
        let settingsApp = Data([6])
        var queue: [Data?] = [home, spotlight, settingsApp]
        var sent: [String] = [], tapped = 0
        var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home, settingsApp] in
                                   $0 == home ? [] : $0 == settingsApp ? ["Settings", "Apple Account", "Apps", "Watch"]
                                       : ["Top Hit", "Settings", "Suggestions", "Settings", "Apps", "Watch"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.big = { _, _ in true }
        opener.readBoxes = { _ in ([("Top Hit", [40, 150, 300, 190]), ("Settings", [140, 400, 400, 440])], CGSize(width: 1000, height: 2000)) }
        opener.tapAt = { _ in tapped += 1 }
        let result = try await opener.open("Settings")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0 == "enter" }, ["enter"])
        XCTAssertEqual(tapped, 0)
    }

    /// 2026-11-26 on the device: the look after Return was cut short and still showed Spotlight while Settings came
    /// up; a second Return and a tap on the old row spot went into Settings. One more look first: opened.
    func testAnAppComingUpLateGetsNoSecondReturnAndNoTap() async throws {
        let passing = Data([7])
        var queue: [Data?] = [home, spotlight, passing, app]
        var sent: [String] = [], tapped = 0, logs: [String] = []
        var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home, app] in $0 == home ? [] : $0 == app ? ["General", "Privacy"] : ["Top Hit", "Settings", "Settings"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.readBoxes = { _ in ([("Top Hit", [40, 150, 300, 190]), ("Settings", [140, 400, 400, 440])], CGSize(width: 1000, height: 2000)) }
        opener.tapAt = { _ in tapped += 1 }
        opener.log = { logs.append($0) }
        let result = try await opener.open("Settings")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0 == "enter" }, ["enter"])
        XCTAssertEqual(tapped, 0)
        XCTAssertTrue(logs.contains("open Settings via Spotlight: it came up after all"), "\(logs)")
    }

    /// Return commits composing letters. Tap the result only after Spotlight lists it.
    func testComposingLettersAreCommittedThenTheResultTapped() async throws {
        let composing = Data([4]), committed = Data([5])
        var queue: [Data?] = [home, composing, committed, committed, app]
        var sent: [String] = [], tapped: [CGPoint] = []
        var opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") }, type: { sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home, composing, app] in
                                   $0 == home ? [] : $0 == app ? ["Level 1", "Play"]
                                       : $0 == composing ? ["Pocket Chess", "pocket chess", "Apps"]
                                       : ["Pocket Chess", "Pocket Chess", "Top Hit"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.readBoxes = { [composing] frame in
            let field: (text: String, box: [Int]) = ("Pocket Chess", [100, 200, 500, 240])
            return (frame == composing ? [field] : [field, ("Pocket Chess", [100, 600, 500, 640])], CGSize(width: 1000, height: 2000))
        }
        opener.tapAt = { sent.append("tap"); tapped.append($0) }
        var logs: [String] = []
        opener.log = { logs.append($0) }
        let result = try await opener.open("Pocket Chess")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent, ["home", "key cmd+space", "key cmd+a", "key backspace", "type Pocket Chess", "key enter", "tap"])
        XCTAssertEqual(Double(tapped.last!.y), 0.31, accuracy: 0.001)
        XCTAssertTrue(logs.contains("open Pocket Chess via Spotlight: not listed → enter"), "\(logs)")
    }

    /// The device run of 2026-11-20: Return changed the frame but Spotlight still listed the app. Not "opened".
    func testStillOnSpotlightAfterReturnIsNotReportedOpened() async throws {
        let committed = Data([5])
        var queue: [Data?] = [home, spotlight, committed, home, spotlight, committed]
        var opener = AppOpener(home: {}, key: { _ in }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home] in $0 == home ? [] : ["Pocket Chess", "Pocket Chess", "Apps"] },
                               same: { $0 == $1 }, pause: { _ in })
        var logs: [String] = []
        opener.log = { logs.append($0) }
        let result = try await opener.open("Pocket Chess")
        XCTAssertEqual(result, .spotlightStayed)
        XCTAssertEqual(logs.filter { $0 == "open Pocket Chess via Spotlight: not listed → enter" }.count, AppOpener.tries)
        XCTAssertEqual(logs.last, "open Pocket Chess via Spotlight: still on Spotlight")
        XCTAssertTrue(AgentLoop.effect(["changed": .bool(true), "app": .str("Pocket Chess"), "opened": .str(result.rawValue)])
            .contains("tap its icon there"))
    }

    /// A Chinese phone on the 9-key pinyin layout (iOS 27): "beiwanglu" composes as "beiwang lu", Spotlight already
    /// lists 备忘录 as the Top Hit and the candidate bar shows it too. Return there committed the letters and searched
    /// "beiwanglu"; space first puts 备忘录 in, then Return opens the Top Hit. Pinyin is kept for the run.
    func testPinyinWithTheTopHitAndTheNameInTheCandidateBarGetsSpaceBeforeReturn() async throws {
        let composing = Data([4]), committed = Data([5])
        var queue: [Data?] = [home, composing, committed, app]
        var sent: [String] = [], seen = 0
        var opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") }, type: { sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home, composing, app] in
                                   $0 == home ? [] : $0 == app ? ["iCloud", "快速笔记"]
                                       : $0 == composing ? ["beiwang lu", "最佳搜索结果", "备忘录", "备忘录"] : ["备忘录", "最佳搜索结果", "备忘录"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.language = "zh-Hans"
        opener.big = { _, _ in true }
        opener.readBoxes = { [composing] frame in
            let top: [(text: String, box: [Int])] = [("最佳搜索结果", [40, 300, 400, 340]), ("备忘录", [140, 400, 400, 440])]
            return (frame == composing ? top + [("备忘录", [20, 1270, 240, 1300])] : top, CGSize(width: 1000, height: 2000))
        }
        opener.tapAt = { _ in sent.append("tap") }
        opener.pinyinSeen = { seen += 1 }
        let result = try await opener.open("备忘录")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent, ["home", "key cmd+space", "key cmd+a", "key backspace", "type beiwanglu", "key space", "key enter"])
        XCTAssertEqual(seen, 1)
    }

    /// The same phone with the candidate bar not read: Return commits "beiwanglu" and Spotlight lists a PDF and a web
    /// suggestion, no 备忘录. Spotlight is still up: never "opened" (it was, and the model flailed for 34 steps).
    func testReturnThatSearchedThePinyinLettersIsNotOpened() async throws {
        let composing = Data([4]), letters = Data([5])
        var queue: [Data?] = [home, composing, letters, home, composing, letters]
        var logs: [String] = [], sent: [String] = []
        var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home, composing] in
                                   $0 == home ? [] : $0 == composing ? ["beiwang lu", "最佳搜索结果", "备忘录"]
                                       : ["beiwanglu", "最佳搜索结果", "beiwanglu.pdf", "建议", "beiwanglu 是什么"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.language = "zh-Hans"
        opener.readBoxes = { [composing] frame in
            (frame == composing ? [("最佳搜索结果", [40, 300, 400, 340]), ("备忘录", [140, 400, 400, 440])]
                                : [("最佳搜索结果", [40, 300, 400, 340]), ("beiwanglu.pdf", [140, 400, 500, 440])],
             CGSize(width: 1000, height: 2000))
        }
        opener.tapAt = { _ in sent.append("tap") }
        opener.log = { logs.append($0) }
        let result = try await opener.open("备忘录")
        XCTAssertEqual(result, .spotlightStayed)
        XCTAssertFalse(sent.contains("tap"), "nothing of 备忘录 left to tap: \(sent)")
        XCTAssertTrue(logs.contains { $0.hasPrefix("open 备忘录 via Spotlight: still up (the name gone") }, "\(logs)")
        XCTAssertFalse(AgentLoop.effect(["changed": .bool(true), "app": .str("备忘录"), "opened": .str(result.rawValue)]).contains("is open"))
        // what tells Spotlight from the app that came up, the name not read
        XCTAssertTrue(AppOpener.stillSpotlight(["beiwang lu", "照片"], typed: "beiwanglu"), "the field still holds the letters")
        XCTAssertTrue(AppOpener.stillSpotlight(["Siri 建议", "日历"], typed: nil))
        XCTAssertFalse(AppOpener.stillSpotlight(["iCloud", "快速笔记"], typed: "beiwanglu"))
        XCTAssertFalse(AppOpener.stillSpotlight(["Calculator"], typed: nil), "an app showing the name it was typed as")
    }

    /// Pinyin found earlier in the run: the letters are committed with space at once, then Return opens the Top Hit.
    /// Not known (an English keyboard may be on): no space, as before.
    func testKnownPinyinCommitsTheLettersWithSpaceAtOnce() async throws {
        for (known, keys) in [(true, ["space", "enter"]), (false, ["enter"])] {
            var queue: [Data?] = [home, spotlight, app]
            var sent: [String] = []
            var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { sent.append("type \($0)") },
                                   look: { queue.isEmpty ? nil : queue.removeFirst() },
                                   read: { [home, app] in $0 == home ? [] : $0 == app ? ["iCloud"] : ["最佳搜索结果", "备忘录"] },
                                   same: { $0 == $1 }, pause: { _ in })
            opener.language = "zh-Hans"
            opener.big = { _, _ in true }
            opener.readBoxes = { _ in ([("最佳搜索结果", [40, 300, 400, 340]), ("备忘录", [140, 400, 400, 440])], CGSize(width: 1000, height: 2000)) }
            opener.tapAt = { _ in sent.append("tap") }
            opener.pinyinKnown = { known }
            let result = try await opener.open("备忘录")
            XCTAssertEqual(result, .opened, "known \(known)")
            XCTAssertEqual(sent.filter { !$0.hasPrefix("type") && !$0.hasPrefix("cmd") && $0 != "backspace" }, keys, "known \(known)")
        }
    }

    /// An app that shows its own name twice is the app, not Spotlight: nothing of Spotlight's is left on it.
    func testAnAppShowingItsNameTwiceIsOpened() async throws {
        var queue: [Data?] = [home, spotlight, app]
        let opener = AppOpener(home: {}, key: { _ in }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home, app] in $0 == home ? [] : $0 == app ? ["Notes", "iCloud Notes", "Folders"] : ["Notes", "Notes", "Apps"] },
                               same: { $0 == $1 }, pause: { _ in })
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .opened)
    }

    func testResultSpotsAreTheAppsNameOnly() {
        let size = CGSize(width: 1000, height: 2000)
        let spots = AppOpener.resultSpots([("微信", [0, 20, 100, 60]),  // status bar height: no
                                           ("WeChat Pay", [0, 300, 200, 340]), ("Wec…", [0, 500, 100, 540]), ("微信", [0, 800, 100, 840])],
                                          labels: ["WeChat", "微信"], size: size)
        XCTAssertEqual(spots.map { Double($0.y) }, [0.26, 0.41])
        XCTAssertTrue(AppOpener.resultSpots([("WeChat", [0, 0, 1, 1])], labels: ["WeChat"], size: .zero).isEmpty)
    }

    /// Spotlight on a Chinese iPhone 27 (2026-11-29, 学习通 typed as xuexitong; 540 x 1168): Top Hit card, then a web
    /// suggestion, then the app's page under 设置, then the field with its inline completion.
    static let chineseSpotlight: [(text: String, box: [Int])] = {
        var lines: [(text: String, box: [Int])] = [
            ("19:01", [60, 25, 120, 47]), ("最佳搜索结果", [22, 85, 145, 105]), ("学习通", [65, 234, 112, 252]),
            ("教育", [455, 180, 495, 200]), ("建议", [22, 308, 62, 328]), ("xuexitong", [78, 368, 185, 392]),
            ("设置", [22, 444, 62, 464]), ("在App中搜索", [366, 444, 492, 464]), ("学习通", [131, 520, 200, 544]),
            ("App", [131, 550, 168, 570]), ("xuexitong — 学习通", [68, 648, 280, 672]), ("......", [292, 735, 332, 755]),
        ]
        for (i, key) in "qwertyuiop".enumerated() {
            let x = 22 + 53 * i
            lines.append((String(key), [x, 790, x + 22, 820]))
        }
        lines.append(("123", [20, 1015, 60, 1040]))
        return lines
    }()

    func testTheChineseTopHitTakesReturnAndTheSettingsRowIsNotTheApp() {
        let size = CGSize(width: 540, height: 1168)
        let rows = AppOpener.resultRows(Self.chineseSpotlight, labels: ["学习通"], size: size)
        XCTAssertTrue(AppOpener.isTopHit(rows), "最佳搜索结果 is the Top Hit header: Return opens it")
        XCTAssertEqual(AppOpener.resultSpots(Self.chineseSpotlight, labels: ["学习通"], size: size).count, 1,
                       "the row under 设置 opens Settings: never tapped")
        XCTAssertFalse(AppOpener.onlyOnTheWeb(Self.chineseSpotlight, labels: ["学习通"], size: size))
        let noTopHitRead = Self.chineseSpotlight.filter { $0.text != "学习通" || $0.box[1] > 300 }
        XCTAssertTrue(AppOpener.resultSpots(noTopHitRead, labels: ["学习通"], size: size).isEmpty)
    }

    func testATapOnASpotlightWebOrSettingsRowIsHeldOnce() {
        let lines = Self.chineseSpotlight, (w, h) = (540, 1168)
        func y(_ px: Int) -> Double { Double(px) / Double(h) * 1000 }
        XCTAssertEqual(SpotlightRowGuard.row(at: 250, y(380), lines: lines, w: w, h: h), .web)
        XCTAssertEqual(SpotlightRowGuard.row(at: 930, y(380), lines: lines, w: w, h: h), .web, "its arrow too")
        XCTAssertEqual(SpotlightRowGuard.row(at: 300, y(532), lines: lines, w: w, h: h), .settings)
        XCTAssertNil(SpotlightRowGuard.row(at: 164, y(180), lines: lines, w: w, h: h), "the Top Hit")
        XCTAssertNil(SpotlightRowGuard.row(at: 300, y(660), lines: lines, w: w, h: h), "the search field")
        let notSpotlight = lines.filter { !["最佳搜索结果", "在App中搜索"].contains($0.text) }
        XCTAssertNil(SpotlightRowGuard.row(at: 250, y(380), lines: notSpotlight, w: w, h: h), "建议 in an app is not Spotlight")
        let tap: JObject = ["action": .str("tap"), "x": .int(250), "y": .int(Int(y(380)))]
        let why = SpotlightRowGuard.held(tap, lines: lines, w: w, h: h, steps: [])
        XCTAssertEqual(why, SpotlightRowGuard.reason(.web))
        var held = tap
        held["result"] = .str(why ?? "")
        XCTAssertNil(SpotlightRowGuard.held(tap, lines: lines, w: w, h: h, steps: [held]), "the second answer goes")
        let settings: JObject = ["action": .str("tap"), "x": .int(300), "y": .int(Int(y(532)))]
        XCTAssertNotNil(SpotlightRowGuard.held(settings, lines: lines, w: w, h: h, steps: [held]), "once per kind")
    }

    func testAWebSuggestionIsNotTheApp() {
        // 2026-11-25: 汽水音乐 not installed; Spotlight listed it only under Suggestions (a Chrome search)
        let size = CGSize(width: 1000, height: 2000)
        let lines: [(text: String, box: [Int])] = [
            ("Suggestions", [40, 150, 300, 190]), ("汽水音乐", [140, 250, 400, 290]),
            ("Manina AI", [40, 400, 300, 440]), ("测1 汽水音乐", [140, 520, 500, 560]),
            ("Search in Apps", [40, 700, 400, 740]), ("Search App Store", [140, 800, 600, 840]),
        ]
        XCTAssertTrue(AppOpener.resultSpots(lines, labels: ["汽水音乐"], size: size).isEmpty)
        XCTAssertTrue(AppOpener.onlyOnTheWeb(lines, labels: ["汽水音乐"], size: size))
        let installed: [(text: String, box: [Int])] = [("Top Hit", [40, 150, 300, 190]), ("汽水音乐", [140, 250, 400, 290]),
                                                       ("Suggestions", [40, 350, 300, 390]), ("汽水音乐", [140, 450, 400, 490])]
        XCTAssertEqual(AppOpener.resultSpots(installed, labels: ["汽水音乐"], size: size).map { Double($0.y) }, [0.135])
        XCTAssertFalse(AppOpener.onlyOnTheWeb(installed, labels: ["汽水音乐"], size: size))
    }

    func testSpotlightThatNeverCameUpIsTriedAgainWithoutReturn() async throws {
        var sent: [String] = []
        var queue: [Data?] = [home, home, home, spotlight, app]
        let opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") }, type: { sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home] in $0 == home ? [] : ["Notes", "Notes"] },  // the Home Screen lists no results
                               same: { $0 == $1 }, pause: { _ in })
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0 == "key cmd+space" }.count, 2)
        XCTAssertEqual(sent.filter { $0 == "key enter" }.count, 1)
    }

    func testThisAppInFrontIsNotTheOpenedApp() async throws {
        let result = try await opener([home, spotlight, app, home, spotlight, app], own: true) { _ in }.open("Notes")
        XCTAssertEqual(result, .notOpened)
    }

    func testWithoutAScreenTheKeysGoOutUnchecked() async throws {
        var sent: [String] = []
        let result = try await opener([]) { sent.append($0) }.open("Notes")
        XCTAssertEqual(result, .unchecked)
        XCTAssertEqual(sent, ["home", "key cmd+space", "key cmd+a", "key backspace", "type Notes"])
    }

    func testListedNeedsTheNameBeyondTheSearchField() {
        XCTAssertFalse(AppOpener.listed("Notes", in: ["notes"]))
        XCTAssertTrue(AppOpener.listed("Notes", in: ["notes", "Notes"]))
        XCTAssertTrue(AppOpener.listed("App Store", in: ["App Store", "AppStore"]))
        XCTAssertTrue(AppOpener.listed("Microsoft Outlook", in: ["Microsoft Outlook", "Microsoft Ou…"]))
        XCTAssertFalse(AppOpener.listed("Microsoft Outlook", in: ["Microsoft Outlook", "Mi…"]))
        XCTAssertFalse(AppOpener.listed("", in: ["", ""]))
    }

    func testTheModelSeesWhatOpenFound() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.openResult = .notFound
        let actor = FakeModel { _ in "THINK: open it\nDO: open Notes" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        _ = try await agent.step()
        XCTAssertEqual(phone.calls, ["open Notes"])
        let line = AgentLoop.effect(try XCTUnwrap(agent.steps.last))
        XCTAssertTrue(line.contains("Spotlight lists no app named Notes"), line)
    }

    /// Home that stayed in the app says so on the step, instead of "screen changed" alone.
    func testAHomeThatStayedInTheAppSaysSo() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.homeMissed = true
        let actor = FakeModel { _ in "THINK: leave\nDO: home" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        _ = try await agent.step()
        let line = AgentLoop.effect(try XCTUnwrap(agent.steps.last))
        XCTAssertTrue(line.contains("Home did NOT reach the Home Screen"), line)
    }

    /// The third open in a run that fails on the iPhone side (any apps): Home and the icon once more, then the user
    /// is asked. Stop ends the run as open_stuck (a stall), never done; Continue lets the model go on.
    func testThreeStuckOpensStopForHelpAndEndAsOpenStuck() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.openResults = [.stuckInApp, .notUp, .spotlightStayed]
        var n = 0
        let actor = FakeModel { _ in
            n += 1
            return n <= 3 ? "THINK: next app\nDO: open App\(n)" : "THINK: skipped them\nDO: done all done"
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        var asked: [String] = []
        agent.onHelp = { asked.append($0); return .stop }
        await agent.run()
        XCTAssertEqual(asked, [AgentLoop.openStuckReason])
        XCTAssertEqual(phone.calls.filter { $0.hasPrefix("open") }, ["open App1", "open App2", "open App3"])
        XCTAssertEqual(agent.steps.last?["action"], .str("fail"))
        let end = RunEnd(steps: agent.steps, moves: 3, calls: 3, firmware: nil)
        XCTAssertEqual(end.reason, .stall)
        XCTAssertEqual(end.json["error"] as? String, AgentLoop.openStuckCause)
    }

    func testContinueAfterTheOpenStuckAskGoesOnAndCountsAgain() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.openResults = [.stuckInApp, .stuckInApp, .stuckInApp, .opened]
        var n = 0
        let actor = FakeModel { _ in
            n += 1
            return n <= 4 ? "THINK: next app\nDO: open App\(n)" : "THINK: there\nDO: done ok"
        }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        var asked = 0
        agent.onHelp = { _ in asked += 1; return .resume }
        await agent.run()
        XCTAssertEqual(asked, 1)
        XCTAssertEqual(agent.steps.last?["action"], .str("done"))
        XCTAssertEqual(AgentLoop.failedOpens(agent.steps, from: agent.openStuckFrom), 0, "counted again after Continue")
    }

    /// No Pinyin through ctrl+space (a third-party keyboard and English, back and forth): the model is told once to
    /// switch with the globe key's menu, the user is not asked yet.
    func testNoPinyinFirstHasTheModelSwitchWithTheGlobeKey() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.typeNote = "no pinyin"
        phone.noPinyin = true
        let actor = FakeModel { _ in "THINK: type it\nDO: type 你好" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        var asked = 0
        agent.onHelp = { _ in asked += 1; return .resume }
        _ = try await agent.step()
        XCTAssertEqual(asked, 0)
        XCTAssertTrue(agent.globeSwitchTold)
        let line = AgentLoop.effect(try XCTUnwrap(agent.steps.last))
        XCTAssertTrue(line.contains("tap and hold the globe key"), line)
        XCTAssertTrue(line.contains("简体拼音"), line)
    }

    /// Still no Pinyin after the model's switch: the user is asked; Continue types the rest again.
    func testNoPinyinAsksTheUserAndTypesAgainAfterContinue() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.typeNote = "no pinyin"
        var typed = 0
        phone.onType = { typed += 1; if typed == 2 { phone.typeNote = nil } }
        let actor = FakeModel { _ in "THINK: type it\nDO: type 你好" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        var asked: [String] = []
        agent.onHelp = { asked.append($0); return .resume }
        phone.noPinyin = true
        agent.globeSwitchTold = true
        _ = try await agent.step()
        XCTAssertEqual(asked, [AgentLoop.noPinyinReason])
        XCTAssertEqual(typed, 2)
        XCTAssertEqual(agent.steps.last?["result"], .str(AgentLoop.typedWhole))
    }

    /// Stop at that ask (the second miss, after the globe key) ends the run as no_pinyin (a stall), not as the model's fail.
    func testStopAtTheNoPinyinAskEndsAsNoPinyin() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.typeNote = "no pinyin"
        phone.noPinyin = true
        var n = 0
        let actor = FakeModel { _ in n += 1; return n <= 2 ? "THINK: type it\nDO: type 你好" : "THINK: x\nDO: done ok" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        agent.onHelp = { _ in .stop }
        await agent.run()
        let end = RunEnd(steps: agent.steps, moves: 1, calls: 1, firmware: nil)
        XCTAssertEqual(end.reason, .stall)
        XCTAssertEqual(end.json["error"] as? String, AgentLoop.noPinyinCause)
    }

    func testTheModelSeesWhatTypingCouldNotType() async throws {
        let phone = FakeGestures(), screen = FakeScreen()
        phone.typeNote = "\"龘\" is not among the candidates for da (cleared)"
        let actor = FakeModel { _ in "THINK: type it\nDO: type 龘" }
        let agent = AgentLoop(phone: phone, screen: screen, actor: actor, planner: nil, trace: nil)
        _ = try await agent.step()
        let line = AgentLoop.effect(try XCTUnwrap(agent.steps.last))
        XCTAssertTrue(line.contains("typing stopped: If the screen already lists"), line)  // a listed target first
        XCTAssertTrue(line.contains("tap it instead of typing more. \"龘\" is not among"), line)
    }

    /// The results come up after the first look: an empty field over Siri Suggestions, then "WeChat" in the field
    /// (2026-11-12). It looks again instead of typing 微信 next.
    func testResultsThatLagTheTypingAreLookedAtAgain() async throws {
        var sent: [String] = []
        let early = Data([4])
        var queue: [Data?] = [home, early, spotlight, app]
        let opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") }, type: { sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [early] in $0 == early ? ["Siri Suggestions", "WeChat"] : ["WeChat", "WeChat"] },
                               same: { $0 == $1 }, pause: { _ in })
        let result = try await opener.open("WeChat")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0.hasPrefix("type") }, ["type WeChat"])
        XCTAssertEqual(sent.filter { $0 == "key enter" }.count, 1)
    }

    /// cmd+space brought nothing up (2026-11-13): the next try taps the Home Screen's Search button instead.
    func testSearchButtonWhenCmdSpaceBringsNothingUp() async throws {
        var sent: [String] = []
        var queue: [Data?] = [home, home, home, spotlight, app]
        var opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") }, type: { sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home] in $0 == home ? [] : ["Notes", "Notes"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.searchButton = { sent.append("search button"); return true }
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0 == "key cmd+space" }.count, 1)
        XCTAssertEqual(sent.filter { $0 == "search button" }.count, 1)
        sent = []
        queue = [home, spotlight, app]
        let again = try await opener.open("Notes")
        XCTAssertEqual(again, .opened)
        XCTAssertEqual(sent.filter { $0 == "key cmd+space" }.count, 1, "the next open tries cmd+space first again")
        XCTAssertEqual(sent.filter { $0 == "search button" }.count, 0)
    }

    /// cmd+space brought nothing up (the app in front still): no cmd+a, backspace or name goes into that app; the
    /// Search button next. A picture one frame behind is not taken for "nothing": only two looks that both match.
    func testNothingTypedIntoTheAppInFrontWhenSpotlightDidNotComeUp() async throws {
        var sent: [String] = []
        var queue: [Data?] = [home, home, spotlight, app]
        var glances: [Data?] = [home, home, home]  // three looks, all the Home Screen
        var opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") }, type: { sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home] in $0 == home ? [] : ["Notes", "Notes"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.glance = { glances.isEmpty ? self.spotlight : glances.removeFirst() }
        opener.searchButton = { sent.append("search button"); return true }
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .opened)
        let beforeButton = sent.prefix { $0 != "search button" }
        XCTAssertFalse(beforeButton.contains("key cmd+a"), "nothing cleared in the app in front")
        XCTAssertFalse(beforeButton.contains { $0.hasPrefix("type") }, "nothing typed into it")
        XCTAssertEqual(sent.filter { $0 == "search button" }.count, 1)

        sent = []
        queue = [home, spotlight, app]
        glances = [home, spotlight]  // one stale frame, then Spotlight: typed at once
        _ = try await opener.open("Notes")
        XCTAssertEqual(sent.filter { $0 == "search button" }.count, 0)
        XCTAssertTrue(sent.contains("type Notes"))
    }

    /// The picture runs behind: Spotlight shows on the third look. Typed then, with no second cmd+space (a toggle:
    /// it closed the Spotlight that had come up, 2026-11-27).
    func testALaggingPictureGetsNoSecondCmdSpace() async throws {
        var sent: [String] = []
        var queue: [Data?] = [home, spotlight, app]
        var glances: [Data?] = [home, home]
        var opener = AppOpener(home: { sent.append("home") }, key: { sent.append("key \($0)") }, type: { sent.append("type \($0)") },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home] in $0 == home ? [] : ["Notes", "Notes"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.glance = { glances.isEmpty ? self.spotlight : glances.removeFirst() }
        opener.searchButton = { sent.append("search button"); return true }
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0 == "key cmd+space" }.count, 1, "\(sent)")
        XCTAssertEqual(sent.filter { $0 == "search button" }.count, 0)
    }

    /// Past the budget no new try starts: the model gets why the last try failed (here not_up) and decides.
    func testAnOpenStopsTryingAfterItsBudget() async throws {
        var t = 0.0
        var queue: [Data?] = [home, home, home, home, home, home]
        var opener = AppOpener(home: { t += 16 }, key: { _ in }, type: { _ in },
                               look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { _ in [] }, same: { $0 == $1 }, pause: { _ in })
        opener.clock = { t }
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .notUp)
        XCTAssertEqual(t, 16, "one try only: the second would start past 15 s")
    }

    /// A row tap that changed nothing past the budget (it missed): one Return still goes before not_opened
    /// (2026-11-27 case 22: Safari listed, the tap at the screen's edge did nothing, the open gave up).
    func testAMissedRowTapPastTheBudgetStillGetsReturn() async throws {
        var t = 0.0
        var queue: [Data?] = [home, spotlight, spotlight, spotlight, app]
        var sent: [String] = []
        var opener = AppOpener(home: {}, key: { sent.append($0) }, type: { _ in }, look: { queue.isEmpty ? nil : queue.removeFirst() },
                               read: { [home, app] in $0 == home ? [] : $0 == app ? ["Shopping list"] : ["Notes", "Notes", "Top Hit"] },
                               same: { $0 == $1 }, pause: { _ in })
        opener.clock = { t }
        opener.readBoxes = { _ in ([("Notes", [100, 600, 300, 640])], CGSize(width: 1000, height: 2000)) }
        opener.tapAt = { _ in t += 20 }
        let result = try await opener.open("Notes")
        XCTAssertEqual(result, .opened)
        XCTAssertEqual(sent.filter { $0 == "enter" }.count, 1, "\(sent)")
    }

    /// A tap on the AssistiveTouch button's spot opened its menu (2026-11-27: Calendar's 28th, a route panel's X):
    /// the button at the right edge's middle is in the way of a tap within its disc, and goes to the other half.
    func testATapUnderTheAssistiveTouchButtonMovesItAside() {
        let button = CGPoint(x: 0.92, y: 0.50), aspect = 390.0 / 844.0
        XCTAssertTrue(AssistiveButton.covers(button, tap: CGPoint(x: 0.90, y: 0.51), aspect: aspect))
        XCTAssertTrue(AssistiveButton.covers(button, tap: CGPoint(x: 0.95, y: 0.48), aspect: aspect))
        XCTAssertFalse(AssistiveButton.covers(button, tap: CGPoint(x: 0.70, y: 0.50), aspect: aspect), "left of it")
        XCTAssertFalse(AssistiveButton.covers(button, tap: CGPoint(x: 0.92, y: 0.58), aspect: aspect), "the row below")
        XCTAssertEqual(AssistiveButton.aside(button, from: CGPoint(x: 0.9, y: 0.51)), CGPoint(x: 0.92, y: 0.22))
        XCTAssertEqual(AssistiveButton.aside(button, from: CGPoint(x: 0.9, y: 0.49)), CGPoint(x: 0.92, y: 0.78))
        // the menu as read in a trace frame (20261127-163027/039): Notification / Center / Custom / Siri / Device / Home …
        XCTAssertTrue(AssistiveButton.menuShown(["November", "Notification", "Center", "Custom", "Siri", "Device", "Home",
                                                 "Control", "Center", "Today"]))
        XCTAssertFalse(AssistiveButton.menuShown(["Settings", "Home", "Device", "General"]), "a settings page")
    }

    func testTheHomeKeyFlicksWhenItMissedUnderAnAnimatedApp() {
        XCTAssertTrue(Pointer.needsFlick(changed: false, again: false, stayed: false), "nothing changed")
        XCTAssertTrue(Pointer.needsFlick(changed: true, again: true, stayed: false), "home again, little change")
        XCTAssertTrue(Pointer.needsFlick(changed: true, again: false, stayed: true), "a sheet that moves by itself, its words still there")
        XCTAssertFalse(Pointer.needsFlick(changed: true, again: false, stayed: false), "a small change that left the app's words")
    }

    func testTheSearchPillIsFoundLowOnTheScreenAndCoversItsIcon() {
        let size = CGSize(width: 1000, height: 2000)
        let pill = SearchPill.label([("Calendar", [100, 300, 260, 340]), ("Q Search", [440, 1640, 560, 1680])], size: size)
        XCTAssertEqual(pill?.minX ?? 0, 0.44, accuracy: 0.001)
        XCTAssertTrue(SearchPill.covers(pill!, CGPoint(x: 0.5, y: 0.83)))
        XCTAssertTrue(SearchPill.covers(pill!, CGPoint(x: 0.38, y: 0.83)), "the magnifier left of the label")
        XCTAssertFalse(SearchPill.covers(pill!, CGPoint(x: 0.5, y: 0.9)), "the dock")
        XCTAssertNotNil(SearchPill.label([("搜索", [460, 1640, 540, 1680])], size: size))
        XCTAssertNotNil(SearchPill.label([("Q 検索", [440, 1640, 560, 1680])], size: size), "a Japanese Home Screen")
        XCTAssertNil(SearchPill.label([("Search", [440, 120, 560, 160])], size: size), "an app's own search field at the top")
        // Settings on iOS 27: left-aligned search fields low on the screen (measured at 73% and 93%, x 0.18)
        XCTAssertNil(SearchPill.label([("Search", [180, 1452, 320, 1492]), ("Search", [175, 1862, 313, 1902])], size: size))
    }
}
