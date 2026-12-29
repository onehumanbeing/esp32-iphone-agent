package ai.manina.agent.run

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A done with an answer is checked by the planner on a fresh frame before the run ends (DoneCheck.kt). */
class DoneCheckTest {
    private val n = Shot.THUMB_W * Shot.THUMB_H
    private val tap = """{"op":"TAP","op_prob":0.9,"step":"item","step_text":"Tap a tile","point":{"x":270,"y":480},"present_prob":0.9}"""
    private fun done(answer: String = "") = """{"op":"DONE","op_prob":0.9,"step":"done","answer":"$answer"}"""

    private class TilePhone : Phone {
        val did = mutableListOf<String>()
        var shots = 0
        private var page = 10
        override suspend fun shot(): Shot { shots++; return Shot("img", 540, 960, 1080, 1920, 0, ByteArray(n) { page.toByte() }, ByteArray(0)) }
        override suspend fun open(app: String): Boolean { did += "open $app"; return true }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap"; page += 60 }
        override suspend fun swipe(s: Shot, direction: String) { did += "swipe" }
        override suspend fun back() { did += "back" }
        override suspend fun home() { did += "home" }
        override suspend fun type(text: String) { did += "type" }
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
        private val n = Shot.THUMB_W * Shot.THUMB_H
    }

