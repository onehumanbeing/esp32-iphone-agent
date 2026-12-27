// The website APK's updates: the newest android-app-* GitHub release, offered on Home with a download link. Nothing
// is installed by the app: the link opens in the browser and Android asks as for any APK. The play build's twin is
// src/play/.../StoreUpdates.kt (Google Play in-app updates).
package ai.manina.agent.update

import ai.manina.agent.BuildConfig
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL

object StoreUpdates {
    fun create(context: Context, scope: CoroutineScope): AppUpdates = GitHubUpdates(scope)
}

class GitHubUpdates(
    private val scope: CoroutineScope,
    private val installed: String = BuildConfig.VERSION_NAME,
    private val now: () -> Long = System::currentTimeMillis,
    private val fetch: () -> String = ::download,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AppUpdates {
    private val _state = MutableStateFlow(UpdateState())
    override val state: StateFlow<UpdateState> = _state.asStateFlow()
    override var asked = false
    @Volatile private var checkedAt = 0L

    override fun check() {
        val t = now()
        if (checkedAt != 0L && t - checkedAt < RECHECK_MS) return
        checkedAt = t
        scope.launch(io) {
            val r = runCatching { GitHubReleases.newest(fetch()) }.getOrNull()
            if (r == null) { checkedAt = 0L; return@launch } // offline or GitHub refused: ask again next time
            _state.value = if (AppVersion.newer(r.version, installed)) UpdateState(UpdateState.Phase.Available, r.version, r.url) else UpdateState()
        }
    }

    override fun prompt(launcher: ActivityResultLauncher<IntentSenderRequest>) = Unit

    override fun open(context: Context, launcher: ActivityResultLauncher<IntentSenderRequest>) {
        val url = state.value.url ?: return
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    companion object {
        /** GitHub allows 60 anonymous requests an hour per address; a release is found within this time of coming back. */
        const val RECHECK_MS = 6 * 60 * 60 * 1000L

        private fun download(): String {
            val conn = URL(GitHubReleases.URL).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "manina-android/${BuildConfig.VERSION_NAME}")
                check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
                return conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
    }
}
