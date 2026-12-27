// The app in front from Android's usage events, when the person allowed Manina usage access (Settings › Keyboard ›
// Checks). Used only to confirm that an app the run opened came to the front; nothing is stored or sent. Both builds:
// usage access is an ordinary special permission the person grants in Android's settings.
package ai.manina.agent.run

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings

object ForegroundApp {
    fun granted(context: Context): Boolean = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** The package of the last activity that came to the front within [windowMs], or null (no access, nothing recent). */
    fun current(context: Context, windowMs: Long = WINDOW_MS): String? {
        if (!granted(context)) return null
        return runCatching {
            val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
            val end = System.currentTimeMillis()
            val events = usm.queryEvents(end - windowMs, end)
            val e = UsageEvents.Event()
            var last: String? = null
            @Suppress("DEPRECATION")
            val resumed = if (Build.VERSION.SDK_INT >= 29) UsageEvents.Event.ACTIVITY_RESUMED else UsageEvents.Event.MOVE_TO_FOREGROUND
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == resumed) last = e.packageName
            }
            last
        }.getOrNull()
    }

    /** Android's usage access page (this app's own entry where the phone has one). */
    fun openSettings(context: Context) {
        val mine = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}"))
        for (i in listOf(mine, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }

    /** Usage events of the last 10 s: an open is checked within ~3 s of the start. */
    private const val WINDOW_MS = 10_000L
}
