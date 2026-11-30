// Where an account lives: the site (sign-in page) and the API Worker behind it. Same as the CLI's api/env.go.
package ai.manina.agent.api

data class Env(val name: String, val site: String, val api: String) {
    companion object {
        val LIVE = Env("live", "https://manina.ai", "https://api.manina.ai")
        /** A test backend for debug builds: gradle properties manina.sandboxSite / manina.sandboxApi (empty: none). */
        val SANDBOX = Env("sandbox", ai.manina.agent.BuildConfig.SANDBOX_SITE.ifEmpty { LIVE.site }, ai.manina.agent.BuildConfig.SANDBOX_API.ifEmpty { LIVE.api })

        /** Release builds always use live; the switch is debug-only (Settings). */
        fun named(name: String?, debug: Boolean): Env = if (debug && name == SANDBOX.name) SANDBOX else LIVE
    }
}

object Links {
    const val PRIVACY = "https://manina.ai/privacy"
    const val DELETE_ACCOUNT = "https://manina.ai/delete-account"
    const val HARDWARE = "https://manina.ai/hardware"
    const val SUPPORT_EMAIL = "support@manina.ai"
    const val PROJECT = "https://github.com/onehumanbeing/esp32-iphone-agent"
}
