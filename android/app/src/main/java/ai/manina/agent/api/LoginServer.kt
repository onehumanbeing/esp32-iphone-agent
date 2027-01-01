// Sign-in handoff, unchanged from the CLI: a one-shot HTTP server on 127.0.0.1:<random port>; the site's
// /cli/login?port=P&state=S page posts the session form (state, refresh_token, api_key, email) to /callback.
package ai.manina.agent.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * What the site's /cli/login page posts to /callback, as it does for the Manina CLI: Google and Apple sign-ins send
 * (state, refresh_token, api_key, email), email and GitHub sign-ins (state, token_kind=manina, session_token, email).
 * [maninaSession]: [refreshToken] is the site's own session token, not a Firebase one.
 */
data class LoginCallback(val email: String, val apiKey: String, val refreshToken: String, val maninaSession: Boolean = false)

/**
 * [port] and [state]: a pending sign-in's own when it is bound again (after the app restarted, or for "continue signing
 * in"), so the page already open in the browser still reaches it. A port that is taken throws.
 */
class LoginServer(port: Int = 0, val state: String = newState()) {
    // No accept timeout: a sign-in on a slow network can take longer than any fixed wait, and a server that stopped
    // turns Allow into "can't reach this page". It ends when the post arrives or the app closes it (Cancel, a new sign-in).
    private val socket = ServerSocket(port, 4, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort

    /**
     * `kinds`: this app keeps both kinds of sign-in. `from` and `install` ([InstallSource.channel]) only name the channel
     * (this app, and Play or an APK) to the sign-in page. [zh]: the page in Chinese, as the phone's language is.
     */
    fun url(env: Env, install: String, zh: Boolean = false) =
        "${env.site}${if (zh) "/zh" else ""}/cli/login?port=$port&state=$state&kinds=firebase,manina&from=android-app&install=$install"

    val isOpen: Boolean get() = !socket.isClosed

    /** Waits for the page's post until [close]; wrong requests are answered 400 and waited past. */
    suspend fun await(): LoginCallback = withContext(Dispatchers.IO) {
        socket.use { server ->
            while (true) {
                server.accept().use { conn ->
                    conn.soTimeout = 10_000
                    val req = readRequest(BufferedInputStream(conn.getInputStream()))
                    val cb = req?.let { parseCallback(it.first, it.second, it.third, state) }
                    val out = conn.getOutputStream()
                    if (cb == null) {
                        out.write(response(400, "This sign-in link is not for this request."))
                    } else {
                        out.write(response(200, SIGNED_IN))
                        out.flush()
                        return@withContext cb
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE") throw IllegalStateException()
        }
    }

    fun close() = runCatching { socket.close() }

    companion object {
        fun newState(): String = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

        /** The page's answer to the browser: signed in, with a link back to the app (manina://open, entry/Entry.kt). */
        internal const val SIGNED_IN = "<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\">" +
            "<title>Manina</title><body style=\"font:16px system-ui;margin:15vh auto;max-width:28em;text-align:center\">" +
            "<h1>Signed in</h1><p><a href=\"${ai.manina.agent.entry.Entry.OPEN_LINK}\" style=\"font-size:18px\">Open the Manina app</a></p>"

        /** The callback from one request (method, path, body), or null when it isn't the page's post for [state]. */
        fun parseCallback(method: String, path: String, body: String, state: String): LoginCallback? {
            if (method != "POST" || path.substringBefore('?') != "/callback") return null
            val form = parseForm(body)
            val got = form["state"] ?: return null
            if (!MessageDigest.isEqual(got.toByteArray(), state.toByteArray())) return null
            val manina = form["token_kind"] == "manina"
            val refresh = form[if (manina) "session_token" else "refresh_token"].orEmpty()
            if (refresh.isEmpty()) return null
            return LoginCallback(form["email"].orEmpty(), if (manina) "" else form["api_key"].orEmpty(), refresh, manina)
        }

        fun parseForm(body: String): Map<String, String> = body.split('&').filter { it.isNotEmpty() }.associate {
            val k = it.substringBefore('=')
            val v = if ('=' in it) it.substringAfter('=') else ""
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

        private fun response(code: Int, html: String): ByteArray {
            val body = html.toByteArray(Charsets.UTF_8)
            val status = if (code == 200) "200 OK" else "400 Bad Request"
            return ("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray() + body
        }

        /** Reads one HTTP/1.1 request: (method, path, body). */
        fun readRequest(input: java.io.InputStream): Triple<String, String, String>? {
            fun line(): String? {
                val b = ByteArrayOutputStream()
                while (true) {
                    val c = input.read()
                    if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8")
                    if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
                    b.write(c)
                }
            }
            val first = line()?.split(' ') ?: return null
            if (first.size < 2) return null
            var length = 0
            while (true) {
                val h = line() ?: break
                if (h.isEmpty()) break
                if (h.lowercase().startsWith("content-length:")) length = h.substringAfter(':').trim().toIntOrNull() ?: 0
            }
            if (length < 0 || length > 64 * 1024) return null
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                if (n < 0) break
                read += n
            }
            return Triple(first[0], first[1], String(body, 0, read, Charsets.UTF_8))
        }
    }
}
