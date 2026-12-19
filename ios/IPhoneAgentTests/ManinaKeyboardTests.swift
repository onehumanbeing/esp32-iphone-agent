import CoreGraphics
import UIKit
import XCTest
@testable import IPhoneAgent

/// The Manina keyboard: its keys, the app-to-keyboard handoff, and the agent's switch there and back.
@MainActor final class ManinaKeyboardTests: XCTestCase {
    // MARK: Keys

    func testLettersHaveShiftDeleteAndTheBottomRow() {
        let rows = KeyboardKeys.rows(.letters, shifted: false, globe: false)
        XCTAssertEqual(rows.count, 4)
        XCTAssertEqual(rows[0].first, .char("q"))
        XCTAssertEqual(rows[2].first, .shift)
        XCTAssertEqual(rows[2].last, .delete)
        XCTAssertEqual(rows[3], [.layer(.numbers), .space, .char("，"), .newline], "no mic key")
        XCTAssertFalse(rows.joined().contains(.globe), "Face ID iPhones show the system globe under the keyboard")
    }

    func testShiftUppercasesAndGlobeIsThereWhenAsked() {
        let rows = KeyboardKeys.rows(.letters, shifted: true, globe: true)
        XCTAssertEqual(rows[0].first, .char("Q"))
        XCTAssertEqual(rows[3][1], .globe)
    }

    func testNumbersCarryEnglishAndTheOtherLayerChinesePunctuation() {
        let numbers = KeyboardKeys.rows(.numbers, shifted: false, globe: false).joined()
        for mark in [".", ",", "?", "!", "'", "\"", ":", ";", "@"] { XCTAssertTrue(numbers.contains(.char(mark)), mark) }
        for digit in "0123456789" { XCTAssertTrue(numbers.contains(.char(String(digit)))) }
        XCTAssertTrue(numbers.contains(.layer(.chinese)))
        let chinese = KeyboardKeys.rows(.chinese, shifted: false, globe: false).joined()
        for mark in ["，", "。", "？", "！", "、", "：", "；", "“", "”", "《", "》", "（", "）", "…"] {
            XCTAssertTrue(chinese.contains(.char(mark)), mark)
        }
        XCTAssertEqual(KeyboardKeys.rows(.chinese, shifted: false, globe: false)[3].first, .layer(.letters))
    }

    func testKeysTypeWhatTheyShow() {
        XCTAssertEqual(KeyboardKeys.text(.char("。")), "。")
        XCTAssertEqual(KeyboardKeys.text(.space), " ")
        XCTAssertEqual(KeyboardKeys.text(.newline), "\n")
        XCTAssertNil(KeyboardKeys.text(.globe))
        XCTAssertNil(KeyboardKeys.text(.layer(.numbers)))
    }

    // MARK: Handoff

    func testOnlyFreshNewRequestsGoIn() {
        let request = KeyboardBridge.Request(id: "a", text: "你好", sent: 100)
        XCTAssertTrue(KeyboardBridge.fresh(request, last: nil, now: 101))
        XCTAssertFalse(KeyboardBridge.fresh(request, last: "a", now: 101), "taken already")
        XCTAssertFalse(KeyboardBridge.fresh(request, last: nil, now: 130), "a suspended app's request, 30 s on")
        XCTAssertFalse(KeyboardBridge.fresh(request, last: nil, now: 90), "from the future: a clock that jumped")
    }

    func testAvailabilityNeedsTheKeyboardOnAndFullAccess() {
        let id = "sh.example.app.keyboard"
        XCTAssertEqual(KeyboardAvailability.listed(["en_US@sw=QWERTY", id], id: id), true)
        XCTAssertEqual(KeyboardAvailability.listed(["en_US@sw=QWERTY"], id: id), false)
        XCTAssertNil(KeyboardAvailability.listed(nil, id: id))
        let state = KeyboardBridge.State(visible: false, fullAccess: true, at: 0, pid: 1)
        XCTAssertTrue(KeyboardAvailability.ready(listed: true, state: state))
        XCTAssertTrue(KeyboardAvailability.ready(listed: nil, state: state), "iOS did not say: the keyboard's word counts")
        XCTAssertFalse(KeyboardAvailability.ready(listed: false, state: state), "turned off since it reported")
        XCTAssertFalse(KeyboardAvailability.ready(listed: true, state: nil), "never shown with Full Access")
    }

