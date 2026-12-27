// What the run can read about the screen from Android itself rather than from pixels: the app in front, the field
// that has focus and its text, whether a keyboard is up. The source is the read-only accessibility service of the
// GitHub build (src/oss/.../ScreenCheckService.kt), on only when the person turned it on; the Play build has none, and
// every caller falls back to the pixel checks when [source] is null. It never taps, types or changes anything; the
// board does all of that. The one exception is switching to the Manina keyboard the person turned on ([switchKeyboard]).
package ai.manina.agent.probe

object ScreenProbe {
    /** The field with input focus: its app, text ("" when it only shows its hint), hint, and whether it hides its text. */
    data class Field(val pkg: String, val text: String, val hint: String, val password: Boolean, val editable: Boolean)

    interface Source {
        /** The package of the app window in front (not a keyboard, not the status bar), or null when unknown. */
        fun foreground(): String?
        /** The focused input field, or null when none has focus. */
        fun focused(): Field?
        /** Whether a keyboard window is on screen. */
        fun keyboardShown(): Boolean
        /** Switches to the enabled keyboard [id] (Android 11+); false when Android can't. */
        fun switchKeyboard(id: String): Boolean
    }

    @Volatile var source: Source? = null

    /** The source, null on any error inside it: a failed read is no answer, and the caller uses its pixel check. */
    fun <T> read(block: (Source) -> T?): T? {
        val s = source ?: return null
        return try { block(s) } catch (e: Exception) { android.util.Log.w("Manina", "screen check: ${e.javaClass.simpleName}"); null }
    }
}
