package ai.manina.agent

import ai.manina.agent.model.AppGuide
import ai.manina.agent.model.AppGuides
import ai.manina.agent.model.LlmBrain
import ai.manina.agent.model.Lookups
import ai.manina.agent.model.ToolRunner
import ai.manina.agent.model.ToolSpec
import ai.manina.agent.model.ToolStore
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsTest {
    private fun store(): ToolStore {
        val plain = mutableMapOf<String, String>()
        val secrets = mutableMapOf<String, String>()
        return ToolStore({ plain[it] }, { k, v -> if (v == null) plain.remove(k) else plain[k] = v },
            { secrets[it] }, { k, v -> if (v == null) secrets.remove(k) else secrets[k] = v })
    }

    /** What iOS's Export Tools… writes (JSONEncoder: pretty, sorted keys, a keyless tool's key_header as null). */
    private val iosExport = """
        [
          {
            "about" : "Search our docs.",
            "id" : "docs",
            "key_header" : "Authorization",
            "key_prefix" : "Bearer ",
            "method" : "POST",
            "query_field" : "query",
            "title" : "Docs",
            "url" : "https://x.y/s"
          },
          {
            "about" : "Prices in shops.",
            "body" : {
              "country" : "cn",
              "limit" : "3"
            },
            "id" : "price_check",
            "key_header" : null,
            "key_prefix" : null,
            "method" : "GET",
            "query_field" : "q",
            "title" : "Price Check",
            "url" : "https://p.example/api?v=1"
          }
        ]
    """.trimIndent()

    @Test fun importsAnIPhoneExportAndExportsItBack() {
        val s = store()
        assertNull(s.add(iosExport))
        assertEquals(listOf("docs", "price_check"), s.imported.map { it.id })
        val price = s.imported[1]
        assertNull(price.keyHeader); assertNull(price.keyPrefix)
        assertEquals("GET", price.method); assertEquals(mapOf("country" to "cn", "limit" to "3"), price.body)
        assertTrue(s.enabled.containsAll(listOf("docs", "price_check")))
        // Android's export reads back the same, and keeps the iOS keys (key_header as null, no escaped slashes)
        val out = s.export()
        assertTrue(out.contains("\"key_header\": null") || out.contains("\"key_header\":null"))
        assertTrue(!out.contains("\\/"))
        val other = store()
        assertNull(other.add(out))
        assertEquals(s.imported, other.imported)
        // and each tool reads back field for field as iOS Codable would
        val arr = JSONArray(out)
        assertEquals(setOf("id", "title", "about", "url", "method", "key_header", "key_prefix", "query_field"), arr.getJSONObject(0).keys().asSequence().toSet())
    }

    @Test fun refusesWhatIOSRefuses() {
        val s = store()
        assertEquals(ToolStore.Problem.NotToolFile, s.add("nope"))
        assertEquals(ToolStore.Problem.BadId, s.add("""{"id":"web","title":"t","about":"a","url":"https://x.y"}"""))
        assertEquals(ToolStore.Problem.BadId, s.add("""{"id":"search","title":"t","about":"a","url":"https://x.y"}"""))
        assertEquals(ToolStore.Problem.NotHttps, s.add("""{"id":"docs","title":"t","about":"a","url":"http://x.y"}"""))
        assertEquals(ToolStore.Problem.NotToolFile, s.add("""{"id":"docs","title":"t","about":"a","url":"https://x.y","body":{"n":3}}"""))
        assertNotNull(s.add("""[{"id":"ok_one","title":"t","about":"a","url":"https://x.y"},{"id":"bad","title":"t","about":"a","url":"http://x.y"}]"""))
        assertTrue("a list is added whole or not at all", s.imported.isEmpty())
        assertNull(s.add("""{"id":"docs","title":"Docs","about":"a","url":"https://x.y/s"}"""))
        assertEquals("Bearer ", s.imported.single().keyPrefix) // left out = the defaults
    }

    @Test fun activeNeedsOnAndKey() {
        val s = store()
        assertTrue(s.active.isEmpty())
        s.set("web", true)
        assertTrue("Exa needs a key", s.active.isEmpty())
        s.setKey("web", " k ")
        assertEquals(listOf("web"), s.active.map { it.id })
        assertNull(s.add("""{"id":"wiki","title":"Wiki","about":"a","url":"https://w.k/s","key_header":null}"""))
        assertEquals(listOf("web", "wiki"), s.active.map { it.id })
        s.remove("wiki")
        assertEquals(listOf("web"), s.active.map { it.id })
        assertTrue(ToolStore.prompt(emptyList()).isEmpty())
        assertTrue(ToolStore.prompt(s.active).contains("- web: Search the web"))
    }

    @Test fun requests() {
        val exa = ToolRunner.request(ToolStore.EXA, "iphone 17", "k")
        assertEquals("POST", exa.method)
        assertEquals("k", exa.headers["x-api-key"])
        val body = JSONObject(exa.body!!)
        assertEquals("iphone 17", body.getString("query"))
        assertEquals(5, body.getInt("numResults")) // numbers in a body go out as numbers
        assertEquals(600, body.getJSONObject("contents").getJSONObject("text").getInt("maxCharacters"))
        val get = ToolRunner.request(ToolSpec("p", "P", "a", "https://p.example/api?v=1", method = "GET", keyHeader = null, queryField = "q"), "a b&c", "k")
        assertEquals("https://p.example/api?v=1&q=a%20b%26c", get.url)
        assertTrue(get.headers.isEmpty())
        assertNull(get.body)
    }

    @Test fun answerText() {
        val t = ToolRunner.text("""{"answer":"A brand.","results":[{"title":"T","url":"https://u","text":"snippet"}]}""")
        assertEquals("A brand.\n- T: snippet (https://u)", t)
        assertEquals("plain", ToolRunner.text("plain"))
        assertEquals(ToolRunner.LIMIT, ToolRunner.text("x".repeat(5000)).length)
    }

    @Test fun parsesToolAndGuideOps() {
        val t = LlmBrain.parseStep("""{"op": "TOOL", "tool": "web", "query": "Lululemon Align"}""")!!
        assertEquals("TOOL", t.op); assertEquals("web", t.app); assertEquals("Lululemon Align", t.text)
        val d = LlmBrain.parseStep("DO: tool web \"Lululemon Align\"")!!
        assertEquals("web", d.app); assertEquals("Lululemon Align", d.text)
        assertEquals("美团", LlmBrain.parseStep("""{"op": "GUIDE", "app": "美团"}""")!!.app)
    }

    @Test fun lookupsCountAndGuides() = runTest {
        val guides = listOf(AppGuide("meituan", listOf("美团外卖", "Meituan Waimai")), AppGuide("taobao", listOf("淘宝")))
        var calls = 0
        val l = Lookups(listOf(ToolStore.EXA), { _, q -> calls++; "found $q" }, guides, { it.copy(text = "notes for ${it.id}") })
        assertTrue(l.system.contains("\"op\": \"TOOL\"") && l.system.contains("美团外卖 / Meituan Waimai"))
        l.start("在美团外卖点一杯咖啡")
        assertTrue(l.section.contains("Guide for 美团外卖 / Meituan Waimai:\nnotes for meituan"))
        assertTrue(l.guide("meituan waimai").startsWith("already loaded"))
        assertTrue(l.guide("微信").startsWith("no guide"))
        assertTrue(l.tool("nope", "x").startsWith("no tool"))
        repeat(3) { assertEquals("found q$it", l.tool("web", "\"q$it\"")) }
        assertTrue(l.tool("web", "q4").startsWith("not looked up"))
        assertEquals(3, calls)
        assertTrue(l.section.contains("Looked up:\nweb \"q0\"\nfound q0"))
        assertEquals(guides[0], AppGuides.match(" \"美团外卖\" ", guides))
        assertTrue(AppGuides.prompt(emptyList()).isEmpty())
    }
}
