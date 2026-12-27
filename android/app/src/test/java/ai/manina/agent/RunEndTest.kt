package ai.manina.agent

import ai.manina.agent.act.ActResult
import ai.manina.agent.act.matchInstalled
import ai.manina.agent.act.readAct
import ai.manina.agent.api.Ask
import ai.manina.agent.board.PointerUnseen
import ai.manina.agent.capture.Shot
import ai.manina.agent.capture.StaleFrame
import ai.manina.agent.model.LlmBrain
import ai.manina.agent.run.Brain
import ai.manina.agent.run.Phone
import ai.manina.agent.run.RunControl
import ai.manina.agent.run.RunLoop
import ai.manina.agent.trial.TrialWire
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a run ends when the phone side fails, and the one word run_end gives for it. */
class RunEndTest {
    private val n = Shot.THUMB_W * Shot.THUMB_H

    /** A landscape screen (a game): 540 x 244 upload of a 2400 x 1084 display turned 90°, every look a little different. */
    private open inner class Landscape : Phone {
        val did = mutableListOf<String>()
        var level = 0
        var self = false
        override val checksLaunch = true
        override fun selfInFront() = self
        override suspend fun shot(): Shot { level += 40; return Shot("img", 540, 244, 2400, 1084, 1, ByteArray(n) { level.toByte() }, ByteArray(0)) }
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap ${s.toDevice(x, y)}" }
        override suspend fun swipe(s: Shot, direction: String) { did += "swipe $direction" }
        override suspend fun back() { did += "back" }
        override suspend fun home() { did += "home" }
        override suspend fun type(text: String) { did += "type $text" }
        override suspend fun open(app: String): Boolean { did += "open $app"; return true }
        override fun isInstalled(app: String) = true
        override suspend fun reset() {}
    }

