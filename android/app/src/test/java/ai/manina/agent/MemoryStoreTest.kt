package ai.manina.agent

import ai.manina.agent.files.MemoryEntry
import ai.manina.agent.files.MemoryEntry.Kind
import ai.manina.agent.files.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Locale

class MemoryStoreTest {
    private val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private fun t(s: String) = f.parse(s)!!.time

    // The exact layout of the iOS app and the CLI's `esp32agent memory export`.
    private val sample = """
        <!-- 2026-11-02 10:12:03 [a1b2c3d4] -->
        #preference [[bilibili]] Favorites are under Me › Favorites.

        <!-- 2026-11-03 08:00:00 [0f0f0f0f] -->
        #fact I live in Shanghai.

        stray text is ignored
        <!-- 2026-11-04 09:30:00 [12345678] -->
        #weird unknown kinds read as facts
    """.trimIndent()

    @Test fun parseAndRenderRoundTrip() {
        val entries = MemoryStore.parse(sample)
        assertEquals(3, entries.size)
        assertEquals(MemoryEntry("a1b2c3d4", t("2026-11-02 10:12:03"), Kind.Preference, "bilibili", "Favorites are under Me › Favorites."), entries[0])
        assertEquals(Kind.Fact, entries[2].kind)
        val rendered = MemoryStore.render(entries.take(2))
        assertEquals(
            "<!-- 2026-11-02 10:12:03 [a1b2c3d4] -->\n#preference [[bilibili]] Favorites are under Me › Favorites.\n\n" +
                "<!-- 2026-11-03 08:00:00 [0f0f0f0f] -->\n#fact I live in Shanghai.\n", rendered)
        assertEquals(entries.take(2), MemoryStore.parse(rendered))
        assertEquals("", MemoryStore.render(emptyList()))
    }

    @Test fun mergeKeepsNewerAndSkipsSensitive() {
        val mine = listOf(
            MemoryEntry("aaaa0001", t("2026-11-01 00:00:00"), Kind.Fact, "", "Old words"),
            MemoryEntry("aaaa0002", t("2026-11-05 00:00:00"), Kind.Fact, "", "I like tea"),
        )
        val theirs = listOf(
            MemoryEntry("aaaa0001", t("2026-11-02 00:00:00"), Kind.Preference, "x", "New words"), // same id, newer
            MemoryEntry("bbbb0002", t("2026-11-01 00:00:00"), Kind.Fact, "", "i like TEA"), // same words, older
            MemoryEntry("bbbb0003", t("2026-11-01 00:00:00"), Kind.Fact, "", "My password is hunter2"),
            MemoryEntry("bbbb0004", t("2026-11-01 00:00:00"), Kind.App, "", "Card 6222 0000 1111 2222"),
            MemoryEntry("bbbb0005", t("2026-11-01 00:00:00"), Kind.App, "maps", "Search is at the top"),
        )
        val (out, added, updated) = MemoryStore.merged(mine, theirs)
        assertEquals(1, added)
        assertEquals(1, updated)
        assertEquals(MemoryEntry("aaaa0001", t("2026-11-02 00:00:00"), Kind.Preference, "x", "New words"), out[0])
        assertEquals("I like tea", out[1].text)
        assertEquals("Search is at the top", out[2].text)
    }

    @Test fun storeAddUpdateRemoveAndFile() {
        val file = File(Files.createTempDirectory("mem").toFile(), "memory/MEMORY.md")
        val store = MemoryStore(file)
        assertTrue(store.entries.isEmpty())
        val e = store.add("  I prefer\nshort answers ", Kind.Preference, "Bili Bili!")
        assertNotNull(e)
        assertEquals("I prefer short answers", e!!.text)
        assertEquals("bili-bili", e.topic)
        assertEquals(8, e.id.length)
        assertNull(store.add("i prefer short answers", Kind.Fact))
        assertNull(store.add("验证码是 1234", Kind.Fact))
        assertNull(store.add("   ", Kind.Fact))
        store.update(e.id, "Short answers, please")
        assertEquals(listOf("Short answers, please"), MemoryStore(file).entries.map { it.text })
        assertEquals(3 to 0, store.merge(sample))
        store.remove(e.id)
        assertEquals(3, MemoryStore(file).entries.size)
        assertTrue(store.exportFile().readText().startsWith("<!-- 2026-11-02 10:12:03 [a1b2c3d4] -->"))
    }

    @Test fun recallFindsRelated() {
        val file = File(Files.createTempDirectory("mem").toFile(), "MEMORY.md")
        val store = MemoryStore(file)
        store.add("Favorites are under Me › Favorites", Kind.App, "bilibili")
        store.add("I live in Shanghai", Kind.Fact)
        val hits = store.recall("open bilibili favorites")
        assertEquals("Favorites are under Me › Favorites", hits.first().text)
        assertTrue(MemoryStore.promptSection(hits).startsWith("What you remember"))
    }
}
