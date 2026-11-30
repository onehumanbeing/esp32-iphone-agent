// Remote debug log (ios/IPhoneAgent/Services/RemoteLog.swift, docs/remote-debug-log.md): a developer's own pull channel
// for the app's text debug log (DebugLog: its logcat lines) from a phone that can't be reached. Off unless an endpoint
// URL and token are set (Settings › Developer). When set, the app polls `<url>/poll` about every 30 s while it is on
// screen or a run is going; when the server asks, it uploads the asked-for tail to `<url>/upload` as text/plain,
// secrets removed. Never screenshots or other files. iOS's dropped remote-debug-log.json is left out: Android's app
// files can't be reached from a computer without a debug build.
package ai.manina.agent.service

import ai.manina.agent.App
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

data class RemoteLogConfig(val url: String = "", val token: String = "") {
    /** Where to poll, or null = off: both set, https, a host, no credentials in the URL. */
    val endpoint: String?
        get() {
            val u = url.trim()
            if (token.isBlank()) return null
            val uri = runCatching { URI(u) }.getOrNull() ?: return null
            if (uri.scheme?.lowercase() != "https" || uri.host.isNullOrEmpty() || uri.userInfo != null) return null
            return u.trimEnd('/')
        }
}

object RemoteLog {
    private const val TAG = "Manina"
    const val INTERVAL_MS = 30_000L
    /** The server takes at most 2 MB (iOS maxBytes). */
    const val MAX_BYTES = 1_900_000
    /** What a request may ask for (iOS): at most 50 000 lines, or 1 to 1440 minutes. */
    private const val MAX_LINES = 50_000
    private const val URL_KEY = "remoteLogURL"
    private const val TOKEN_KEY = "remote-log-token"
    private const val MASK = "[redacted]"

    fun load(app: App) = RemoteLogConfig(app.store.get(URL_KEY).orEmpty(), app.store.secret(TOKEN_KEY).orEmpty())
    fun save(app: App, c: RemoteLogConfig) {
        app.store.put(URL_KEY, c.url.trim().ifEmpty { null })
        app.store.putSecret(TOKEN_KEY, c.token.trim().ifEmpty { null })
    }

    @Volatile private var visible = 0
    private var lastError = ""

    /** Starts the poller (App.onCreate): it only goes out while configured and the app is on screen or a run is going. */
    fun start(app: App) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { visible++ }
            override fun onActivityStopped(a: Activity) { visible = maxOf(0, visible - 1) }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        app.scope.launch {
            while (true) {
                if (visible > 0 || TaskBus.run.value?.status == "running") tick(app)
                delay(INTERVAL_MS)
            }
        }
    }

    /** One poll, and the upload it asks for. No network at all when not configured. */
    private fun tick(app: App) {
        val config = load(app)
        val base = config.endpoint ?: return
        try {
            val (status, reply) = post("$base/poll", config.token, "{}".toByteArray(), "application/json")
            if (status != 200) throw IllegalStateException("poll failed: HTTP $status")
            val want = runCatching { JSONObject(reply).optJSONObject("want") }.getOrNull() ?: return
            val id = want.optString("id")
            val text = tail(DebugLog.lines(), want.optInt("lines", 0).takeIf { want.has("lines") }, want.optInt("minutes", 10), Calendar.getInstance())
            val clean = capped(clean(text, listOf(config.token) + knownSecrets(app)))
            val (up, _) = post("$base/upload", config.token, clean.toByteArray(Charsets.UTF_8), "text/plain; charset=utf-8", id)
            if (up != 200) throw IllegalStateException("upload failed: HTTP $up")
            lastError = ""
            Log.i(TAG, "remote log: uploaded ${clean.count { it == '\n' }} lines for request $id")
        } catch (e: Exception) {
            val line = e.message ?: e.toString()
            if (line != lastError) Log.i(TAG, "remote log: ${line.take(120)}") // once per kind of failure
            lastError = line
        }
    }

    private fun post(url: String, token: String, body: ByteArray, type: String, requestId: String? = null): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", type)
            conn.setRequestProperty("Authorization", "Bearer " + token.trim())
            requestId?.let { conn.setRequestProperty("X-Request-Id", it) }
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val text = (if (code >= 400) conn.errorStream else conn.inputStream)?.bufferedReader()?.readText().orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    /** This app's stored keys: the Manina key or sign-in token and the model and Jev keys. */
    private fun knownSecrets(app: App): List<String> {
        val c = app.auth.credentials()
        val own = ai.manina.agent.model.ModelSettings.of(app.store)
        return listOfNotNull((c as? ai.manina.agent.api.Credentials.Key)?.key, (c as? ai.manina.agent.api.Credentials.Account)?.refreshToken, (c as? ai.manina.agent.api.Credentials.Account)?.email,
            own.apiKey(), ai.manina.agent.model.JevSettings.of(app.store).apiKey).filter { it.length >= 4 }
    }

    /** The asked-for part: the last [lines] lines, or the lines stamped within the last [minutes] (logcat's "MM-dd HH:mm:ss.SSS"). */
    fun tail(all: List<String>, lines: Int?, minutes: Int, now: Calendar): String {
        val kept = all.filter { it.isNotEmpty() }
        if (lines != null) return kept.takeLast(lines.coerceIn(0, MAX_LINES)).joinToString("\n") + "\n"
        val cutoff = now.timeInMillis - minutes.coerceIn(1, 1440) * 60_000L
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val year = now.get(Calendar.YEAR)
        var keep = false
        val picked = kept.filter { line ->
            // an unstamped line follows the one before it
            if (line.length >= 18 && line[2] == '-' && line[5] == ' ') runCatching { fmt.parse("$year-" + line.substring(0, 18))!!.time }.getOrNull()
                ?.let { keep = it >= cutoff }
            keep
        }
        return if (picked.isEmpty()) "" else picked.joinToString("\n") + "\n"
    }

    private val RULES = listOf(
        Regex("""data:image/[^\s"']*""") to "[image removed]",
        Regex("""(?i)\b(authorization|bearer)\b(["']?\s*[:=]?\s*["']?)(bearer\s+)?[A-Za-z0-9._~+/=-]{6,}""") to "$1$2$MASK",
        Regex("""(?i)\b(api[_-]?key|x-api-key|token|secret|password|passwd|pass|pwd|key)\b(["']?\s*[:=]\s*["']?)[^\s"',&;]{4,}""") to "$1$2$MASK",
        Regex("""\b(sk|pk|rk|ghp|gho|xox[abp])[-_][A-Za-z0-9_-]{10,}""") to MASK,
        Regex("""\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}(\.[A-Za-z0-9_-]+)?""") to MASK, // JWTs
        Regex("""\b[A-Za-z0-9_-]{40,}\b""") to MASK, // long opaque strings (keys, tokens)
    )

    /** What may go out (iOS RemoteLogRedaction): exact secrets, IPs and typed text (Redactor), then anything key-shaped. */
    fun clean(text: String, secrets: List<String>): String {
        var out = ai.manina.agent.data.Redactor(secrets).text(text) // DebugLog.lines() already hid typed text and Manina keys
        for ((re, with) in RULES) out = re.replace(out, with)
        return out
    }

    /** At most MAX_BYTES, keeping the end (whole lines). */
    fun capped(text: String): String {
        val b = text.toByteArray(Charsets.UTF_8)
        if (b.size <= MAX_BYTES) return text
        val tail = String(b, b.size - MAX_BYTES, MAX_BYTES, Charsets.UTF_8)
        return tail.substringAfter('\n', tail)
    }
}