    func testNonASCIITextGoesThroughTheKeyboard() {
        XCTAssertFalse(AgentLoop.typesThroughKeyboard("hello, world 123"))
        XCTAssertTrue(AgentLoop.typesThroughKeyboard("你好，世界！"))
        XCTAssertTrue(AgentLoop.typesThroughKeyboard("café"))
        XCTAssertTrue(AgentLoop.typesThroughKeyboard("こんにちは"))
    }

    func testTheMenuIsLookedForInLaterFramesToo() async {
        var reads = 0, waits = 0
        let late = await ManinaTyper.poll(within: 5, { () -> Int? in reads += 1; return reads == 3 ? 7 : nil },
                                          next: { waits += 1 })
        XCTAssertEqual(late, 7, "the frame with the menu came two frames after the release")
        XCTAssertEqual(waits, 2)
        let never = await ManinaTyper.poll(within: 0.05, { () -> Int? in nil },
                                           next: { try? await Task.sleep(nanoseconds: 20_000_000) })
        XCTAssertNil(never, "no menu: gives up when the time is up")
    }

    func testGlobeSpotOnlyOnFaceIDiPhones() {
        XCTAssertEqual(Pointer.globeSpot(aspect: 1125.0 / 2436, pad: false), CGPoint(x: 0.114, y: 0.95))
        XCTAssertNil(Pointer.globeSpot(aspect: 750.0 / 1334, pad: false), "Home button: the globe is in the keyboard")
        XCTAssertNil(Pointer.globeSpot(aspect: 0.46, pad: true))
    }

    // MARK: The agent's type action

    func testTypedThroughTheKeyboardIsNotTypedAgain() async throws {
        let phone = FakeGestures()
        phone.manina = .typed(restored: true)
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        let note = try await agent.perform(["action": .str("type"), "text": .str("你好，世界！这是一句测试。")])
        XCTAssertEqual(phone.calls, ["manina"])
        XCTAssertEqual(note?.value, AgentLoop.typedWhole)
    }

    func testWithoutTheKeyboardTheOldWayTypes() async throws {
        for outcome in [nil, ManinaTyper.Outcome.skipped("the Manina keyboard is not on", restored: true)] {
            let phone = FakeGestures()
            phone.manina = outcome
            let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
            _ = try await agent.perform(["action": .str("type"), "text": .str("上海西岸")])
            XCTAssertEqual(phone.calls, outcome == nil ? ["type"] : ["manina", "type"])
        }
    }

    /// With the Manina keyboard ready, the model is told `type` takes any script; without it, the old lines stay.
    func testTheModelIsToldEveryScriptTypesWhenTheKeyboardIsReady() {
        let prompt = Prompts.actor(for: .phone)
        for (old, _) in Prompts.anyScriptLines { XCTAssertTrue(prompt.contains(old), "the prompt line moved: \(old)") }
        let any = Prompts.anyScript(prompt)
        for (old, new) in Prompts.anyScriptLines {
            XCTAssertFalse(any.contains(old))
            XCTAssertTrue(any.contains(new))
        }
        XCTAssertTrue(any.contains("Japanese"))
        let phone = FakeGestures()
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        XCTAssertTrue(agent.actorPrompt.contains(Prompts.anyScriptLines[1].0), "not ready: the board's limits stand")
        phone.anyScript = true
        XCTAssertTrue(agent.actorPrompt.contains(Prompts.anyScriptLines[1].1))
        XCTAssertFalse(agent.actorPrompt.contains(Prompts.anyScriptLines[1].0))
    }

    func testEveryNonLatinScriptGoesThroughTheKeyboard() {
        for text in ["こんにちは", "안녕하세요", "Здравствуйте", "مرحبا", "Xin chào", "สวัสดี", "¡Hola!", "Grüß Gott", "你好"] {
            XCTAssertTrue(AgentLoop.typesThroughKeyboard(text), text)
        }
        XCTAssertFalse(AgentLoop.typesThroughKeyboard("Hello, welcome to Manina!"))
    }

