// A newer app (iOS AppUpdateBanner in App/AppUpdate.swift): the Play build asks Google Play (in-app updates,
// src/play/.../StoreUpdates.kt), the website APK reads the newest android-app-* GitHub release (src/oss/.../StoreUpdates.kt).
// Either one only asks between runs: no dialog, banner or restart while a task runs (ui/HomeBanners.kt).
package ai.manina.agent.update

import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray

/** "0.3.22" as numbers; a suffix ("0.2.28-debug") is ignored. */
object AppVersion {
    fun parse(text: String?): List<Int>? {
        val parts = text?.trim()?.trimStart('v', 'V')?.substringBefore('-')?.split('.') ?: return null
        val n = parts.map { it.toIntOrNull() ?: return null }
        return n.takeIf { it.size in 1..4 }
    }

    /** [a] is a later version than [b]; false when either doesn't read as a version. */
    fun newer(a: String?, b: String?): Boolean {
        val x = parse(a) ?: return false
        val y = parse(b) ?: return false
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c > 0
        }
        return false
    }
}

data class UpdateState(
    val phase: Phase = Phase.None,
    val version: String? = null, // the newer version's name, when the source says it (GitHub); Play gives only a code
    val url: String? = null, // where the banner's tap goes (GitHub); Play opens its own dialog
    val promptable: Boolean = false, // Google Play can show its flexible update dialog for it
) {
    enum class Phase { None, Available, Downloading, Ready }
}

object UpdatePolicy {
    /** Show Google Play's update dialog: once per launch, only for a flexible update, never while a task runs. */
    fun prompt(s: UpdateState, running: Boolean, asked: Boolean) =
        s.phase == UpdateState.Phase.Available && s.promptable && !running && !asked

    /** The line on Home, or none: nothing while a task runs (a restart would end it). */
    fun banner(s: UpdateState, running: Boolean): UpdateState.Phase? =
        s.phase.takeIf { !running && it != UpdateState.Phase.None }
}

/** The website APK's releases on GitHub: tags android-app-<version>, each with manina-ai-android-<version>-oss.apk. */
object GitHubReleases {
    const val URL = "https://api.github.com/repos/onehumanbeing/esp32-iphone-agent/releases?per_page=30"
    const val TAG = "android-app-"

    data class Release(val version: String, val url: String)

    /** The newest published Android release in a /releases reply; its APK when attached, else its page. */
    fun newest(json: String): Release? {
        val list = runCatching { JSONArray(json) }.getOrNull() ?: return null
        var best: Release? = null
        for (i in 0 until list.length()) {
            val r = list.optJSONObject(i) ?: continue
            val tag = r.optString("tag_name")
            if (!tag.startsWith(TAG) || r.optBoolean("draft") || r.optBoolean("prerelease")) continue
            val version = tag.removePrefix(TAG).takeIf { AppVersion.parse(it) != null } ?: continue
            val assets = r.optJSONArray("assets")
            val apk = (0 until (assets?.length() ?: 0)).mapNotNull { assets!!.optJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk") }?.optString("browser_download_url")?.ifEmpty { null }
            val url = apk ?: r.optString("html_url").ifEmpty { null } ?: continue
            if (best == null || AppVersion.newer(version, best.version)) best = Release(version, url)
        }
        return best
    }
}

interface AppUpdates {
    val state: StateFlow<UpdateState>
    /** Ask again (Home appears, the app comes back to the front). */
    fun check()
    /** Google Play's flexible update dialog, at most once per launch (UpdatePolicy.prompt). */
    var asked: Boolean
    fun prompt(launcher: ActivityResultLauncher<IntentSenderRequest>)
    /** The banner's tap: Play's dialog or restart into the downloaded update; the download page for the APK. */
    fun open(context: Context, launcher: ActivityResultLauncher<IntentSenderRequest>)
}
