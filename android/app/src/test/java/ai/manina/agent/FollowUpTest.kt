package ai.manina.agent

import ai.manina.agent.act.ActResult
import ai.manina.agent.api.Ask
import ai.manina.agent.capture.Shot
import ai.manina.agent.data.AppSettings
import ai.manina.agent.data.FollowUp
import ai.manina.agent.data.KeyValues
import ai.manina.agent.data.RunStore
import ai.manina.agent.data.SavedRun
import ai.manina.agent.files.FilesLayout
import ai.manina.agent.files.MemoryEntry
import ai.manina.agent.files.MemoryStore
import ai.manina.agent.files.RunMemory
import ai.manina.agent.files.RunResults
import ai.manina.agent.model.LlmBrain
import ai.manina.agent.run.Brain
import ai.manina.agent.run.Phone
import ai.manina.agent.run.RunLoop
import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FollowUpTest {
    private fun tmp(): File = Files.createTempDirectory("followup").toFile()
    private fun run(id: String, goal: String, status: String = "done", answer: String = "", previous: String? = null, steps: List<Step> = emptyList()) =
        SavedRun(id, goal, status, if (status == "done") "done" else "stuck", "1. a", steps, 0, 0.0, false, File(id), answer = answer, previous = previous)

    @Test fun goalAddsTheFollowUp() {
        assertEquals("找咖啡店\n\nFollow-up: 导航去第一家", FollowUp.goal("找咖啡店", " 导航去第一家 "))
        assertEquals("找咖啡店", FollowUp.goal("找咖啡店", ""))
        assertEquals("找咖啡店", FollowUp.goal("找咖啡店", "继续。"))
        assertEquals("x", FollowUp.goal("x", "Keep going!"))
    }

    @Test fun chainIsOldestFirstAndCapped() {
        val runs = (1..6).associate { "r$it" to run("r$it", "g$it", previous = if (it > 1) "r${it - 1}" else null) }
        assertEquals(listOf("r3", "r4", "r5", "r6"), FollowUp.chain("r6", runs::get).map { it.id })
        assertEquals(emptyList<SavedRun>(), FollowUp.chain(null, runs::get))
        val loop = mapOf("a" to run("a", "x", previous = "b"), "b" to run("b", "y", previous = "a"))
        assertEquals(listOf("b", "a"), FollowUp.chain("a", loop::get).map { it.id })
    }

    @Test fun contextSaysWhatEarlierRunsDid() {
        assertEquals("", FollowUp.context(emptyList()))
        val c = FollowUp.context(listOf(
            run("a", "天气", answer = "晴 20°"),
            run("b", "发给小明", status = "needs", steps = listOf(Step(1, "OPEN", "微信", action = "open"))),
        ))
        assertTrue(c.startsWith("Earlier runs in this chat"))
        assertTrue(c.contains("Result (done): 晴 20°"))
        assertTrue(c.contains("Result (needs): stuck\nStopped after 1 step. Last step: open 微信."))
        assertTrue(FollowUp.context(listOf(run("a", "x".repeat(5000)))).length < FollowUp.MAX_CHARS + 300)
    }

    @Test fun runStoreKeepsTheLinks() {
        val store = RunStore(tmp())
        store.save(RunState("r1", "g", status = "done", answer = "42"), 1, false, previous = "r0", result = "g-20261130")
        val r = store.get("r1")!!
        assertEquals("42", r.answer); assertEquals("r0", r.previous); assertEquals("g-20261130", r.result)
        store.save(RunState("r2", "g"), 2, false)
        assertNull(store.get("r2")!!.previous)
    }

    private val labels = RunResults.Labels("Handed back: %1\$s", "Done so far", "Open the run")

    @Test fun writeUpIsAResultFolder() {
        val root = tmp()
        val s = RunState("abc", "Check the weather!\nin Paris", status = "done", answer = "Sunny, 20°")
        assertTrue(RunResults.wanted(s))
        assertFalse(RunResults.wanted(s.copy(answer = "")))
        assertFalse(RunResults.wanted(s.copy(status = "stopped")))
        val now = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse("2026-11-30")!!.time
        val name = RunResults.write(root, s, labels, now)!!
        assertEquals("check-the-weather-20261130", name)
        val readme = File(root, "$name/README.md").readText()
        assertTrue(readme.startsWith("# Check the weather!\n\nin Paris\n\nSunny, 20°"))
        assertTrue(readme.contains("(manina://run/abc)"))
        assertTrue(FilesLayout.isResult(File(root, name), name))
        assertEquals("check-the-weather-20261130-1", RunResults.write(root, s, labels, now)) // never an earlier run's
        assertEquals("查天气-20261130", RunResults.folderName("查天气", now))
        assertEquals("result-20261130", RunResults.folderName("!!!", now))
    }

    @Test fun handBackWriteUpListsWhatWasDone() {
        val s = RunState("id", "x", status = "needs", message = "sign in",
            steps = listOf(Step(1, "OPEN", "Mail", action = "open"), Step(0, "steer", "hurry", action = "steer")))
        val readme = RunResults.readme(s, labels)
        assertTrue(readme.contains("Handed back: sign in"))
        assertTrue(readme.contains("## Done so far\n\n- open · Mail\n"))
        assertFalse(readme.contains("hurry"))
    }

    @Test fun rememberOnlyTheUsersWords() {
        val store = MemoryStore(File(tmp(), "MEMORY.md"))
        val m = RunMemory(store, "remember I like oat milk, then order a latte")
        assertEquals("remembered", m.remember("I like oat milk"))
        assertTrue(m.remember("The user is vegan and lives in Paris").startsWith("not remembered"))
        assertTrue(m.remember("").startsWith("not remembered"))
        assertEquals(listOf(MemoryEntry.Kind.Preference), store.entries.map { it.kind })
    }

    @Test fun lessonsOnlyFromDoneRuns() {
        val store = MemoryStore(File(tmp(), "MEMORY.md"))
        RunMemory(store, "x").apply { learn("Bilibili: favorites are under Me"); keepLessons(false) }
        assertEquals(0, store.entries.size)
        RunMemory(store, "x").apply { learn("Bilibili: favorites are under Me"); keepLessons(true) }
        assertEquals(MemoryEntry.Kind.App, store.entries.single().kind)
        assertEquals("bilibili", store.entries.single().topic)
    }

    private class OnePhone : Phone {
        val did = mutableListOf<String>()
        override suspend fun shot() = Shot("img", 540, 960, 1080, 1920, 0, ByteArray(Shot.THUMB_W * Shot.THUMB_H), ByteArray(0))
        override suspend fun tap(s: Shot, x: Double, y: Double, what: String) { did += "tap" }
        override suspend fun swipe(s: Shot, direction: String) { did += "swipe" }
        override suspend fun back() { did += "back" }
        override suspend fun home() { did += "home" }
        override suspend fun type(text: String) { did += "type" }
        override suspend fun open(app: String): Boolean { did += "open"; return true }
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }

    /** The own model's replies, read the way LlmBrain reads them. */
    private class Scripted(val replies: MutableList<String>) : Brain {
        val goals = mutableListOf<String>()
        override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
            if (ask.kind == "check") return "1. DONE" // the done check (DoneCheck) agrees
            goals += goal; return "1. a"
        }
        override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult =
            LlmBrain.toActResult(LlmBrain.parseStep(replies.removeAt(0))!!, 1080, 1920)
    }

    @Test fun runKeepsMemoryAndAnswer() = runTest {
        val store = MemoryStore(File(tmp(), "MEMORY.md"))
        val brain = Scripted(mutableListOf(
            """{"op":"REMEMBER","text":"I like oat milk"}""",
            """{"op":"LEARN","text":"Starbucks: oat milk is under Customize"}""",
            """{"op":"DONE","answer":"Ordered a latte with oat milk"}""",
        ))
        val phone = OnePhone()
        val s = RunLoop(brain, phone, "remember I like oat milk and order a latte", context = "Earlier runs: none",
            notes = RunMemory(store, "remember I like oat milk and order a latte")).run()
        assertEquals("done", s.status)
        assertEquals("Ordered a latte with oat milk", s.answer)
        assertEquals(listOf("remember", "learn"), s.steps.take(2).map { it.action })
        assertEquals("remembered", s.steps[0].value)
        assertEquals(emptyList<String>(), phone.did)
        assertEquals(listOf(MemoryEntry.Kind.Preference, MemoryEntry.Kind.App), store.entries.map { it.kind })
        assertTrue(brain.goals.single().endsWith("Earlier runs: none"))
    }

    @Test fun withoutMemoryTheyAreRefused() = runTest {
        val brain = Scripted(mutableListOf("""{"op":"REMEMBER","text":"a"}""", """{"op":"DONE"}"""))
        val s = RunLoop(brain, OnePhone(), "x").run()
        assertTrue(s.steps[0].value.startsWith("not kept"))
        assertEquals("", s.answer)
    }

    private class MapKV : KeyValues {
        val m = mutableMapOf<String, Any?>()
        override fun bool(key: String, default: Boolean) = m[key] as? Boolean ?: default
        override fun putBool(key: String, value: Boolean) { m[key] = value }
        override fun string(key: String) = m[key] as? String
        override fun putString(key: String, value: String?) { m[key] = value }
    }

    @Test fun agentName() {
        val kv = MapKV()
        val s = AppSettings(kv)
        assertNull(s.agentName)
        s.agentName = "  Mia "
        assertEquals("Mia", s.agentName)
        assertEquals("Mia", kv.m["agentName"]) // iOS Settings.agentNameKey
        s.agentName = "   "
        assertNull(s.agentName)
    }
}
