// Any OpenAI-compatible /chat/completions endpoint with image input, streamed so the first token can be timed, and its
// GET /models list. After ios/IPhoneAgent/Services/LLMClient.swift (its retries kept, the free line's left out).
package ai.manina.agent.model

import kotlinx.coroutines.ensureActive

import ai.manina.agent.BuildConfig
import ai.manina.agent.api.ApiError
import ai.manina.agent.trial.FreeLine
import ai.manina.agent.trial.TrialWire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/** A reply's text and its timing in seconds: all of it, the response headers, the first answer token. */
data class ChatReply(val text: String, val total: Double, val response: Double? = null, val firstToken: Double? = null, val dragConfirmed: Boolean = false)

/** [line]: Manina AI Free on the gateway (trial/Trial.kt): its lease headers on every call and its refusals' meaning. */
class LlmClient(baseUrl: String, private val apiKey: String, private val extra: JSONObject = JSONObject(), tokenParam: String = "auto", private val line: FreeLine? = null) {
    private val base = baseUrl.trim().trimEnd('/')
    private var sendsTemperature = true
    /** iOS tokenParam: the name an output limit from Extra body goes under; null (auto): as written, until the server names one. */
    private var limitName: String? = tokenParam.takeIf { it in TOKEN_PARAMS }
    private val autoLimit = limitName == null

    /** The request body: the images first, then the text (iOS chatBody; DeepSeek gets the text first). Extra body fields win over ours. */
    fun body(model: String, system: String, text: String, imageBase64: String?): JSONObject = body(model, system, text, listOfNotNull(imageBase64))

