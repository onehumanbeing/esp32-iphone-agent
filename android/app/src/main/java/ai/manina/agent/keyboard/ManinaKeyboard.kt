// A run's typing step through the Manina keyboard (ManinaIme), when the person turned it on: switch to it through
// Android's keyboard list (KeyboardPicker, the board taps the row), hand it the text, read the field back, switch to
// the person's keyboard again. Whenever a step doesn't work out nothing is typed, the person's keyboard is put back and
// the caller types with the board's keyboard as before. iOS: ios/IPhoneAgent/Agent/ManinaTyper.swift.
package ai.manina.agent.keyboard

import ai.manina.agent.capture.Shot
import ai.manina.agent.capture.StaleFrame
import ai.manina.agent.data.AppSettings
import ai.manina.agent.ocr.TextLine
import ai.manina.agent.ocr.norm
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class ManinaKeyboard(private val context: Context) {
    sealed class Outcome {
        /** In the field; [readBack] what the field holds before the cursor now (null: the field doesn't say). */
        data class Typed(val readBack: String?, val restored: Boolean) : Outcome()
        /** Nothing typed through the keyboard; [restored] false only if the person's keyboard could not be put back. */
        data class Skipped(val reason: String, val restored: Boolean) : Outcome()
        /** Not typed, never to be retried another way: a password field. */
        data class Refused(val reason: String, val restored: Boolean) : Outcome()
    }

    /** What the step needs from the run. */
    interface Ui {
        /**
         * With Android's keyboard list up: picks the Manina keyboard's row (named one of [names]) until [picked] says
         * Android switched to it; false when it could not.
         */
        suspend fun pick(names: Set<String>, picked: () -> Boolean): Boolean
        /** Taps the field the agent tapped before, when it lost its focus to the list. */
        suspend fun refocus()
    }

    /**
     * The board's way to pick: read the list off frames and tap a line once it holds still on two frames in a row. Some
     * lists fold extra keyboards under "Other input methods" and switch only on OK (MIUI); those get a tap each.
     */
    class BoardUi(
        private val shot: suspend () -> Shot,
        private val words: suspend (Shot) -> List<TextLine>,
        private val tap: suspend (Shot, Double, Double) -> Unit,
        private val refocusField: suspend () -> Unit,
    ) : Ui {
        override suspend fun pick(names: Set<String>, picked: () -> Boolean): Boolean {
            val end = SystemClock.elapsedRealtime() + LIST_MS
            delay(LIST_FIRST_MS)
            var last: TextLine? = null
            var unfolded = false
            var tapped = false
            var confirmed = false
            while (SystemClock.elapsedRealtime() < end) {
                if (picked()) return true
                val s = shot()
                val lines = if (KeyboardPicker.current.value == null) emptyList() else words(s)
                // Two rows can match (another build's Manina keyboard is on too): the one named exactly wins.
                fun one(set: Set<String>) = lines.filter { matches(it.text, set) }.let { hits ->
                    hits.singleOrNull() ?: hits.filter { norm(it.text) in set }.singleOrNull()
                }
                val target = when {
                    tapped -> if (confirmed) null else lines.filter { norm(it.text) in CONFIRM }.singleOrNull()
                    else -> one(names) ?: if (unfolded) null else one(MORE)
                }
                if (target != null && last != null && target.text == last.text && kotlin.math.abs(target.cy - last.cy) <= target.height / 2.0) {
                    try { tap(s, target.cx, target.cy) } catch (e: StaleFrame) { last = null; continue }
                    when {
                        tapped -> confirmed = true
                        matches(target.text, names) -> tapped = true
                        else -> unfolded = true
                    }
                    last = null
                } else last = target
                delay(LIST_POLL_MS)
            }
            return picked()
        }

        override suspend fun refocus() = refocusField()
    }

    private val imm get() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private val me get() = ManinaIme.id(context)

    /** Turned on in Android's keyboard settings. */
    fun installed(): Boolean = imm.enabledInputMethodList.any { it.id == me }

    /** On in Android and not switched off in Settings › Keyboard. */
    fun usable(): Boolean = installed() && AppSettings.of(context).maninaKeyboard

    private fun current(): String? = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)

    /** The keyboard Android has in use now (for logs and the harness). */
    fun currentId(): String? = current()
    fun inUse(): Boolean = current() == me

    suspend fun type(text: String, ui: Ui): Outcome {
        if (!usable()) return Outcome.Skipped("the Manina keyboard is off", true)
        val was = current()
        val previous = if (was == me) KeyboardBridge.storedPrevious(context) else was
        val session = KeyboardBridge.open(context, previous)
        try {
            val since = SystemClock.elapsedRealtime()
            // The screen check on (Android 11+): Android switches to the keyboard directly, no list to tap.
            if (was != me && ai.manina.agent.probe.ScreenProbe.read { it.switchKeyboard(me) } == true && waitFor(SWITCH_MS) { current() == me }) {
                android.util.Log.i("Manina", "keyboard: switched by the screen check")
            } else if (was != me) {
                withContext(Dispatchers.Main) { KeyboardPicker.open(context) }
                // The see-through screen never came (a Xiaomi phone blocks it from the background until the person
                // allows pop-ups): no list to wait 8 s for; the board types instead.
                if (!waitFor(PICKER_MS) { KeyboardPicker.current.value != null })
                    return Outcome.Skipped("the keyboard list didn't open", putBack(previous, ui))
                if (!ui.pick(labels()) { current() == me }) return Outcome.Skipped("the Manina keyboard was not picked in the keyboard list", putBack(previous, ui))
                if (!waitFor(SWITCH_MS) { current() == me })
                    return Outcome.Skipped("Android did not switch to the Manina keyboard", putBack(previous, ui))
            }
            // Right after a switch Android often starts the keyboard on the app's window, not its field: tap it again.
            var field = attached(since, FIELD_FIRST_MS)
            if (field == null) {
                runCatching { ui.refocus() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                field = attached(since)
            }
            if (field == null) return Outcome.Skipped(NO_FIELD, putBack(previous, ui))
            if (field.password) return Outcome.Refused("a password field", putBack(previous, ui))
            val r = withContext(Dispatchers.Main) { KeyboardBridge.insert(session.token, text) }
            val restored = putBack(previous, ui)
            return when {
                r.ok -> Outcome.Typed(r.readBack, restored)
                r.readBack != null -> Outcome.Refused("the field holds other text: check it", restored)
                else -> Outcome.Skipped(r.reason, restored)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                KeyboardPicker.close()
                if (current() == me) KeyboardBridge.giveBack(previous)
                KeyboardBridge.close(session)
            }
        }
    }

    private fun labels(): Set<String> {
        val loaded = imm.enabledInputMethodList.firstOrNull { it.id == me }?.loadLabel(context.packageManager)?.toString()
        // The names it may show under are only a fallback: with them, another build's keyboard matched too.
        return (if (loaded.isNullOrBlank()) setOf("Manina keyboard", "Manina 键盘") else setOf(loaded)).map(::norm).filter { it.isNotEmpty() }.toSet()
    }

    /** The field the keyboard attached to after [since]: an app's own field, not Manina's screen. */
    private suspend fun attached(since: Long, ms: Long = FIELD_MS): KeyboardBridge.Field? {
        var f: KeyboardBridge.Field? = null
        waitFor(ms) { KeyboardBridge.field.value?.takeIf { it.at >= since }.also { f = it } != null }
        return f
    }

    /** Switches back to [previous]; true once Android has a keyboard other than Manina's in use. */
    private suspend fun putBack(previous: String?, ui: Ui): Boolean {
        if (current() != me) return true
        withContext(Dispatchers.Main) { KeyboardBridge.giveBack(previous) }
        if (waitFor(SWITCH_MS) { current() != me }) return true
        val back = previous?.takeIf { p -> imm.enabledInputMethodList.any { it.id == p } }
        if (back != null && ai.manina.agent.probe.ScreenProbe.read { it.switchKeyboard(back) } == true &&
            waitFor(SWITCH_MS) { current() != me }) return true
        // Android never started the keyboard on the field (MIUI keeps password fields to its own), so it can't switch
        // itself: pick the person's keyboard in the list instead.
        val names = labelsOf(previous)
        if (names.isEmpty()) return false
        withContext(Dispatchers.Main) { KeyboardPicker.open(context) }
        return try { ui.pick(names) { current() != me } || waitFor(SWITCH_MS) { current() != me } } finally { withContext(NonCancellable + Dispatchers.Main) { KeyboardPicker.close() } }
    }

    private fun labelsOf(previous: String?): Set<String> {
        val list = imm.enabledInputMethodList
        val ime = list.firstOrNull { it.id == previous && it.id != me } ?: list.firstOrNull { it.id != me } ?: return emptySet()
        return setOf(norm(ime.loadLabel(context.packageManager).toString())).filter { it.isNotEmpty() }.toSet()
    }

    private suspend fun waitFor(ms: Long, check: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (true) {
            if (check()) return true
            if (SystemClock.elapsedRealtime() >= end) return false
            delay(50)
        }
    }

    companion object {
        fun matches(text: String, names: Set<String>) = norm(text).let { t -> names.any { it in t && t.length <= it.length + 4 } }

        const val NO_FIELD = "no text field has focus"
        private val MORE = setOf("其他输入法", "更多输入法", "Other input methods", "Other keyboards").map(::norm).toSet()
        private val CONFIRM = setOf("确定", "OK", "完成", "Done").map(::norm).toSet()

        // Waits; each step ends as soon as it is done. LIST_MS covers up to three taps on a list read by OCR.
        const val LIST_MS = 8_000L
        const val LIST_FIRST_MS = 350L
        const val LIST_POLL_MS = 250L
        const val SWITCH_MS = 3_000L
        /** The see-through screen shows within ~0.3 s on our test phones; 2 s before taking it as blocked. */
        const val PICKER_MS = 2_000L
        const val FIELD_FIRST_MS = 1_000L
        const val FIELD_MS = 3_000L
    }
}
