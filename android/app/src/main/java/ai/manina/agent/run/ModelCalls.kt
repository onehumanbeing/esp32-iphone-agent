// Every model call is logged with its route, the X-Request-ID it was sent with and the UTC time, next to the step
// number (the app's debug log, and the step in the run review), so a call can be found on the server's side. Only
// those three: never a key, a token, the free line's lease or its headers.
package ai.manina.agent.run

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

internal object ModelCalls {
    fun newId(): String = UUID.randomUUID().toString()

    /** "api.manina.ai/api/playground/act": host and path, never a query (a key could be in one). */
    fun route(url: java.net.URL, detail: String = ""): String = url.host + url.path + if (detail.isEmpty()) "" else " $detail"

    fun utc(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    fun line(route: String, id: String, ms: Long) = "$route request $id at ${utc(ms)}"

    /** Logs the call and keeps it for the step being run (RunLoop takes it onto the step). */
    suspend fun note(route: String, id: String, ms: Long = System.currentTimeMillis()) {
        val guard = kotlin.coroutines.coroutineContext[RequestGuard]
        val text = line(route, id, ms)
        runCatching { android.util.Log.i("Manina", "model call: step ${guard?.step ?: 0} $text") }
        guard?.called(text)
    }
}