    func testPlainEnglishNeverTouchesTheKeyboard() async throws {
        let phone = FakeGestures()
        phone.manina = .typed(restored: true)
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        _ = try await agent.perform(["action": .str("type"), "text": .str("hello")])
        XCTAssertEqual(phone.calls, ["type"])
    }

    // MARK: Switching there and back (ManinaTyper)

    /// A phone whose globe menu lists the user's keyboard at `current`, Emoji at `emoji` and Manina at `manina`; with
    /// Manina in use the menu is drawn `shift` lower. A globe tap goes back and forth between the last two keyboards.
    final class Phone {
        var current = 0.6, emoji = 0.7, manina: Double? = 0.8, shift = 0.0
        var up = false  // the Manina keyboard is on screen
        var onEmoji = false  // a keyboard that is neither the user's nor Manina is on screen
        var menus = 0, picks: [Double] = [], inserted: [String] = [], globes = 0
        var menuOpens = true, takes = true, comesUp = true, goesBack = true, globeGoesBack = true
        var readsHighlightedManina = true  // false: Manina's white name on blue is not read
        var menuFromNow: Int?  // menus from this one on do not open
        var looks = true  // the keyboard's look can be read
        var hidden = false, reveals = 0  // the on-screen keyboard hidden by the board's
        var focus: Bool?  // what the field check finds (nil: could not tell)

        var moved: Double { up ? shift : 0 }

        func typer(enabled: Bool = true) -> ManinaTyper {
            var typer = ManinaTyper(
                enabled: { enabled },
                showing: { self.up },
                openMenu: {
                    self.menus += 1
                    guard self.menuOpens, !self.hidden, self.menus < (self.menuFromNow ?? .max) else { return nil }
                    let highlight = self.up ? (self.manina ?? 0) : self.onEmoji ? self.emoji : self.current
                    let read = self.up && !self.readsHighlightedManina ? nil : self.manina
                    return ManinaTyper.Menu(current: highlight + self.moved, manina: read.map { $0 + self.moved })
                },
                pick: { y in
                    self.picks.append(y)
                    let row = y - self.moved
                    if let m = self.manina, abs(row - m) < 0.01 { self.up = self.comesUp; self.onEmoji = false }
                    else if abs(row - self.emoji) < 0.01 { self.up = false; self.onEmoji = true }
                    else if abs(row - self.current) < 0.01, self.goesBack { self.up = false; self.onEmoji = false }
                },
                insert: { text in self.inserted.append(text); return self.takes })
            typer.tapGlobe = {
                self.globes += 1
                guard self.globeGoesBack else { return }
                if self.up { self.up = false } else { self.up = true; self.onEmoji = false }
            }
            typer.look = {
                guard self.looks, !self.hidden else { return nil }
                return KeyboardLook(cells: [self.up ? 2 : self.onEmoji ? 3 : 1].flatMap { Array(repeating: UInt8($0 * 60), count: 50) })
            }
            typer.reveal = {
                self.reveals += 1
                guard self.hidden else { return false }
                self.hidden = false
                return true
            }
            typer.field = { self.focus }
            typer.comeUp = 0.05
            return typer
        }

        var usersKeyboardUp: Bool { !up && !onEmoji }
    }

    func testMixedScriptHandoffPreservesOneInsertionAndRestoresKeyboard() async throws {
        for text in ["朝のBlue Train 42号", "ABCとカタカナ、xyz！", "雨☔️ then 晴れ", "図書室 A-3\nOpen 9:30"] {
            XCTAssertTrue(AgentLoop.typesThroughKeyboard(text))
            let phone = Phone()
            let field = UITextView()
            var typer = phone.typer()
            var insertions = 0
            typer.insert = { value in
                XCTAssertTrue(phone.up)
                let request = KeyboardBridge.Request(id: "sample", text: value, sent: 10)
                guard let data = try? JSONEncoder().encode(request),
                      let decoded = try? JSONDecoder().decode(KeyboardBridge.Request.self, from: data),
                      KeyboardBridge.fresh(decoded, last: nil, now: 11) else { return false }
                insertions += 1
                field.insertText(decoded.text)
                return field.text == text
            }
            let result = try await typer.type(text)
            XCTAssertEqual(result, .typed(restored: true))
            XCTAssertEqual(insertions, 1)
            XCTAssertEqual(Array(field.text.utf8), Array(text.utf8))
            XCTAssertTrue(phone.usersKeyboardUp)
        }
    }

