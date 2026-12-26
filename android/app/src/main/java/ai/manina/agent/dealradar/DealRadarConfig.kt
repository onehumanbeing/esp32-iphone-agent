package ai.manina.agent.dealradar

import android.content.Context
import ai.manina.agent.api.SecureStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** DealRadar bridge settings. The device token lives only in [SecureStore] (Android Keystore AES-GCM). */
class DealRadarConfig(context: Context) {
    private val app = context.applicationContext
    private val store = SecureStore(app)
    private val prefs = app.getSharedPreferences("dealradar_bridge", Context.MODE_PRIVATE)

    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, "") ?: ""
        set(v) { prefs.edit().putString(KEY_BASE_URL, v.trim().trimEnd('/')).apply() }

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) { prefs.edit().putBoolean(KEY_ENABLED, v).apply() }

    var autoAckByButton: Boolean
        get() = prefs.getBoolean(KEY_AUTO_ACK, true)
        set(v) { prefs.edit().putBoolean(KEY_AUTO_ACK, v).apply() }

    var lastSyncAt: String
        get() = prefs.getString(KEY_LAST_SYNC, "") ?: ""
        set(v) { prefs.edit().putString(KEY_LAST_SYNC, v).apply() }

    var lastNote: String
        get() = prefs.getString(KEY_LAST_NOTE, "") ?: ""
        set(v) { prefs.edit().putString(KEY_LAST_NOTE, v).apply() }

    var token: String?
        get() = store.secret(KEY_TOKEN)
        set(v) { store.putSecret(KEY_TOKEN, v?.trim()?.takeIf { it.isNotEmpty() }) }

    val configured: Boolean get() = (baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) && !token.isNullOrBlank()

    fun apiUrl(path: String): String = baseUrl.trimEnd('/') + "/api" + path

    fun clearToken() { token = null; enabled = false }

    companion object {
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_TOKEN = "dealradar_companion_token"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTO_ACK = "auto_ack_by_button"
        private const val KEY_LAST_SYNC = "last_sync_at"
        private const val KEY_LAST_NOTE = "last_note"

        fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date())
    }
}
