package ai.manina.agent.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService

/**
 * Opens web pages (sign-in, help, privacy) in a Custom Tab. Chrome first when it is installed: some phones' built-in
 * browsers are too old for the sign-in page (reproduced on our test phone). Then the default browser when it offers
 * Custom Tabs, else the default browser as a normal page.
 */
object Browser {
    private val CHROME = listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary")

    /** The package to open a Custom Tab in, or null for the default browser's normal page. */
    fun pick(customTabs: Set<String>, default: String?): String? =
        CHROME.firstOrNull { it in customTabs } ?: default?.takeIf { it in customTabs }

    fun open(context: Context, url: String) {
        val uri = Uri.parse(url)
        val pm = context.packageManager
        val tabs = runCatching {
            pm.queryIntentServices(Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION), 0).map { it.serviceInfo.packageName }.toSet()
        }.getOrDefault(emptySet())
        val default = runCatching {
            pm.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://")), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
        val pkg = pick(tabs, default)
        if (pkg != null && runCatching { CustomTabsIntent.Builder().build().apply { intent.setPackage(pkg) }.launchUrl(context, uri) }.isSuccess) return
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    }
}
