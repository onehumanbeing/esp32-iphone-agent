package ai.manina.agent.run

import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.provider.Settings

/**
 * Android skins that block an app from opening other apps while it runs in the background, unless the person allows
 * it for that app ("Display pop-up windows while running in the background" on MIUI and HyperOS, "后台弹出界面" on
 * ColorOS and vivo's OriginOS), off by default. Without it an OPEN is dropped silently (our Redmi Note 11 test phone,
 * MIUI 12.5, log "MIUILOG- Permission Denied Activity"). Only MIUI's switch can be read; on the others the person is
 * asked once.
 */
object BackgroundStart {
    enum class Skin { MIUI, COLOROS, VIVO, OTHER }

    private const val OP_BACKGROUND_START_ACTIVITY = 10021 // MIUI's own app op, not in AOSP

    fun skin(manufacturer: String = Build.MANUFACTURER): Skin = when (manufacturer.lowercase()) {
        "xiaomi", "redmi", "poco" -> Skin.MIUI
        "oppo", "realme", "oneplus" -> Skin.COLOROS
        "vivo", "iqoo" -> Skin.VIVO
        else -> Skin.OTHER
    }

    /** False only where Android can say it is off (MIUI); elsewhere true, as it can't be read. */
    fun allowed(context: Context): Boolean {
        if (skin() != Skin.MIUI) return true
        return runCatching {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val check = AppOpsManager::class.java.getMethod("checkOpNoThrow", Int::class.java, Int::class.java, String::class.java)
            check.invoke(ops, OP_BACKGROUND_START_ACTIVITY, context.applicationInfo.uid, context.packageName) == AppOpsManager.MODE_ALLOWED
        }.getOrDefault(true)
    }

    /** Whether the one-time ask is shown: MIUI while the switch is off, the other blocking skins always (unreadable). */
    fun asks(context: Context): Boolean = when (skin()) {
        Skin.MIUI -> !allowed(context)
        Skin.OTHER -> false
        else -> true
    }

    /** The skin's own permission page for this app, tried in order, then Android's app details page. */
    fun openPermissions(context: Context) {
        val pkg = context.packageName
        fun page(owner: String, activity: String) = Intent().setComponent(ComponentName(owner, activity))
        val own = when (skin()) {
            Skin.MIUI -> listOf(
                Intent("miui.intent.action.APP_PERM_EDITOR")
                    .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                    .putExtra("extra_pkgname", pkg),
            )
            Skin.COLOROS -> listOf(
                page("com.oplus.safecenter", "com.oplus.safecenter.permission.PermissionTopActivity"),
                page("com.coloros.safecenter", "com.coloros.privacypermissionsentry.PermissionTopActivity"),
                page("com.coloros.safecenter", "com.coloros.safecenter.permission.PermissionManagerActivity"),
                page("com.oppo.safe", "com.oppo.safe.permission.PermissionTopActivity"),
            ).map { it.putExtra("packageName", pkg) }
            Skin.VIVO -> listOf(
                page("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity")
                    .putExtra("packagename", pkg),
            )
            Skin.OTHER -> emptyList()
        }
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$pkg".toUri())
        for (i in own + details) {
            if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }
}
