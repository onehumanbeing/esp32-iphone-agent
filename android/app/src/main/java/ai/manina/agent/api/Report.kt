// Reporting an AI output from inside the app (Play's AI-generated content policy). One place for the endpoint: until
// the backend has it, a refused or failed post falls back to an email to support with the same details.
package ai.manina.agent.api

import android.util.Base64
import org.json.JSONObject
import java.util.UUID

object Report {
    /** The report endpoint on the API host (POST, signed in). Backend: not live yet, see android/README.md. */
    const val REPORT_PATH = "/api/reports"
    /** Needs no account: where a report goes when the app has none (the Play line never signs in). */
    const val FEEDBACK_PATH = "/api/feedback"

    val REASONS = listOf("offensive", "wrong_action", "typed_unasked", "other")

    data class Draft(
        val runId: String,
        val step: Int?,
        val goal: String,
        val aiText: String,
        val reason: String,
        val comment: String,
        val screenshot: ByteArray?,
    ) {
        val id: String = UUID.randomUUID().toString()

        fun json(): JSONObject = JSONObject()
            .put("report_id", id).put("source", "android").put("run_id", runId).put("step", step ?: JSONObject.NULL)
            .put("goal", goal).put("ai_text", aiText).put("reason", reason).put("comment", comment)
            .put("image", image())

        /** The same report for /api/feedback: the report's fields go in details, [about] is the app and Android version. */
        fun feedbackJson(about: String): JSONObject = JSONObject()
            .put("feedback_id", id).put("source", "android_report").put("run_id", runId).put("about", about)
            .put("comment", comment.ifBlank { JSONObject.NULL })
            .put("details", JSONObject().put("report_id", id).put("reason", reason).put("step", step ?: JSONObject.NULL)
                .put("goal", goal).put("ai_text", aiText).toString())
            .put("image", image())

        private fun image(): Any = screenshot?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: JSONObject.NULL

        /** The email fallback's body (no screenshot). */
        fun emailBody(): String = "Report $id\nRun: $runId\nStep: ${step ?: "-"}\nTask: $goal\nAI output: $aiText\n" +
            "Reason: $reason\nComment: $comment\n"
    }
}