    private class Planner(val answers: MutableList<String>, val checks: MutableList<String>) : Brain {
        val asks = mutableListOf<Ask>()
        val histories = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
            asks += ask
            return if (ask.kind == "check") checks.removeAt(0) else "1. Tap a tile"
        }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            histories += history
            return readAct(answers.removeAt(0))
        }
    }

    @Test fun anAnswerTheCheckAgreesWithEndsTheRun() = runTest {
        val brain = Planner(mutableListOf(done("8849 m")), mutableListOf("1. DONE: 8849"))
        val s = RunLoop(brain, TilePhone(), "How high is the mountain?").run()
        assertEquals("done", s.status)
        assertEquals("8849 m", s.answer)
        assertEquals(listOf("plan", "check"), brain.asks.map { it.kind })
        assertTrue("the check sees the answer", brain.asks.last().history.contains("answer: \"8849 m\""))
    }

    @Test fun theCheckIsMadeOnAFreshFrame() = runTest {
        val phone = TilePhone()
        RunLoop(Planner(mutableListOf(done("3")), mutableListOf("1. DONE")), phone, "How many tiles?").run()
        assertEquals("the step's frame and one more for the check", 2, phone.shots)
    }

    @Test fun notMetGoesBackToTheModelWithWhatIsLeft() = runTest {
        val phone = TilePhone()
        val brain = Planner(mutableListOf(done("2"), tap, done("5")), mutableListOf("1. Tap a tile", "1. DONE: 5"))
        val s = RunLoop(brain, phone, "Open a tile and tell me its number").run()
        assertEquals("done", s.status)
        assertEquals("5", s.answer)
        assertEquals(listOf("tap"), phone.did)
        assertTrue(brain.histories[1].contains("Not done yet: a check of the screen now"))
    }

    @Test fun anotherValueOnTheScreenGoesBackOnce() = runTest {
        val brain = Planner(mutableListOf(done("12"), done("21")), mutableListOf("1. DONE: 21", "1. DONE: 21"))
        val s = RunLoop(brain, TilePhone(), "What is the score?").run()
        assertEquals("done", s.status)
        assertEquals("21", s.answer)
        assertTrue(brain.histories[1].contains("the screen now shows \\\"21\\\"") || brain.histories[1].contains("the screen now shows \"21\""))
    }

    @Test fun twoMatchingFreshReadingsResolveTheSameDisputedValue() = runTest {
        val brain = Planner(mutableListOf(done("Room is 8°"), done("Room is 8°")), mutableListOf("1. DONE: −8°", "1. DONE: −8°"))
        val s = RunLoop(brain, TilePhone(), "Read the display").run()
        assertEquals("done", s.status)
        assertEquals("−8°", s.answer)
        assertEquals(2, brain.asks.count { it.kind == "check" })
        assertTrue(DoneCheck.differs("8°", "-8°"))
        assertFalse(DoneCheck.differs("-8°", "−8°"))
        assertEquals(null, DoneCheck.measurement("2 to 8"))
    }

    @Test fun agreeingChecksResolveTwoDifferentGuesses() = runTest {
        val brain = Planner(mutableListOf(done("4"), done("2")), mutableListOf("1. DONE: 5", "1. DONE: 5"))
        val s = RunLoop(brain, TilePhone(), "Read the display").run()
        assertEquals("5", s.answer)
    }

    @Test fun disagreeingReadingsLeaveTheNextAnswerAlone() = runTest {
        val brain = Planner(mutableListOf(done("4"), done("4"), done("7")), mutableListOf("1. DONE: 5", "1. DONE: 6"))
        val s = RunLoop(brain, TilePhone(), "Read the display").run()
        assertEquals("7", s.answer)
    }

    @Test fun aTapBetweenChecksDiscardsTheOlderReading() = runTest {
        val brain = Planner(mutableListOf(done("4"), tap, done("4"), done("6")), mutableListOf("1. DONE: 5", "1. DONE: 5"))
        val s = RunLoop(brain, TilePhone(), "Read the display").run()
        assertEquals("6", s.answer)
    }

    @Test fun aFinalScrollMustGetTheAnswerFromTheScreen() = runTest {
        val swipe = """{"op":"SWIPE_UP","op_prob":0.97,"step":"done"}"""
        val brain = Planner(mutableListOf(swipe), mutableListOf("1. DONE: Violet"))
        val phone = TilePhone()
        val s = RunLoop(brain, phone, "Name the last tile").run()
        assertEquals("Violet", s.answer)
        assertEquals("DONE", s.steps.last().op)
        assertTrue(phone.did.isEmpty())
        assertEquals(2, phone.shots)
    }

    @Test fun blankDoneAfterAScrollChecksForAnotherPage() = runTest {
        val swipe = """{"op":"SWIPE_UP","op_prob":0.97,"step":"item","step_text":"Scroll"}"""
        val brain = Planner(mutableListOf(swipe, done(), tap, done("6")), mutableListOf("1. Tap a tile", "1. DONE: 6"))
        val phone = TilePhone()
        val s = RunLoop(brain, phone, "Show the score").run()
        assertEquals("6", s.answer)
        assertEquals(listOf("swipe", "tap"), phone.did)
    }

    @Test fun aRepeatedSearchChecksTheResultsBeforeAskingForHelp() = runTest {
        val query = """{"op":"TYPE","op_prob":1,"step":"item","step_text":"Enter the query","text":"blue tiles"}"""
        val brain = Planner(mutableListOf(query).apply { repeat(10) { add(tap) } }, mutableListOf("1. DONE"))
        val phone = TilePhone()
        val s = RunLoop(brain, phone, "Open Browser and search for blue tiles").run()
        assertEquals("done", s.status)
        assertEquals(1, phone.did.count { it == "type" })
        assertEquals(1, brain.asks.count { it.kind == "check" })
        assertEquals("DONE", s.steps.last().op)
    }

    @Test fun aSearchCheckCannotSkipOtherWork() {
        assertTrue(Safety.searchOnly("Open Browser and search for blue tiles"))
        assertFalse(Safety.searchOnly("Open Browser and search for tiles and open the first"))
        assertFalse(Safety.searchOnly("Search for lights, then save"))
    }

    @Test fun atMostMaxChecksThenTheDoneGoesThrough() = runTest {
        val brain = Planner(mutableListOf(done("1"), done("1"), done("1")), MutableList(DoneCheck.MAX) { "1. Tap a tile" })
        val s = RunLoop(brain, TilePhone(), "What is the score?").run()
        assertEquals("done", s.status)
        assertEquals(DoneCheck.MAX, brain.asks.count { it.kind == "check" })
    }

    @Test fun aDoneWithoutAnAnswerIsNotChecked() = runTest {
        val brain = Planner(mutableListOf(done()), mutableListOf())
        val s = RunLoop(brain, TilePhone(), "Open the tiles").run()
        assertEquals("done", s.status)
        assertFalse(brain.asks.any { it.kind == "check" })
    }

    @Test fun parts() {
        assertTrue(DoneCheck.differs("12 °C", "21°C"))
        assertFalse(DoneCheck.differs("8,849 m", "8849"))
        assertFalse(DoneCheck.differs("8848.86 m", "8848.86"))
        assertFalse(DoneCheck.differs("5 minutes", "after 5 min"))
        assertTrue(DoneCheck.differs("English (US)", "搜狗输入法小米版"))
        assertTrue(DoneCheck.differs("Task visibly completed.", "London, New York"))
        assertFalse(DoneCheck.differs("搜狗输入法", "搜狗输入法小米版"))
        assertFalse(DoneCheck.differs("London and New York", "London, New York"))
        assertFalse(DoneCheck.differs("问题反馈", "问题反馈"))
        assertFalse(DoneCheck.differs("10 minutes", "Sleep after 10 min"))
        assertFalse("a number the check doesn't repeat is not a mismatch", DoneCheck.differs("35 GB used", "Storage"))
    }
}