    func testSwitchesToManinaTypesAndPutsTheUsersKeyboardBack() async throws {
        let phone = Phone()
        let outcome = try await phone.typer().type("你好，世界！")
        XCTAssertEqual(outcome, .typed(restored: true))
        XCTAssertEqual(phone.picks, [0.8, 0.6], "Manina, then the checked menu closed on the user's row")
        XCTAssertEqual(phone.globes, 1, "back with one globe tap")
        XCTAssertEqual(phone.inserted, ["你好，世界！"])
        XCTAssertTrue(phone.usersKeyboardUp)
    }

    func testAMenuDrawnLowerIsFollowed() async throws {
        let phone = Phone()
        phone.shift = 0.06  // iPhone X, iOS 16: with Manina in use the menu sits lower
        let got = try await phone.typer().type("你好")
        XCTAssertEqual(got, .typed(restored: true))
        phone.globeGoesBack = false
        let picked = try await phone.typer().type("你好")
        XCTAssertEqual(picked, .typed(restored: true))
        XCTAssertEqual(phone.picks.count, 5)
        XCTAssertEqual(phone.picks[3], 0.66, accuracy: 1e-9, "no globe: the old row, moved with the menu")
        XCTAssertTrue(phone.usersKeyboardUp)
    }

    func testTheKeyboardsLinesAreTakenOnce() throws {
        guard KeyboardBridge.defaults != nil else { throw XCTSkip("no App Group container here") }
        _ = KeyboardBridge.takeEvents()
        KeyboardBridge.event("appear")
        XCTAssertEqual(KeyboardBridge.takeEvents().count, 1)
        XCTAssertTrue(KeyboardBridge.takeEvents().isEmpty)
    }

    func testNotOnMeansNoGestureAtAll() async throws {
        let phone = Phone()
        let got = try await phone.typer(enabled: false).type("你好")
        XCTAssertEqual(got, .skipped("the Manina keyboard is not on", restored: true))
        XCTAssertEqual(phone.menus, 0)
        XCTAssertTrue(phone.picks.isEmpty)
    }

    func testAlreadyUpTheTextGoesInWithoutSwitching() async throws {
        let phone = Phone()
        phone.up = true
        let got = try await phone.typer().type("好")
        XCTAssertEqual(got, .typed(restored: true))
        XCTAssertEqual(phone.menus, 0)
        XCTAssertTrue(phone.up, "the user's own choice stays")
    }

    func testNoMenuNothingChanges() async throws {
        let phone = Phone()
        phone.menuOpens = false
        let got = try await phone.typer().type("好")
        XCTAssertEqual(got, .skipped("the globe key's menu did not open", restored: true))
        XCTAssertTrue(phone.picks.isEmpty)
        XCTAssertEqual(phone.menus, 1, "a keyboard on screen: the globe is not held again")
    }

    func testAKeyboardHiddenByTheBoardIsShownAndTheGlobeHeldAgain() async throws {
        let phone = Phone()
        phone.hidden = true
        let got = try await phone.typer().type("好")
        XCTAssertEqual(got, .typed(restored: true))
        XCTAssertEqual(phone.reveals, 1)
        XCTAssertEqual(phone.menus, 3, "no menu, the menu after eject, the check after the switch back")
    }

    /// On our test phone, the search field had lost its focus; the globe's hold landed on the page and the pinyin
    /// that followed went nowhere. No keyboard and none comes up: nothing is held or tapped.
    func testNoFieldInFocusHoldsNothing() async throws {
        let phone = Phone()
        phone.focus = false
        let got = try await phone.typer().type("上海世博会 咖啡")
        XCTAssertEqual(got, .skipped(ManinaTyper.noField, restored: true))
        XCTAssertEqual(phone.menus, 0, "the globe is not held")
        XCTAssertEqual(phone.picks, [])
        XCTAssertEqual(phone.inserted, [])
        phone.focus = nil  // could not tell: the menu as before
        let again = try await phone.typer().type("好")
        XCTAssertEqual(again, .typed(restored: true))
    }

