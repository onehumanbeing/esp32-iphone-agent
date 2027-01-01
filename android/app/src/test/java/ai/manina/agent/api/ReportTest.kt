package ai.manina.agent.api

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two wire forms of an in-app report, held to the server's schemas (api/src/reports.ts and feedback.ts). */
class ReportTest {
    private val draft = Report.Draft("run-1", 3, "test task", "tap Send", "other", "test report, ignore", null)

    @Test fun reportBody() {
        val j = draft.json()
        assertEquals(draft.id, j.getString("report_id"))
        assertEquals("android", j.getString("source"))
        assertEquals("other", j.getString("reason"))
        assertEquals(3, j.getInt("step"))
        assertTrue(j.isNull("image"))
    }

    @Test fun feedbackBody() {
        val j = draft.feedbackJson("manina-android 0.2.45 · Android 13")
        assertEquals(draft.id, j.getString("feedback_id"))
        assertTrue(j.getString("source").length <= 32)
        assertEquals("run-1", j.getString("run_id"))
        assertEquals("test report, ignore", j.getString("comment"))
        assertEquals("manina-android 0.2.45 · Android 13", j.getString("about"))
        assertTrue(j.isNull("image"))
        // The server takes details as a string; the report's own fields are in it.
        val d = JSONObject(j.getString("details"))
        assertEquals(draft.id, d.getString("report_id"))
        assertEquals("other", d.getString("reason"))
        assertEquals(3, d.getInt("step"))
        assertEquals("test task", d.getString("goal"))
        assertEquals("tap Send", d.getString("ai_text"))
    }

    @Test fun feedbackWithoutComment() {
        // The server wants a comment or details: a blank comment is left out, details always carry the report.
        val j = draft.copy(comment = " ", step = null).feedbackJson("a")
        assertTrue(j.isNull("comment"))
        assertTrue(JSONObject(j.getString("details")).isNull("step"))
    }

    @Test fun paths() {
        assertEquals("/api/reports", Report.REPORT_PATH)
        assertEquals("/api/feedback", Report.FEEDBACK_PATH)
    }
}
