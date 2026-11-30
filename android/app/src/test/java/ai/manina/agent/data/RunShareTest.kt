package ai.manina.agent.data

import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class RunShareTest {
    private val tmp = Files.createTempDirectory("share").toFile()
    private val store = RunStore(File(tmp, "a"))
    private val steps = listOf(
        Step(1, "TAP", "点WLAN", "", 0.9, "tap", 500, 250),
        Step(2, "TYPE", "输入密码", "hunter22", 0.4, "type"),
    )

    private fun saved(status: String = "done"): SavedRun {
        store.save(RunState("run-1", "打开WLAN at 192.168.1.20", status, "1. x", steps, "boom"), 1_764_480_000_000, false, intent = "i-1")
        store.frame("run-1", 1, byteArrayOf(1))
        store.frame("run-1", 2, byteArrayOf(2))
        return store.get("run-1")!!
    }

    @Test fun redactsSecretsIpsAndTypedText() {
        val r = Redactor(listOf("hsk_live_secret", "me@x.com", "abc"))
        assertEquals("key [redacted] by [redacted] at [redacted] abc", r.text("key hsk_live_secret by me@x.com at 10.0.0.1 abc"))
        assertEquals("DO: type •••", r.text("DO: type my password"))
        val line = JSONObject(r.json("""{"action":"type","text":"hunter22","note":"from 10.1.2.3"}"""))
        assertEquals("•••", line.getString("text"))
        assertEquals("from [redacted]", line.getString("note"))
        // review.json keeps each action as JSON in a string
        val review = JSONObject(r.json(JSONObject().put("steps", org.json.JSONArray().put(JSONObject().put("action", """{"action":"type","value":"pw"}"""))).toString()))
        assertEquals("•••", JSONObject(review.getJSONArray("steps").getJSONObject(0).getString("action")).getString("value"))
    }

    @Test fun exportLayoutIsReadableByIos() {
        val run = saved()
        RunReview.save(run, RunReview.load(run).mapIndexed { i, d -> if (i == 0) d.copy(verdict = true) else d.copy(note = "type it") })
        val zip = File(tmp, "out.zip")
        RunShare.export(listOf(run), Redactor(listOf("hunter22")), { if (it[0] == 2.toByte()) null else it }, zip)
        val name = "Manina-runs/" + RunShare.folderName(run.startedAt) + "/"
        ZipFile(zip).use { z ->
            val names = z.entries().toList().map { it.name }.toSet()
            assertEquals(setOf(name + "steps.jsonl", name + "run.json", name + "review.json", name + "01.jpg"), names)
            val lines = String(z.getInputStream(z.getEntry(name + "steps.jsonl")).readBytes()).trim().lines().map(::JSONObject)
            assertEquals("task", lines[0].getString("kind"))
            assertEquals("打开WLAN at [redacted]", lines[0].getString("task"))
            assertEquals(listOf("tap", "type", "done"), lines.drop(1).map { it.getString("action") })
            assertEquals("01.jpg", lines[1].getString("frame"))
            assertEquals(500, lines[1].getInt("x"))
            assertEquals("•••", lines[2].getString("text"))
            val runJson = String(z.getInputStream(z.getEntry(name + "run.json")).readBytes())
            assertFalse(runJson.contains("hunter22"))
            val review = JSONObject(String(z.getInputStream(z.getEntry(name + "review.json")).readBytes()))
            val first = review.getJSONArray("steps").getJSONObject(0)
            assertEquals(true, first.getBoolean("verdict"))
            assertEquals("tap", JSONObject(first.getString("action")).getString("action"))
            assertEquals("bolt.fill", review.getString("icon"))
        }
    }

    @Test fun androidExportImportsReadOnly() {
        val run = saved("needs")
        val zip = File(tmp, "out.zip")
        RunShare.export(listOf(run), Redactor(emptyList()), { it }, zip)
        val other = RunStore(File(tmp, "b"))
        val ids = RunShare.import(zip, File(tmp, "unzip"), other.base)
        val back = other.get(ids.single())!!
        assertEquals("imported-" + RunShare.folderName(run.startedAt), back.id)
        assertTrue(back.imported)
        assertEquals("needs", back.status)
        assertEquals(steps[0], back.steps[0])
        assertTrue(back.frame(1).exists())
        other.deleteAll(failedOnly = true)
        assertEquals("imported runs have no outcome of their own", 1, other.list().size)
    }

    @Test fun iphoneRunImports() {
        val zip = File(tmp, "ios.zip")
        val jsonl = listOf(
            """{"n":1,"t":1000.0,"kind":"task","task":"Set an alarm","intent":"ABC"}""",
            """{"n":2,"t":1001.0,"kind":"llm","frame":"002.jpg","model":"x"}""",
            """{"n":3,"t":1002.0,"kind":"step","action":"tap","x":120,"y":640,"thought":"tap Alarm"}""",
            """{"n":4,"t":1003.0,"kind":"llm","frame":"004.jpg"}""",
            """{"n":5,"t":1004.5,"kind":"step","action":"done","answer":"Alarm set for 7:00"}""",
        ).joinToString("\n")
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("ESP32-Agent-runs/20261130-071500/steps.jsonl")); z.write(jsonl.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("ESP32-Agent-runs/20261130-071500/002.jpg")); z.write(byteArrayOf(9)); z.closeEntry()
            z.putNextEntry(ZipEntry("ESP32-Agent-runs/20261130-071500/video/1.jpg")); z.write(byteArrayOf(8)); z.closeEntry()
        }
        val ids = RunShare.import(zip, File(tmp, "unzip"), store.base)
        val run = store.get(ids.single())!!
        assertEquals("imported-20261130-071500", run.id)
        assertEquals("Set an alarm", run.goal)
        assertEquals("done", run.status)
        assertEquals("Alarm set for 7:00", run.answer)
        assertEquals(1_000_000L, run.startedAt)
        assertEquals(4.5, run.seconds, 0.001)
        assertEquals(listOf("tap", ""), run.steps.map { it.action })
        assertEquals("tap Alarm", run.steps[0].text)
        assertEquals(120, run.steps[0].x)
        assertEquals(9.toByte(), run.frame(1).readBytes()[0])
        assertEquals("ABC", run.intent)
        assertEquals("the video frames come along", 1, run.video.size)
    }

    @Test fun zipSlipAndEmptyArchivesAreRefused() {
        val bad = File(tmp, "bad.zip")
        ZipOutputStream(bad.outputStream()).use { z -> z.putNextEntry(ZipEntry("../evil/run.json")); z.write(byteArrayOf(1)); z.closeEntry() }
        assertTrue(runCatching { RunShare.import(bad, File(tmp, "u"), store.base) }.exceptionOrNull() is RunShare.NotArchive)
        val none = File(tmp, "none.zip")
        ZipOutputStream(none.outputStream()).use { z -> z.putNextEntry(ZipEntry("readme.txt")); z.write(byteArrayOf(1)); z.closeEntry() }
        assertTrue(runCatching { RunShare.import(none, File(tmp, "u"), store.base) }.exceptionOrNull() is RunShare.NoRuns)
    }

    @Test fun reviewMarksPersistInTheIosLayout() {
        val run = saved()
        val drafts = RunReview.load(run)
        assertEquals(listOf(false, true), drafts.map { it.uncertain }) // 0.4 is under the auto threshold
        RunReview.save(run, listOf(drafts[1].copy(verdict = false, note = "should type 1234", uncertain = false)))
        val back = RunReview.load(run)
        assertEquals(1, back.size)
        assertEquals(steps[1], back[0].step)
        assertEquals(false, back[0].verdict)
        assertEquals("should type 1234", back[0].note)
        assertEquals(run.frame(2), back[0].frameFile(run))
    }

    @Test fun traceZipHasTheRunAsIs() {
        val run = saved()
        val zip = File(tmp, "trace.zip")
        RunShare.trace(run, "app 1\n", zip)
        ZipFile(zip).use { z ->
            val names = z.entries().toList().map { it.name }
            val dir = "trace/" + RunShare.folderName(run.startedAt) + "/"
            assertTrue(names.containsAll(listOf(dir + "steps.jsonl", dir + "run.json", dir + "01.jpg", dir + "02.jpg", "trace/about.txt")))
            assertTrue(String(z.getInputStream(z.getEntry(dir + "run.json")).readBytes()).contains("hunter22"))
        }
    }
}
