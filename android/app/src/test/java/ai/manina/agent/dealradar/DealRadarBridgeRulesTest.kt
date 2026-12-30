package ai.manina.agent.dealradar

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DealRadarBridgeRulesTest {
    @Test
    fun `new pending filters acknowledged and already alerted ids`() {
        val data = JSONObject().put("pushes", JSONArray()
            .put(JSONObject().put("id", "p1").put("leadId", "l1").put("shortCode", "A12").put("title", "iPhone 15 128G").put("score", 91.2).put("status", "pending"))
            .put(JSONObject().put("id", "p2").put("leadId", "l2").put("title", "already acked").put("status", "acknowledged")))
        val pushes = DealRadarBridgeRules.parsePushes(data)
        assertEquals(2, pushes.size)
        val fresh = DealRadarBridgeRules.newPending(pushes, setOf("p1"), "2026-12-27T00:00:00Z")
        assertEquals(0, fresh.size)
        assertEquals(listOf("p1"), DealRadarBridgeRules.newPending(pushes, emptySet(), "").map { it.id })
    }

    @Test
    fun `button mapping never steals active task buttons`() {
        assertEquals("acknowledged", DealRadarBridgeRules.shouldAckWithButton("continue", true, false))
        assertEquals("dismissed", DealRadarBridgeRules.shouldAckWithButton("skip", true, false))
        assertNull(DealRadarBridgeRules.shouldAckWithButton("continue", true, true))
        assertNull(DealRadarBridgeRules.shouldAckWithButton("stop", true, false))
        assertNull(DealRadarBridgeRules.shouldAckWithButton("continue", false, false))
    }

    @Test
    fun `source url lookup and oled text stay bounded`() {
        val leads = JSONArray().put(JSONObject().put("id", "l1").put("sourceUrl", "https://www.goofish.com/item?id=1"))
        assertEquals("https://www.goofish.com/item?id=1", DealRadarBridgeRules.sourceUrlOf(leads, "l1"))
        assertNull(DealRadarBridgeRules.sourceUrlOf(leads, "l2"))
        val line = DealRadarBridgeRules.oledLine(DealRadarBridgeRules.PushItem("123456", "l1", "B88", "iPhone 16 Pro Max 256G 国行靓机低价出", "", 92.5, "pending"))
        assert(line.toByteArray(Charsets.UTF_8).size <= 80) { "OLED text must fit <= 80 bytes: $line" }
    }
}