    /** Replies as the app reads them: the gateway's fast path ("THINK: Manina - ...\nDO: tap x y") or JSON. */
    private class Replies(vararg replies: String) : Brain {
        val left = replies.toMutableList()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = ""
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
            val r = left.removeAt(0)
            if (r.startsWith("{")) return readAct(r)
            return LlmBrain.toActResult(LlmBrain.parseStep(r)!!, 540, 244)
        }
    }

    private val fastTap = "THINK: Manina - Tap the start button\nDO: tap 879 921"
    private val done = """{"op":"DONE","op_prob":0.9,"step":"done"}"""

    @Test fun aFastPathTapOnALandscapeFrameLandsInDevicePixels() = runTest {
        val phone = Landscape()
        val s = RunLoop(Replies(fastTap, done), phone, "Start the level", steps = "Tap the start button").run()
        assertEquals("done", s.status)
        val (x, y) = phone.did.single().removePrefix("tap (").removeSuffix(")").split(", ").map { it.toDouble() }
        assertEquals(0.879 * 2400, x, 2.0)
        assertEquals(0.921 * 1084, y, 2.0)
    }

    /** Was: an IllegalStateException out of the mouse's arrow check ended the run as error (sent as model_error). */
    @Test fun anUnseenPointerAsksThePersonAndGoesOn() = runTest {
        var hidden = true
        val phone = object : Landscape() {
            override suspend fun tap(s: Shot, x: Double, y: Double, what: String) {
                if (hidden) throw PointerUnseen()
                did += "tap"
            }
        }
        val asked = mutableListOf<String>()
        val control = object : RunControl {
            override suspend fun help(reason: String, takingOver: Boolean): String { asked += reason; hidden = false; return "resume" }
        }
        // the model is told twice; the same refusal the 3rd time asks the person
        val loop = RunLoop(Replies(fastTap, fastTap, fastTap, done), phone, "Start the level", steps = "Tap the start button", control = control)
        assertEquals("done", loop.run().status)
        assertEquals(listOf(RunLoop.WHY.getValue("pointer")), asked)
        assertTrue(loop.history.any { "The user helped" in it })
    }

    @Test fun anUnseenPointerUnattendedEndsAsAHelpStopNamedPointer() = runTest {
        val phone = object : Landscape() {
            override suspend fun tap(s: Shot, x: Double, y: Double, what: String) = throw PointerUnseen()
        }
        val s = RunLoop(Replies(fastTap, fastTap, fastTap), phone, "Start the level", steps = "Tap the start button").run()
        assertEquals("needs", s.status)
        val end = TrialWire.runEnd(s.status, 0, "1.0", s.message, s.fault, s.error?.kind)
        assertEquals("help_stop", end.getString("reason"))
        assertEquals("pointer", end.getString("error"))
    }

    /** Was: the third moved frame escaped the loop and ended the run as error. */
    @Test fun aScreenThatKeepsMovingAsksThePerson() = runTest {
        val phone = object : Landscape() {
            override suspend fun shot(): Shot = throw StaleFrame()
        }
        val s = RunLoop(Replies(), phone, "Start the level", steps = "Tap the start button").run()
        assertEquals("needs", s.status)
        assertEquals(RunLoop.WHY.getValue("moving"), s.message)
        assertEquals("moving", TrialWire.runEnd(s.status, 0, "1.0", s.message).getString("error"))
    }

    @Test fun theAppsOwnFaultIsNotAModelError() = runTest {
        val brain = object : Brain {
            override suspend fun plan(goal: String, image: String, runId: String, ask: Ask) = ""
            override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult =
                throw IllegalArgumentException("x")
        }
        val s = RunLoop(brain, Landscape(), "Start the level", steps = "Tap the start button").run()
        assertEquals("error", s.status)
        assertNull(s.error)
        val end = TrialWire.runEnd(s.status, 0, "1.0", s.message, s.fault, s.error?.kind)
        assertEquals("app_error", end.getString("reason"))
        assertEquals("failed", end.getString("outcome"))
        assertEquals("illegal_argument", end.getString("error"))
    }

    /** Was: an OCR failure while checking a tap's target ended the run at once as an error, with no further call. */
    @Test fun aTapGoesOnWhenTheFrameCantBeRead() = runTest {
        val phone = Landscape()
        val ocr = object : ai.manina.agent.ocr.Ocr {
            override suspend fun read(s: Shot): List<ai.manina.agent.ocr.TextLine> = throw IllegalStateException("recognizer failed")
        }
        val s = RunLoop(Replies(fastTap, done), phone, "Start the level", steps = "Tap the start button", ocr = ocr).run()
        assertEquals("done", s.status)
        assertEquals(1, phone.did.size)
    }

    @Test fun runEndWords() {
        assertEquals("model_error", TrialWire.runEnd("error", 2, "1.0", "x", "", "offline").getString("reason"))
        assertEquals("offline", TrialWire.runEnd("error", 2, "1.0", "x", "", "offline").getString("error"))
        assertEquals("model_error", TrialWire.runEnd("error", 2, "1.0").getString("reason")) // older callers: as before
        assertFalse(TrialWire.runEnd("error", 2, "1.0").has("error"))
        assertEquals("open", TrialWire.runEnd("needs", 0, "1.0", RunLoop.OPEN_HELP).getString("error"))
        assertEquals("open", TrialWire.runEnd("needs", 0, "1.0", RunLoop.OPEN_HELP + " (Pebble)").getString("error"))
        assertEquals("home", TrialWire.runEnd("needs", 0, "1.0", "Open the Home screen.").getString("error"))
        assertEquals("typing", TrialWire.runEnd("needs", 0, "1.0", RunLoop.TYPE_MANUAL).getString("error"))
        assertFalse(TrialWire.runEnd("needs", 0, "1.0", "something else").has("error"))
        assertEquals("pointer", TrialWire.faultOf(PointerUnseen()))
        assertEquals("stale_frame", TrialWire.faultOf(StaleFrame()))
        assertEquals("index_out_of_bounds", TrialWire.faultOf(IndexOutOfBoundsException()))
        assertEquals("capture_stopped", TrialWire.faultOf(IllegalStateException("screen capture stopped")))
        val word = Regex("[a-z][a-z0-9_]{0,23}") // the gateway keeps one such word (validation NEW_WORD)
        listOf(TrialWire.faultOf(ArrayIndexOutOfBoundsException()), TrialWire.faultOf(object : Exception() {})).forEach {
            assertTrue(it, word.matches(it))
        }
    }

    @Test fun aNameInAnotherLanguageFindsThePhonesOwnApp() {
        val installed = mapOf("org.example.calc" to "Calculadora", "org.example.pics" to "Galerie", "org.example.notes" to "Pebble")
        val roles = mapOf("android.intent.category.APP_CALCULATOR" to "org.example.calc", "android.intent.category.APP_GALLERY" to "org.example.pics")
        assertEquals("org.example.calc", matchInstalled("Calculator", installed, roles))
        assertEquals("org.example.calc", matchInstalled("计算器", installed, roles))
        assertEquals("org.example.pics", matchInstalled("Photos", installed, roles))
        assertEquals("org.example.calc", matchInstalled("Calculadora", installed)) // its own label, no role needed
        assertNull(matchInstalled("Calculator", installed)) // no role: not guessed
        assertNull(matchInstalled("Calculator", installed, mapOf("android.intent.category.APP_CALCULATOR" to "org.example.gone")))
        assertEquals("org.example.notes", matchInstalled("Pebble", installed, roles))
        // the iPhone's browser named on Android: the phone's default browser
        val web = mapOf("org.example.web" to "浏览器", "org.example.other" to "Chrome")
        assertEquals("org.example.web", matchInstalled("Safari", web, mapOf("android.intent.category.APP_BROWSER" to "org.example.web")))
    }

    /** An app that never holds still (a feed playing videos): opened, not handed to the person. */
    @Test fun anAnimatedAppCountsAsOpened() = runTest {
        val phone = object : Landscape() {
            override suspend fun open(app: String): Boolean { did += "open $app"; return true }
        }
        val open = """{"op":"OPEN","op_prob":1,"step":"step 1","app":"Pebble"}"""
        val s = RunLoop(Replies(open, done), phone, "Open Pebble", steps = "Open Pebble").run()
        assertEquals("done", s.status)
        assertEquals(listOf("open Pebble"), phone.did)
    }

    /** A game that turns the screen as it opens: the display changed with Manina out of the way, so it is open. */
    @Test fun anAppThatTurnsTheScreenCountsAsOpened() = runTest {
        var turned = false
        val phone = object : Landscape() {
            override suspend fun open(app: String): Boolean { did += "open $app"; turned = true; return true }
            override suspend fun shot(): Shot {
                level += 40
                return if (turned) Shot("img", 540, 244, 2400, 1084, 1, ByteArray(n) { level.toByte() }, ByteArray(0))
                else Shot("img", 244, 540, 1084, 2400, 0, ByteArray(n) { level.toByte() }, ByteArray(0))
            }
        }
        val open = """{"op":"OPEN","op_prob":1,"step":"step 1","app":"Pebble"}"""
        val st = RunLoop(Replies(open, done), phone, "Open Pebble", steps = "Open Pebble").run(); assertEquals(st.message, "done", st.status)
    }

    /** Still Manina's own screen after the launch: the person is asked, as before. */
    @Test fun aLaunchThatLeavesManinaInFrontStillAsks() = runTest {
        val phone = object : Landscape() { init { self = true } }
        val open = """{"op":"OPEN","op_prob":1,"step":"step 1","app":"Pebble"}"""
        assertEquals("needs", RunLoop(Replies(open, open, open), phone, "Open Pebble", steps = "Open Pebble").run().status)
    }
}