    fun body(model: String, system: String, text: String, images: List<String>): JSONObject {
        val content = JSONArray()
        val textPart = JSONObject().put("type", "text").put("text", text)
        // DeepSeek: the text before the screenshot. After it, 4 of 18 replies to one step had no action (iOS, 2026-11-30).
        val textFirst = textFirst(model)
        if (textFirst) content.put(textPart)
        for (image in images) content.put(JSONObject().put("type", "image_url")
            .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$image")))
        if (!textFirst) content.put(textPart)
        val b = JSONObject().put("model", model)
        if (sendsTemperature) b.put("temperature", 0)
        // DeepSeek thinks at effort high when `thinking` is omitted; Extra body can turn it back on (iOS #118).
        if (runCatching { URL(base).host.lowercase() }.getOrNull() == "api.deepseek.com") b.put("thinking", JSONObject().put("type", "disabled"))
        // The same model through OpenRouter, which has its own field for it (iOS openRouterDeepSeek).
        if (openRouterDeepSeek(base, model) && !extra.has("reasoning") && !extra.has("reasoning_effort")) b.put("reasoning", JSONObject().put("enabled", false))
        extra.keys().forEach { b.put(it, extra.get(it)) }
        // Android sends no output limit of its own; one written in Extra body goes under the chosen name
        limitName?.let { name -> TOKEN_PARAMS.firstNotNullOfOrNull { k -> b.opt(k)?.also { TOKEN_PARAMS.forEach(b::remove) } }?.let { b.put(name, it) } }
        b.put("messages", JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", content)))
        b.put("stream", true)
        return b
    }

    /** One question; an empty reply is asked once more. Busy (429, 5xx): again after a wait, twice at most. */
    suspend fun chat(model: String, system: String, text: String, imageBase64: String?): ChatReply =
        chat(model, system, text, listOfNotNull(imageBase64))

    /** Several screens in one question (a recording's window of changes, DemoAnalysis). */
    suspend fun chat(model: String, system: String, text: String, images: List<String>): ChatReply {
        val first = once(model, system, text, images)
        if (first.text.isNotBlank()) return first
        return once(model, system, text, images).let { it.copy(total = it.total + first.total) }
    }

    private suspend fun once(model: String, system: String, text: String, image: List<String>): ChatReply {
        var attempt = 0
        var held = 0L
        var extended = false
        while (true) {
            val r = post(body(model, system, text, image))
            if (r.status in 200..299) return r.reply!!
            if (r.status == 400 && sendsTemperature && r.error.contains("temperature")) { sendsTemperature = false; continue }
            if (r.status == 400 && autoLimit && limitName == null && r.error.contains("max_completion_tokens") && extra.has("max_tokens")) {
                limitName = "max_completion_tokens"; continue // iOS auto: switched for good once the server asks for it
            }
            if (line != null) {
                val busy = TrialWire.busyReason(r.status, r.error)
                // the lease's previous call still holds it (it frees within a second): every 0.4 s for up to 6 s (iOS)
                if (busy == "call_in_progress" && held < 6_000) { delay(400); held += 400; continue }
                // at the lease's time limit the gateway may extend it a moment later: once more after 2 s (iOS)
                if (busy == "lease_time_exhausted" && !extended) { extended = true; delay(2_000); continue }
                TrialWire.finalRefusal(r.status, r.error)?.let { line.refused(it); throw it }
                if (contentFiltered(r.error)) throw error(r.status, r.error)
            }
            // A daily quota or a content filter refuses the same call again: said at once, not retried.
            val final = (r.status == 429 && dailyLimit(r.error)) || contentFiltered(r.error)
            val busy = r.status == 429 || (r.status in 500..599 && r.status != 501)
            if (!busy || final || attempt >= 2) throw if (line != null && r.status != 400) TrialWire.refusal(r.status, r.error) else error(r.status, r.error, base.contains("openrouter.ai"))
            attempt++
            delay(if (r.status == 429) (r.retryAfter ?: 5.0).coerceAtMost(20.0).times(1000).toLong() else 3000L)
        }
    }

    private class Posted(val status: Int, val reply: ChatReply?, val error: String, val retryAfter: Double?)

    private suspend fun post(body: JSONObject): Posted = withContext(Dispatchers.IO) {
        // Free line, step calls: Manina's own model first, the large model at the same time, as iOS (Deciders.freeLineHeader)
        val race = line != null && body.optString("model") == TrialWire.MODEL
        val started = System.nanoTime()
        fun since() = (System.nanoTime() - started) / 1e9
        val conn = open("$base/chat/completions")
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "text/event-stream, application/json")
            line?.headers()?.forEach { (k, v) -> conn.setRequestProperty(k, v) } // throws once the server ended the lease
            val requestId = ai.manina.agent.run.ModelCalls.newId()
            conn.setRequestProperty("X-Request-ID", requestId)
            if (race) { conn.setRequestProperty("X-Handsy-Jev", "race"); conn.setRequestProperty("X-Handsy-Jev-Threshold", TrialWire.JEV_THRESHOLD) }
            val input = kotlin.coroutines.coroutineContext[ai.manina.agent.run.RequestGuard]?.phone
            input?.checkReady()
            val offered = race && input?.precisePointer == true
            if (offered) conn.setRequestProperty("X-Handsy-Drag", "1")
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            ai.manina.agent.run.ModelCalls.note(ai.manina.agent.run.ModelCalls.route(conn.url, body.optString("model")), requestId)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val response = since()
            if (code >= 300) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                return@withContext Posted(code, null, err, conn.getHeaderField("Retry-After")?.toDoubleOrNull())
            }
            var first: Double? = null
            val stream = conn.contentType.orEmpty().contains("event-stream")
            val text = conn.inputStream.bufferedReader().use { r ->
                if (stream) readStream(r) { if (first == null) first = since() } else messageText(JSONObject(r.readText()))
            }
            Posted(code, ChatReply(text, since(), response, first ?: if (stream) null else since(),
                dragConfirmed = offered && conn.getHeaderField("X-Handsy-Drag") == "1"), "", null)
        } catch (e: SocketTimeoutException) {
            throw ApiError(0, "unavailable", "timeout")
        } catch (e: java.io.IOException) {
            throw ApiError(0, "offline", "network", e.message.orEmpty())
        } finally {
            conn.disconnect()
        }
    }

    /** The model ids from GET {base}/models, in the endpoint's order; on OpenRouter only vision models, and which are free. */
    suspend fun models(openRouter: Boolean = false): Pair<List<String>, Set<String>> = withContext(Dispatchers.IO) {
        val conn = open("$base/models")
        try {
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.readText().orEmpty()
            if (code >= 300) throw error(code, text)
            parseModels(text, openRouter)
        } catch (e: java.io.IOException) {
            throw ApiError(0, "offline", "network", e.message.orEmpty())
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 30_000
        readTimeout = 120_000 // no byte for this long = hung; thinking models can take a while before the first one
        if (apiKey.isNotEmpty()) setRequestProperty("Authorization", "Bearer $apiKey")
        setRequestProperty("User-Agent", "manina-android/${BuildConfig.VERSION_NAME}")
        if (url.contains("openrouter.ai")) { setRequestProperty("HTTP-Referer", "https://manina.ai"); setRequestProperty("X-Title", "Manina AI") }
    }

    companion object {
        fun textFirst(model: String) = model.lowercase().contains("deepseek")
        /** iOS LLMClient.tokenParams. */
        val TOKEN_PARAMS = listOf("max_tokens", "max_completion_tokens")

        /** DeepSeek Flash on OpenRouter: thinks by default, can be turned off (iOS openRouterDeepSeek). */
        fun openRouterDeepSeek(base: String, model: String): Boolean {
            val id = model.lowercase()
            return runCatching { URL(base).host.lowercase() }.getOrNull() == "openrouter.ai" && "deepseek/" in id && "flash" in id
        }

        /** A refused call: the provider's own message in [ApiError.detail] (kind "model": not about Manina sign-in). */
        fun error(status: Int, body: String, openRouter: Boolean = false): ApiError {
            val e = ApiError.from(status, body)
            if (status == 429) return ApiError(status, if (dailyLimit(body)) "rate_day" else "rate_minute", if (openRouter) OPENROUTER else e.code, short(body))
            val kind = if (e.kind == "content" || contentFiltered(body)) "content" else "model"
            return ApiError(status, kind, e.code, short(body))
        }

        /** [ApiError.code] of a rate limit from OpenRouter, whose free models have limits of their own. */
        const val OPENROUTER = "openrouter"

        /** A 429 for the day, not the minute (iOS LLMClient.dailyLimit): waiting a minute won't help. */
        fun dailyLimit(body: String): Boolean = body.lowercase().let { it.contains("per-day") || it.contains("per day") || it.contains("daily") }

        /** A provider's content filter (iOS LLMError.contentFiltered): the same screen is refused again. */
        fun contentFiltered(body: String): Boolean = body.lowercase().let { t ->
            listOf("sensitive_words", "content_filter", "data_inspection_failed", "content_policy", "moderation").any { t.contains(it) }
        }

        /** A provider's error, readable: its JSON "message" when there is one, else the first line (iOS ProviderFields.short). */
        fun short(body: String): String {
            val j = runCatching { JSONObject(body) }.getOrNull()
            val m = j?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotEmpty() }
                ?: (j?.opt("error") as? String) ?: j?.optString("message")?.takeIf { it.isNotEmpty() }
            return m ?: body.lineSequence().firstOrNull().orEmpty().take(300)
        }

        /** The answer text of a streamed reply ("data: {...}" lines up to [DONE]); [onToken] at the first answer text. */
        fun readStream(r: BufferedReader, onToken: () -> Unit = {}): String {
            val out = StringBuilder()
            while (true) {
                val line = r.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val j = runCatching { JSONObject(data) }.getOrNull() ?: continue
                val piece = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.let { contentText(it.opt("content")) }.orEmpty()
                if (piece.isNotEmpty()) { if (out.isEmpty()) onToken(); out.append(piece) }
            }
            return out.toString()
        }

        /** choices[0].message.content of a whole (not streamed) reply. */
        fun messageText(j: JSONObject): String =
            contentText(j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.opt("content"))

        /** Content as a string, or as parts [{"type":"text","text":...}]. */
        private fun contentText(c: Any?): String = when (c) {
            is String -> c
            is JSONArray -> (0 until c.length()).joinToString("") { c.optJSONObject(it)?.optString("text").orEmpty() }
            else -> ""
        }

        /** {"data": [{"id": ...}]} (or "models", or "name"); OpenRouter: image in, text out, no safety classifiers. */
        fun parseModels(text: String, openRouter: Boolean): Pair<List<String>, Set<String>> {
            val j = JSONObject(text)
            val arr = j.optJSONArray("data") ?: j.optJSONArray("models") ?: JSONArray()
            val ids = LinkedHashSet<String>()
            val free = mutableSetOf<String>()
            if (openRouter) ids += "openrouter/auto"
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val id = m.optString("id").ifEmpty { m.optString("name") }.ifEmpty { m.optString("model") }
                if (id.isEmpty()) continue
                if (openRouter) {
                    if (id.contains("guard") || id.contains("content-safety")) continue
                    val arch = m.optJSONObject("architecture")
                    val input = arch?.optJSONArray("input_modalities")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                    val output = arch?.optJSONArray("output_modalities")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                    if ("image" !in input || output != listOf("text")) continue
                    val price = m.optJSONObject("pricing")
                    val zero = listOf("prompt", "completion").all { price?.optString(it)?.toDoubleOrNull() == 0.0 }
                    if (zero || id.endsWith(":free")) free += id
                }
                ids += id
            }
            return ids.toList() to free
        }
    }
}
