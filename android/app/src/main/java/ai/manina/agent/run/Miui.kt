// Xiaomi (MIUI / HyperOS) blocks activity starts from the background unless the app has "Display pop-up windows while
// running in the background" (后台弹出界面), off by default. Without it every OPEN is dropped silently (Redmi Note 11,
// MIUI 12.5, log "MIUILOG- Permission Denied Activity"), so the run must know, and the person needs a way to turn it on.
package ai.manina.agent.run

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

object Miui {
    private const val OP_BACKGROUND_START_ACTIVITY = 10021 // MIUI's own app op, not in AOSP

    val isXiaomi: Boolean get() = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)

    /** False only when MIUI says no; true elsewhere and when the op can't be read (never block on a guess). */
    fun backgroundStartAllowed(context: Context): Boolean {
        if (!isXiaomi) return true
        return runCatching {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val check = AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.java, Int::class.java, String::class.java)
            check.invoke(ops, OP_BACKGROUND_START_ACTIVITY, context.applicationInfo.uid, context.packageName) == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(true)
    }

    /** MIUI's permission page for this app (the toggle is there), or the app's system settings page. */
    fun openPermissions(context: Context) {
        val editor = Intent("miui.intent.action.APP_PERM_EDITOR")
            .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            .putExtra("extra_pkgname", context.packageName)
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        for (i in listOf(editor, details)) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }
}