    func testNoFieldInFocusTypesNothingAndSaysTapTheField() async throws {
        let phone = FakeGestures()
        phone.manina = .skipped(ManinaTyper.noField, restored: true)
        let agent = AgentLoop(phone: phone, screen: FakeScreen(), actor: nil, planner: nil, trace: nil)
        let note = try await agent.perform(["action": .str("type"), "text": .str("上海世博会 咖啡")])
        XCTAssertEqual(phone.calls, ["manina"], "no pinyin typed into the app blind")
        XCTAssertEqual(note?.value, AgentLoop.noFieldNote("上海世博会 咖啡"))
        XCTAssertNotNil(agent.sendGuard.enter(step: 2), "enter is held: the field holds none of it")
    }

    /// Nothing went in (the field had no focus): no "type the rest in shorter pieces", which only repeats the miss.
    func testNothingTypedIsNotSplitIntoPieces() {
        XCTAssertEqual(AgentLoop.restHint("上海世博会 咖啡", of: "上海世博会 咖啡"), "")
        XCTAssertEqual(AgentLoop.restHint("咖啡", of: "上海世博会 咖啡"), "; type the rest yourself, in shorter pieces")
    }

    func testRemovedKeyboardClosesTheMenuOnTheKeyboardInUse() async throws {
        let phone = Phone()
        phone.manina = nil
        let got = try await phone.typer().type("好")
        XCTAssertEqual(got, .skipped("the Manina keyboard is not in the globe menu", restored: true))
        XCTAssertEqual(phone.picks, [0.6])
    }

    func testATextNotTakenStillPutsTheKeyboardBack() async throws {
        let phone = Phone()
        phone.takes = false
        let got = try await phone.typer().type("好")
        XCTAssertEqual(got, .skipped("the keyboard did not take the text", restored: true))
        XCTAssertEqual(phone.picks, [0.8, 0.6])
        XCTAssertTrue(phone.usersKeyboardUp)
    }

    func testAKeyboardThatDoesNotComeUpIsLeftAsItWas() async throws {
        let phone = Phone()
        phone.comesUp = false
        let got = try await phone.typer().type("好")
        XCTAssertEqual(got, .skipped("the Manina keyboard did not come up", restored: true))
        XCTAssertEqual(phone.globes, 0, "Manina not up: no globe tap that would switch the user's keyboard away")
        XCTAssertTrue(phone.usersKeyboardUp)
    }

    func testAFailedSwitchBackIsSaid() async throws {
        let phone = Phone()
        phone.goesBack = false
        phone.globeGoesBack = false
        var switched: ManinaTyper.Menu?
        var typer = phone.typer()
        typer.switched = { switched = $0 }
        let got = try await typer.type("好")
        XCTAssertEqual(got, .typed(restored: false))
        XCTAssertEqual(switched, ManinaTyper.Menu(current: 0.6, manina: 0.8), "kept for the switch back after the run")
        XCTAssertEqual(phone.picks, [0.8, 0.6, 0.6, 0.6, 0.8], "picked 3 times, each checked, the last check closed")
    }

    /// 2026-12-15, iPhone X: the reopened menu (Manina up, drawn lower, its name white on blue and not read) was
    /// taken for the first one, and a tap at the old Manina height picked Emoji. Now the globe goes back, and a
    /// keyboard that is not the user's is caught in the menu and the user's row picked.
    func testEmojiPickedByMistakeIsCaughtAndTheUsersKeyboardPicked() async throws {
        let phone = Phone()
        phone.shift = 0.067
        phone.readsHighlightedManina = false
        phone.onEmoji = false
        var typer = phone.typer()
        typer.tapGlobe = { phone.globes += 1; phone.up = false; phone.onEmoji = true }  // lands on Emoji
        let got = try await typer.type("你好")
        XCTAssertEqual(got, .typed(restored: true))
        XCTAssertEqual(phone.picks, [0.8, 0.6, 0.6], "Manina; the user's row in the system layout; the check closed")
        XCTAssertTrue(phone.usersKeyboardUp)
    }

    func testManinaStillUpAndNotReadIsFoundByItsHighlight() async throws {
        let phone = Phone()
        phone.shift = 0.067
        phone.readsHighlightedManina = false
        phone.globeGoesBack = false
        let got = try await phone.typer().type("你好")
        XCTAssertEqual(got, .typed(restored: true))
        XCTAssertEqual(phone.picks[1], 0.667, accuracy: 1e-9, "the user's row, moved as far as the highlight moved")
        XCTAssertTrue(phone.usersKeyboardUp)
    }

