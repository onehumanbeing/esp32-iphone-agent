// The Manina API the Playground and the CLI use: the planner, /act, /locate and the account. A port of the CLI's
// internal/api/client.go.
package ai.manina.agent.api

import ai.manina.agent.BuildConfig
import ai.manina.agent.act.ActResult
import ai.manina.agent.act.formatPlan
import ai.manina.agent.act.planLines
import ai.manina.agent.act.readAct
import ai.manina.agent.run.Brain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/** One planner question: plan, replan, type or open. platform: "android" (alarm/timer times as one line). */
data class Ask(val kind: String, val plan: String = "", val history: String = "", val step: String = "", val platform: String = "android")

class ApiClient(private val auth: Auth) : Brain {

    /** [signed] false: no Authorization header and no token refresh (the endpoints that need no account). */
    private suspend fun call(method: String, path: String, body: JSONObject?, timeoutMs: Int = 30_000, signed: Boolean = true): String {
        // The token refresh is a call too: no answer there is the same as no answer from the model (RunLoop asks again).
        val token = if (!signed) null else try { auth.bearer() } catch (e: SocketTimeoutException) {
            throw ApiError(0, "unavailable", "timeout")
        } catch (e: java.io.IOException) {
            throw ApiError(0, "offline", "network", e.message.orEmpty())
        }
        return withContext(Dispatchers.IO) {
            val conn = URL(auth.env.api + path).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 15_000
                conn.readTimeout = timeoutMs
                if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("User-Agent", "manina-android/${BuildConfig.VERSION_NAME}")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    kotlin.coroutines.coroutineContext[ai.manina.agent.run.RequestGuard]?.phone?.checkReady()
                    if (path in MODEL_PATHS) {
                        val requestId = ai.manina.agent.run.ModelCalls.newId()
                        conn.setRequestProperty("X-Request-ID", requestId)
                        ai.manina.agent.run.ModelCalls.note(ai.manina.agent.run.ModelCalls.route(conn.url, body.optString("kind")), requestId)
                    }
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.readText().orEmpty()
                if (code >= 300) throw ApiError.from(code, text)
                text
            } catch (e: SocketTimeoutException) {
                throw ApiError(0, "unavailable", "timeout")
            } catch (e: java.io.IOException) {
                android.util.Log.w("Manina", "api $path: ${e.javaClass.simpleName}: ${e.message}")
                throw ApiError(0, "offline", "network", e.message.orEmpty())
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Sends an in-app report: to the account's /api/reports when signed in, else (or when that fails) to /api/feedback,
     * which needs no account, so the Play line, which never signs in, reaches the server too. False when neither took
     * it (the caller falls back to email); each failure is logged.
     */
    suspend fun report(r: Report.Draft): Boolean {
        if (auth.credentials() != null) try {
            call("POST", Report.REPORT_PATH, r.json())
            return true
        } catch (e: Exception) {
            android.util.Log.w("Manina", "report ${r.id}: ${Report.REPORT_PATH} failed: ${e.message}")
        }
        return try {
            call("POST", Report.FEEDBACK_PATH, r.feedbackJson("manina-android ${BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE}"), signed = false)
            true
        } catch (e: Exception) {
            android.util.Log.w("Manina", "report ${r.id}: ${Report.FEEDBACK_PATH} failed: ${e.message}")
            false
        }
    }

    suspend fun account(): JSONObject = JSONObject(call("GET", "/api/account", null))

    /** Numbered steps for plan/replan, the text to type, or the app to open. */
    override val nativePlan = true
    override suspend fun plan(goal: String, image: String, runId: String, ask: Ask): String {
        val checked = PlanInput.validate(goal, image, runId, ask)
        val body = JSONObject().put("image", image).put("goal", checked).put("kind", ask.kind).put("run_id", runId)
        if (ask.platform.isNotEmpty()) body.put("platform", ask.platform)
        if (ask.kind != "plan") body.put("plan", ask.plan).put("history", nullable(ask.history))
        if (ask.kind == "type" || ask.kind == "open") body.put("step", nullable(ask.step))
        val out = JSONObject(call("POST", "/api/playground/plan", body))
        return when (ask.kind) {
            "type" -> out.optString("text")
            "open" -> out.optString("app")
            else -> {
                val arr = out.optJSONArray("plan")
                val lines = (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.opt(it) as? String }
                formatPlan(planLines(lines.joinToString("\n"))).ifEmpty { throw ApiError(200, "unavailable", "empty_plan") }
            }
        }
    }

    /** The next action on this screen (15 s, as the CLI). */
    override suspend fun act(goal: String, image: String, plan: String, history: String, runId: String): ActResult {
        val body = JSONObject().put("image", image).put("goal", goal).put("plan", nullable(plan))
            .put("history", nullable(history)).put("run_id", runId)
        val reply = call("POST", "/api/playground/act", body, timeoutMs = 15_000)
        return try { readAct(reply) } catch (e: ai.manina.agent.act.InvalidAnswer) {
            android.util.Log.w("Manina", "act: invalid answer: ${reply.take(600)}") // what the server sent, to fix it there
            throw e
        }
    }

    /** Learned repeat flows (run/Flow.kt): compile waits up to 45 s, as the CLI; a step as long as /act. */
    override val flows = object : ai.manina.agent.run.Flows {
        override suspend fun flow(method: String, body: JSONObject, runId: String): JSONObject =
            JSONObject(call("POST", "/api/playground/flow/$method", body, timeoutMs = if (method == "compile") 45_000 else 15_000))
    }

    private fun nullable(s: String): Any = if (s.isEmpty()) JSONObject.NULL else s

    private companion object {
        /** The model's calls: each is logged with its request id (ModelCalls). */
        val MODEL_PATHS = setOf("/api/playground/plan", "/api/playground/act", "/api/playground/flow/compile", "/api/playground/flow/step")
    }
}
