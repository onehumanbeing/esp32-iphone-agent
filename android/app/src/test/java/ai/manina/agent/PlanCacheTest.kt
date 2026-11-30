package ai.manina.agent

import ai.manina.agent.files.PlanCache
import ai.manina.agent.files.PlanFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PlanCacheTest {
    private val id = "6f1c2a3b-0000-4000-8000-000000000001"
    private var clock = 1_800_000_000_000L
    private fun cache() = PlanCache(File(Files.createTempDirectory("plans").toFile(), "Plans")) { clock }

    /** Same hashes as iOS PlanCache.key / PlanFile.hash, so a plan file opens on either platform. */
    @Test fun keyAndHashMatchIos() {
        assertEquals("ad7d4fca8c88c71ea07f6797585b4c1a", PlanFile.key("  Open Settings \n"))
        assertEquals("3bcddd3163f6b59d", PlanFile.hash("1. Open Settings\n"))
    }

    @Test fun textRoundTripsAndKeepsUnknownLines() {
        val text = "---\nformat: 1\nintent: ${id.uppercase()}\nname: Wi-Fi\ninstruction: abc\nfrom-run: r1\n" +
            "saved: 2026-11-30T08:15:00Z\nplan-sha: ${PlanFile.hash("1. Open Settings")}\ncolor: blue\n---\n\n1. Open Settings\n"
        val p = PlanFile.parse(text)!!
        assertEquals("Wi-Fi", p.name)
        assertEquals("1. Open Settings", p.plan)
        assertEquals(listOf("color: blue"), p.extra)
        assertFalse(p.edited)
        assertEquals(text, p.text)
        assertTrue(p.copy(plan = "1. Open Wi-Fi").edited)
        assertNull(PlanFile.parse("no header"))
    }

    @Test fun saveReuseAndExpire() {
        val c = cache()
        c.save("1. Open Settings\n2. Tap Wi-Fi", id, "Wi-Fi", "Turn on Wi-Fi", "r1")
        assertEquals("1. Open Settings\n2. Tap Wi-Fi", c.entry(id.uppercase(), "Turn on Wi-Fi")?.file?.plan)
        assertTrue(File(c.folder, "Wi-Fi.md").exists())
        assertNull(c.entry(id, "Turn off Wi-Fi")) // the instruction changed
        clock += PlanCache.MAX_AGE_MS + 1
        assertNull(c.entry(id, "Turn on Wi-Fi")) // older than 7 days
    }

    @Test fun anEditedPlanIsThePersons() {
        val c = cache()
        c.save("1. A", id, "X", "do x", "r1")
        val path = c.entries()[id]!!.path
        assertTrue(c.update(path, "1. B"))
        c.save("1. C", id, "X", "do x", "r2") // not replaced
        c.drop(id) // not dropped either
        clock += PlanCache.MAX_AGE_MS * 2
        assertEquals("1. B", c.entry(id, "do x")?.file?.plan) // and it doesn't expire
        c.forget(id)
        assertNull(c.entry(id, "do x"))
    }

    @Test fun dropAndForgetRun() {
        val c = cache()
        c.save("1. A", id, "X", "do x", "r1")
        c.forgetRun("r2")
        assertNotNull(c.entry(id, "do x"))
        c.forgetRun("r1")
        assertNull(c.entry(id, "do x"))
    }

    @Test fun goalIds() {
        val g = PlanCache.goalId("Set a timer")
        assertEquals(g, PlanCache.goalId(" Set a timer "))
        assertTrue(PlanCache.forGoal(g))
        assertFalse(PlanCache.forGoal(id))
        assertTrue(PlanCache.holds("Plans/x.md"))
        assertFalse(PlanCache.holds("Plans/a/x.md"))
    }
}