    /// Full Access turned off after it had worked: the keyboard comes up but never answers. It is put back without a
    /// blind globe tap, from the menu (Manina highlighted, its name not read), and the old typing follows.
    func testAKeyboardUpThatDoesNotAnswerIsPutBack() async throws {
        let phone = Phone()
        phone.shift = 0.067
        phone.readsHighlightedManina = false
        var typer = phone.typer()
        var shown = false  // what the screen shows; `showing` (the keyboard's answer) stays false
        let inner = typer.pick
        typer.pick = { y in try await inner(y); shown = phone.up; phone.up = false }
        typer.showing = { false }
        typer.openMenu = {
            phone.menus += 1
            let moved = shown ? phone.shift : 0
            return ManinaTyper.Menu(current: (shown ? 0.8 : phone.current) + moved, manina: shown ? nil : 0.8)
        }
        let got = try await typer.type("你好")
        XCTAssertEqual(got, .skipped("the Manina keyboard did not come up", restored: true))
        XCTAssertEqual(phone.globes, 0)
        XCTAssertEqual(phone.picks.count, 3)
        XCTAssertEqual(phone.picks[1], 0.667, accuracy: 1e-9, "the user's row in the lower menu")
        XCTAssertFalse(shown)
    }

    func testNoMenuToCheckTheKeyboardsLookDecides() async throws {
        let phone = Phone()
        phone.menuFromNow = 2  // the first menu opens, the check menus do not
        let got = try await phone.typer().type("你好")
        XCTAssertEqual(got, .typed(restored: true))
        XCTAssertEqual(phone.globes, 1)
        XCTAssertTrue(phone.usersKeyboardUp)
    }

    func testNoMenuAndNoLookIsNotCalledRestored() async throws {
        let phone = Phone()
        phone.menuFromNow = 2
        phone.looks = false
        let got = try await phone.typer().type("你好")
        XCTAssertEqual(got, .typed(restored: false), "not seen back: the run asks the user")
        XCTAssertFalse(phone.up, "never left on Manina")
    }

    func testMenuChecks() {
        let first = ManinaTyper.Menu(current: 0.625, manina: 0.811)
        XCTAssertTrue(ManinaTyper.Menu(current: 0.63, manina: 0.81).shows(first))
        XCTAssertFalse(ManinaTyper.Menu(current: 0.748, manina: 0.811).shows(first), "Emoji up")
        XCTAssertFalse(ManinaTyper.Menu(current: 0.625, manina: 0.878).shows(first), "another layout: another keyboard")
        XCTAssertFalse(ManinaTyper.Menu(current: 0.876, manina: nil).shows(first), "Manina up, not read")
        XCTAssertEqual(ManinaTyper.Menu(current: 0.876, manina: nil).row(of: first) ?? 0, 0.69, accuracy: 1e-9,
                       "Manina not read: it is the highlighted row")
        XCTAssertEqual(ManinaTyper.Menu(current: 0.748, manina: 0.811).row(of: first) ?? 0, 0.625, accuracy: 1e-9)
        XCTAssertNil(ManinaTyper.Menu(current: 0.876, manina: nil).row(of: ManinaTyper.Menu(current: 0.6, manina: nil)))
    }

    func testKeyboardLooks() throws {
        let pinyin = KeyboardLook(cells: Array(repeating: 200, count: 920))
        var english = pinyin
        for i in 300..<340 { english.cells[i] = 120 }  // other space and return labels: ~4% of the cells
        var noisy = pinyin
        for i in stride(from: 0, to: 920, by: 100) { noisy.cells[i] = 170 }  // compression: a few cells
        XCTAssertTrue(pinyin.matches(noisy))
        XCTAssertFalse(pinyin.matches(english))
        let image = try XCTUnwrap(Self.menuImage(blue: 680..<730))  // a blue band in the bottom row
        let look = try XCTUnwrap(KeyboardLook(image))
        XCTAssertEqual(look.cells.count, KeyboardLook.columns * KeyboardLook.rows)
        XCTAssertFalse(look.matches(try XCTUnwrap(KeyboardLook(try XCTUnwrap(Self.menuImage(blue: 0..<0))))))
    }

