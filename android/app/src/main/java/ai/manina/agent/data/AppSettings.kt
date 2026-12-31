// The plain (non-secret) switches from Settings, in the app's default SharedPreferences, with the iOS app's keys and
// defaults (ios/IPhoneAgent/Services/Settings.swift, Agent/AskMode.swift). Secrets stay in SecureStore.
package ai.manina.agent.data

import android.content.Context
import android.content.SharedPreferences

/**
 * When a `confirm` from the actor waits for the person (iOS AskMode). A step that can't be undone waits in every mode.
 * Stored only for now: the run loop reads [AppSettings.askMode] when it learns to ask.
 */
enum class AskMode(val raw: String) {
    Payments("payments"), // money and what can't be undone (default)
    Risky("risky"),       // also sending a message
    Never("never");       // only what can't be undone

    companion object {
        fun from(raw: String?): AskMode = entries.firstOrNull { it.raw == raw } ?: Payments
    }
}

/** The few calls the settings need from a key-value store: SharedPreferences in the app, a map in tests. */
interface KeyValues {
    fun bool(key: String, default: Boolean): Boolean
    fun putBool(key: String, value: Boolean)
    fun string(key: String): String?
    fun putString(key: String, value: String?)
}

class AppSettings(private val kv: KeyValues) {
    var askMode: AskMode
        get() = AskMode.from(kv.string(ASK_MODE))
        set(v) = kv.putString(ASK_MODE, v.raw)

    /** When an intent's saved steps miss and the AI finishes the task, that run's steps replace them. */
    var learnFromRuns: Boolean
        get() = kv.bool(LEARN, true)
        set(v) = kv.putBool(LEARN, v)

    /** A review's screenshots stay blurred until tapped. */
    var blurReviews: Boolean
        get() = kv.bool(BLUR, true)
        set(v) = kv.putBool(BLUR, v)

    /** A run keeps going when nobody answers. */
    var unattended: Boolean
        get() = kv.bool(UNATTENDED, false)
        set(v) = kv.putBool(UNATTENDED, v)

    /** Look ahead (iOS speculativeLook): the next look goes once the screen is nearly still (run/LookAhead.kt). */
    var lookAhead: Boolean
        get() = kv.bool(LOOK_AHEAD, true)
        set(v) = kv.putBool(LOOK_AHEAD, v)

    /**
     * Learned repeats (run/Flow.kt): opt-in (off by default). When on alongside [learnFromRuns], the second time a
     * goal ends with a checked done its steps are learned on the Manina service, and later runs of it go step by step
     * from them. Off: nothing is learned and saved flows are not used.
     */
    var learnedRepeats: Boolean
        get() = kv.bool(LEARNED_REPEATS, false)
        set(v) = kv.putBool(LEARNED_REPEATS, v)

    var keepRunData: Boolean
        get() = kv.bool(KEEP_RUN_DATA, false)
        set(v) = kv.putBool(KEEP_RUN_DATA, v)

    /** The Files tab also lists the app's own data. */
    var developerFiles: Boolean
        get() = kv.bool(DEVELOPER_FILES, false)
        set(v) = kv.putBool(DEVELOPER_FILES, v)

    /** The board's firmware as last seen in its status ("0.2.10"), shown while it isn't connected. */
    var boardFirmware: String?
        get() = kv.string(BOARD_FIRMWARE)
        set(v) = kv.putString(BOARD_FIRMWARE, v)

    /** The name the person gave the agent (title, greeting); null: the app's default. Blank clears it. */
    /** The board's update channel (Firmware.target), last read from it: Home's firmware banner works without a connection. */
    var boardTarget: String?
        get() = kv.string(BOARD_TARGET)
        set(v) = kv.putString(BOARD_TARGET, v)

    var agentName: String?
        get() = kv.string(AGENT_NAME)?.trim()?.ifEmpty { null }
        set(v) = kv.putString(AGENT_NAME, v?.trim()?.ifEmpty { null })

    /** Settings › Board: the computer (esp32agent CLI) may see this screen once sharing is started (ShareService). */
    var shareScreen: Boolean
        get() = kv.bool(SHARE_SCREEN, false)
        set(v) = kv.putBool(SHARE_SCREEN, v)

    /** Settings › Keyboard: typing steps use the Manina keyboard when it is on in Android (keyboard/ManinaKeyboard.kt). */
    var maninaKeyboard: Boolean
        get() = kv.bool(MANINA_KEYBOARD, true)
        set(v) = kv.putBool(MANINA_KEYBOARD, v)

    companion object {
        const val MANINA_KEYBOARD = "maninaKeyboard"
        const val SHARE_SCREEN = "shareScreenWithCli"
        const val ASK_MODE = "askMode"
        const val LEARN = "learnFromRuns"
        const val BLUR = "blurScreens"
        const val UNATTENDED = "unattendedMode"
        const val LOOK_AHEAD = "speculativeLook"
        const val LEARNED_REPEATS = "learnedRepeats"
        const val KEEP_RUN_DATA = "keepRunData"
        const val DEVELOPER_FILES = "developerFiles"
        const val BOARD_FIRMWARE = "boardFirmware"
        const val AGENT_NAME = "agentName"
        const val BOARD_TARGET = "boardTarget"

        /** The app's default SharedPreferences (`<package>_preferences`, what PreferenceManager opens). */
        fun of(context: Context): AppSettings {
            @Suppress("DEPRECATION")
            val sp = android.preference.PreferenceManager.getDefaultSharedPreferences(context)
            return AppSettings(Prefs(sp))
        }
    }

    private class Prefs(private val sp: SharedPreferences) : KeyValues {
        override fun bool(key: String, default: Boolean) = sp.getBoolean(key, default)
        override fun putBool(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()
        override fun string(key: String): String? = sp.getString(key, null)
        override fun putString(key: String, value: String?) =
            sp.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }
}
