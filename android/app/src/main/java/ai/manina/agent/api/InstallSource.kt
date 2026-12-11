// Where this install came from, as a channel only ("play", "apk" or "unknown"), added to the sign-in page's URL so
// the page knows which build opened it. No identifier of the person or the phone.
package ai.manina.agent.api

import android.content.Context
import android.os.Build

object InstallSource {
    /**
     * The installer's package name: getInstallSourceInfo on Android 11+ (the installing package, else the installer of
     * record, which `adb install -i` sets), getInstallerPackageName before.
     */
    @Suppress("DEPRECATION")
    fun of(context: Context): String = channel(runCatching {
        val pm = context.packageManager
        val name = context.packageName
        if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(name).installingPackageName ?: pm.getInstallerPackageName(name)
        else pm.getInstallerPackageName(name)
    }.getOrNull())

    /** Google Play's store app is "play"; any other installer (a browser download, a file manager) is "apk"; none (adb) is "unknown". */
    fun channel(installer: String?): String = when {
        installer.isNullOrEmpty() -> "unknown"
        installer == "com.android.vending" -> "play"
        else -> "apk"
    }
}