    // MARK: Reading the menu

    func testHighlightedRowIsTheBlueBand() throws {
        let image = try XCTUnwrap(Self.menuImage(blue: 400..<440))
        let span = try XCTUnwrap(ManinaTyper.highlighted(image))
        XCTAssertEqual(span.lowerBound, 0.5, accuracy: 0.01)
        XCTAssertEqual(span.upperBound, 0.55, accuracy: 0.01)
        XCTAssertNil(ManinaTyper.highlighted(try XCTUnwrap(Self.menuImage(blue: 0..<0))), "no menu open")
        XCTAssertNil(ManinaTyper.highlighted(try XCTUnwrap(Self.menuImage(blue: 400..<403))), "a speck is no row")
    }

    func testManinaRowIsInTheMenuNotInTheNote() {
        let words: [(text: String, box: [Int])] = [("Manina", [40, 60, 160, 90]),  // the note's own text, at the top
                                                   ("Manina — Manina AI", [60, 620, 420, 660]),
                                                   ("English (US)", [100, 360, 400, 400])]
        let row = ManinaTyper.maninaRow(words, width: 720, height: 1000, near: 0.5)
        XCTAssertEqual(row ?? 0, 0.64, accuracy: 0.001)
        XCTAssertNil(ManinaTyper.maninaRow([("Manina", [40, 60, 160, 90])], width: 720, height: 1000, near: 0.7))
    }

    /// Our test iPhone X, a run typing greetings into a note: the note's lines name Manina just above the menu.
    func testANoteLineThatMentionsManinaIsNotTheRow() {
        let words: [(text: String, box: [Int])] = [("Bonjour, bienvenue à Manina !", [50, 330, 600, 360]),
                                                   ("English (US)", [150, 545, 390, 585]),
                                                   ("Manina", [190, 790, 340, 830]),
                                                   ("Chinese", [210, 835, 320, 860])]
        let row = ManinaTyper.maninaRow(words, width: 720, height: 1000, near: 0.565)
        XCTAssertEqual(row ?? 0, 0.81, accuracy: 0.001)
        XCTAssertNil(ManinaTyper.maninaRow(Array(words.prefix(2)), width: 720, height: 1000, near: 0.565))
        XCTAssertTrue(ManinaTyper.namesTheKeyboard("Manina — Manina AI"))
        XCTAssertTrue(ManinaTyper.namesTheKeyboard("Manina"))
        XCTAssertFalse(ManinaTyper.namesTheKeyboard("¡Hola, bienvenido a Manina!"))
        XCTAssertFalse(ManinaTyper.namesTheKeyboard("Maninaへようこそ"))
        // read Latin only, a Japanese line is "Manina" alone, nearer the highlight than the menu's row below it
        let japanese = [("Manina", [140, 330, 300, 360])] + words
        XCTAssertEqual(ManinaTyper.maninaRow(japanese, width: 720, height: 1000, near: 0.565) ?? 0, 0.81, accuracy: 0.001)
    }

    /// Manina still up, its row's name white on blue (not read), and a note line naming Manina above the menu: the
    /// line is not the row, the highlight is.
    func testAManinaReadFarFromTheFirstMenusIsNotTheRow() {
        let first = ManinaTyper.Menu(current: 0.564, manina: 0.801)
        let seen = ManinaTyper.Menu(current: 0.876, manina: 0.345).checked(against: first)
        XCTAssertNil(seen.manina)
        XCTAssertEqual(seen.row(of: first) ?? 0, 0.639, accuracy: 0.001)  // the user's row, one row lower with Manina up
        XCTAssertEqual(ManinaTyper.Menu(current: 0.63, manina: 0.868).checked(against: first).manina, 0.868)
    }

    static func menuImage(blue rows: Range<Int>, width: Int = 100, height: Int = 800) -> CGImage? {
        guard let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                      space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return nil }
        context.setFillColor(CGColor(red: 0.95, green: 0.95, blue: 0.95, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        context.setFillColor(CGColor(red: 0, green: 122 / 255, blue: 1, alpha: 1))
        // CGContext's origin is bottom left: image row r is y = height - r
        context.fill(CGRect(x: 0, y: height - rows.upperBound, width: width, height: rows.count))
        return context.makeImage()
    }
}
