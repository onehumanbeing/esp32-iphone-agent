package ai.manina.agent.data

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files

/** .intent files as the iOS app writes them (docs/intent-format.md, ios/IPhoneAgentTests/IntentArchiveTests.swift). */
class IntentArchiveTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 0xFF.toByte(), 0xD9.toByte())

    /** What IntentArchive.swift writes: pretty, sorted keys, " : ", slashes not escaped. */
    private val ios = """
        {
          "format" : 1,
          "intents" : [
            {
              "color" : "teal",
              "hints" : [
                "Use the + button"
              ],
              "icon" : "note.text",
              "maxLoops" : 5,
              "name" : "Notes hello",
              "prompt" : "Open Notes and write hello",
              "steps" : [
                {
                  "action" : "{\"action\": \"tap\", \"x\": 500, \"y\": 800}",
                  "frame" : "${B64.encode(jpeg)}",
                  "sure" : true
                },
                {
                  "action" : "{\"action\": \"type\", \"text\": \"hello\"}",
                  "sure" : true
                }
              ],
              "until" : "Saved"
            }
          ],
          "note" : "for whoever opens it"
        }
    """.trimIndent()

    @Test fun readsTheIosFile() {
        val item = IntentArchive.decode(ios.toByteArray()).single()
        assertEquals("Notes hello", item.name)
        assertEquals("Open Notes and write hello", item.prompt)
        assertEquals("note.text", item.icon)
        assertEquals("teal", item.color)
        assertEquals(listOf("Use the + button"), item.hints)
        assertEquals(5, item.maxLoops)
        assertEquals("Saved", item.until)
        assertEquals(2, item.steps!!.size)
        assertArrayEquals(jpeg, B64.decode(item.steps!![0].frame!!))
        assertNull(item.steps!![1].frame)
        assertEquals("tap", JSONObject(item.steps!![0].action).getString("action"))
    }

    @Test fun writesTheIosLayoutAndRoundTrips() {
        val items = IntentArchive.decode(ios.toByteArray())
        val text = IntentArchive.encode(items, note = "for whoever opens it")
        assertEquals(ios, text) // byte for byte what iOS writes
        assertEquals(items, IntentArchive.decode(text.toByteArray()))
        assertFalse(text.contains("\\/"))
    }

    @Test fun androidStepsTravelAsAnExtraKey() {
        val saved = SavedIntent(name = "WLAN", prompt = "打开WLAN", steps = "打开设置\n\n点WLAN", hints = listOf("先下拉"))
        val text = IntentArchive.encode(listOf(IntentArchive.item(saved, false) { _, _ -> null }))
        assertTrue(text.contains("\"planSteps\" : [\n        \"打开设置\",\n        \"点WLAN\"\n      ]"))
        assertFalse("no steps key without recorded steps", text.contains("\"steps\""))
        val back = IntentArchive.intent(IntentArchive.decode(text.toByteArray()).single()) { null }
        assertEquals("打开设置\n点WLAN", back.steps)
        assertEquals(listOf("先下拉"), back.hints)
        assertNotEquals(saved.id, back.id)
    }

    @Test fun framesRoundTripThroughTheIntentFolder() {
        val dir = Files.createTempDirectory("frames").toFile()
        val back = IntentArchive.intent(IntentArchive.decode(ios.toByteArray()).single()) { java.io.File(dir, it) }
        assertEquals(listOf("s01.jpg", null), back.recorded.map { it.frame })
        val store = IntentStore({ null }, {}, dir)
        assertArrayEquals(jpeg, store.frame(back.id, "s01.jpg"))
        val out = IntentArchive.item(back, screenshots = true, frame = store::frame)
        assertEquals(B64.encode(jpeg), out.steps!![0].frame)
        assertNull(IntentArchive.item(back, screenshots = false, frame = store::frame).steps!![0].frame)
    }

    @Test fun duplicatesAreSkipped() {
        val items = IntentArchive.decode(ios.toByteArray())
        val existing = listOf(SavedIntent(name = "NOTES HELLO", prompt = "open notes and write hello"))
        val other = items[0].copy(name = "Other")
        val (added, skipped) = IntentArchive.newIntents(items + other + items, existing) { null }
        assertEquals(listOf("Other"), added.map { it.name })
        assertEquals(2, skipped)
    }

    @Test fun badFilesAreRefused() {
        fun problem(s: String) = try { IntentArchive.decode(s.toByteArray()); null } catch (e: IntentArchive.Failure) { e.problem }
        assertEquals(IntentArchive.Problem.NotIntent, problem("{\"hello\":1}"))
        assertEquals(IntentArchive.Problem.NotIntent, problem("not json"))
        assertEquals(IntentArchive.Problem.Newer, problem("{\"format\":2,\"intents\":[]}"))
        val junk = """{"format":1,"intents":[{"name":"x","prompt":"do it","steps":[{"action":"not json","sure":true},""" +
            """{"action":"{\"action\": \"home\"}","sure":true,"frame":"bm90IGFuIGltYWdl"}]},{"name":"empty","prompt":"  "}]}"""
        val items = IntentArchive.decode(junk.toByteArray())
        assertEquals("an intent without an instruction is dropped", 1, items.size)
        assertEquals("the step that isn't JSON is dropped", 1, items[0].steps!!.size)
        assertNull("a frame that isn't an image is dropped", items[0].steps!![0].frame)
        try { IntentArchive.decode(ByteArray(IntentArchive.MAX_BYTES + 1)); fail() } catch (e: IntentArchive.Failure) {
            assertEquals(IntentArchive.Problem.TooLarge, e.problem)
        }
    }

    @Test fun fileNames() {
        val one = IntentArchive.Item("a/b: c", "x")
        assertEquals("a b  c.intent", IntentArchive.fileName(listOf(one), "Intents"))
        assertEquals("Intents.intent", IntentArchive.fileName(listOf(one, one), "Intents"))
        assertTrue(IntentArchive.isIntentFile("old.ESP32INTENT"))
        assertFalse(IntentArchive.isIntentFile("x.json"))
    }

    @Test fun base64MatchesTheJdk() {
        val r = java.util.Random(1)
        for (n in 0..40) {
            val b = ByteArray(n).also(r::nextBytes)
            val s = java.util.Base64.getEncoder().encodeToString(b)
            assertEquals(s, B64.encode(b))
            assertArrayEquals(b, B64.decode(s))
        }
        assertNull(B64.decode("not*base64"))
    }

    @Test fun storeKeepsTheNewFieldsAndOrder() {
        var saved: String? = null
        val store = IntentStore({ saved }, { saved = it })
        val a = SavedIntent(name = "A", prompt = "a", icon = "alarm.fill", color = "red", hints = listOf("h"), refRun = "r",
            recorded = listOf(RecordedStep("{\"action\":\"home\"}", true, "s01.jpg")), until = "u", maxLoops = 3)
        val b = SavedIntent(name = "B", prompt = "b")
        store.upsert(a)
        store.upsert(b)
        store.upsert(a.copy(name = "A2"))
        assertEquals(listOf(b.id, a.id), store.list().map { it.id })
        assertEquals(a.copy(name = "A2"), store.list()[1])
        assertEquals("a\n\n- h", a.goal())
    }

    /** Send to Developer: typed text and this setup's secrets go before the file leaves the phone. */
    @Test fun sendToDeveloperRedacts() {
        val item = IntentArchive.Item("Mail hsk_secret_1234", "Send to bob@x.com", hints = listOf("key hsk_secret_1234"), steps = listOf(
            IntentArchive.Step("""{"action":"type","text":"my password"}""", true),
            IntentArchive.Step("""{"action":"ai","goal":"reply to hsk_secret_1234"}""", true),
        ))
        val r = IntentShare.redact(item, Redactor(listOf("hsk_secret_1234", "bob@x.com")))
        org.junit.Assert.assertEquals("Mail [redacted]", r.name)
        org.junit.Assert.assertEquals("Send to [redacted]", r.prompt)
        org.junit.Assert.assertEquals("•••", org.json.JSONObject(r.steps!![0].action).getString("text"))
        org.junit.Assert.assertEquals("reply to [redacted]", org.json.JSONObject(r.steps!![1].action).getString("goal"))
    }
}
