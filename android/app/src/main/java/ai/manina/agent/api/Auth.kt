// The two ways in: a manina.ai account handed over by the site's /cli/login page, kept as the Manina CLI keeps it (a
// Firebase refresh token for Google and Apple, the site's own session token for email and GitHub), or a pasted Manina
// key (hsk_...), sent as the bearer token.
package ai.manina.agent.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

sealed class Credentials {
    abstract val env: Env

    /** [maninaSession]: [refreshToken] is the site's session token, traded at /api/auth/cli/refresh; else a Firebase one. */
    data class Account(override val env: Env, val email: String, val firebaseKey: String, val refreshToken: String, val maninaSession: Boolean = false) : Credentials()
    data class Key(override val env: Env, val key: String) : Credentials()

    companion object {
        private val KEY = Regex("^hsk_(test|live)_[A-Za-z0-9_-]{43}$")
        fun isKey(s: String) = KEY.matches(s.trim())
    }
}

class SignedOut : Exception("signed out")

/** Hands out bearer tokens; refreshes the Firebase ID token 5 minutes before it runs out. */
class Auth(private val store: SecureStore, private val debug: Boolean) {
    private val lock = Mutex()
    private var idToken: String? = null
    private var expiresAt = 0L

    var env: Env = Env.named(store.get("env"), debug)
        set(value) { field = value; store.put("env", value.name); idToken = null }

    fun credentials(): Credentials? {
        store.secret("hsk")?.let { return Credentials.Key(env, it) }
        val refresh = store.secret("refresh_token") ?: return null
        return Credentials.Account(env, store.get("email").orEmpty(), store.get("firebase_key").orEmpty(), refresh, store.get("token_kind") == MANINA)
    }

    fun saveAccount(cb: LoginCallback) {
        store.putSecret("hsk", null)
        store.putSecret("refresh_token", cb.refreshToken)
        store.put("email", cb.email)
        store.put("firebase_key", cb.apiKey)
        store.put("token_kind", if (cb.maninaSession) MANINA else null)
        idToken = null
    }

    fun saveKey(key: String) {
        signOut()
        store.putSecret("hsk", key.trim())
    }

    fun signOut() {
        store.putSecret("hsk", null)
        store.putSecret("refresh_token", null)
        store.put("email", null)
        store.put("token_kind", null)
        idToken = null
    }

    suspend fun bearer(): String = when (val c = credentials() ?: throw SignedOut()) {
        is Credentials.Key -> c.key
        is Credentials.Account -> lock.withLock {
            val now = System.currentTimeMillis()
            idToken?.takeIf { expiresAt - now > 5 * 60_000 } ?: (if (c.maninaSession) maninaToken(c) else refresh(c)).also { idToken = it }
        }
    }

    /** Email or GitHub sign-in: the site's session token buys a one-hour access token (it does not rotate), as in the CLI. */
    private suspend fun maninaToken(c: Credentials.Account): String = withContext(Dispatchers.IO) {
        val conn = URL(c.env.site + "/api/auth/cli/refresh").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(JSONObject().put("sessionToken", c.refreshToken).toString().toByteArray()) }
            val code = conn.responseCode
            if (code == 400 || code == 401 || code == 403) throw SignedOut() // revoked, expired, or the account deleted
            if (code != 200) throw ApiError(code, "unavailable", "token_refresh")
            val j = JSONObject(conn.inputStream.bufferedReader().readText())
            val token = j.optString("accessToken").ifEmpty { throw ApiError(code, "unavailable", "token_refresh") }
            expiresAt = j.optLong("expiresAt").takeIf { it > 0 }?.let { it * 1000 }
                ?: (System.currentTimeMillis() + j.optLong("expiresIn", 3600) * 1000)
            token
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun refresh(c: Credentials.Account): String = withContext(Dispatchers.IO) {
        val url = URL("https://securetoken.googleapis.com/v1/token?key=" + URLEncoder.encode(c.firebaseKey, "UTF-8"))
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val form = "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(c.refreshToken, "UTF-8")
            conn.outputStream.use { it.write(form.toByteArray()) }
            val code = conn.responseCode
            if (code == 400 || code == 401 || code == 403) throw SignedOut() // revoked, or the password changed
            if (code != 200) throw ApiError(code, "unavailable", "token_refresh")
            val j = JSONObject(conn.inputStream.bufferedReader().readText())
            val token = j.optString("id_token").ifEmpty { throw ApiError(code, "unavailable", "token_refresh") }
            expiresAt = System.currentTimeMillis() + (j.optString("expires_in").toLongOrNull() ?: 3600) * 1000
            j.optString("refresh_token").takeIf { it.isNotEmpty() && it != c.refreshToken }?.let { store.putSecret("refresh_token", it) }
            token
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val MANINA = "manina"
    }
}
