// The simulated board (the CLI's ESP32AGENT_SIM, for Android): does what the ESP32 board does for a run, but with the
// instrumentation's UiAutomation instead of Bluetooth HID. It exists only in the test APK, so the shipped app gains no
// way to put input into other apps; the app's own code (BoardPhone, its coordinates, launcher intents) runs unchanged.
package ai.manina.agent.sim

import ai.manina.agent.board.Board
import ai.manina.agent.board.HidCommands
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

class SimBoard(private val device: UiDevice) : Board {
    /** Every command, in the board's own words (HidCommands-like), for the test to check. */
    val log = CopyOnWriteArrayList<String>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun note(line: String) { log += line; Log.i("ManinaSim", line) }

    override suspend fun tap(x: Double, y: Double, w: Int, h: Int, rotation: Int) {
        note("tap ${x.roundToInt()} ${y.roundToInt()} (${w}x$h r$rotation)")
        if (!device.click(x.roundToInt(), y.roundToInt())) throw IllegalStateException("sim: tap refused")
    }

    override suspend fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, w: Int, h: Int, rotation: Int) {
        note("swipe ${x1.roundToInt()} ${y1.roundToInt()} ${x2.roundToInt()} ${y2.roundToInt()}")
        // ~5 ms per step: 60 steps is the board's ~300 ms glide.
        if (!device.swipe(x1.roundToInt(), y1.roundToInt(), x2.roundToInt(), y2.roundToInt(), 60)) throw IllegalStateException("sim: swipe refused")
    }

    override suspend fun type(text: String) {
        if (text.isEmpty()) return
        note("type $text")
        if (HidCommands.isTypable(text)) {
            // The board's US keyboard: the same key events a hardware keyboard sends.
            val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
                ?: throw IllegalStateException("sim: can't type $text")
            for (e in events) {
                val now = SystemClock.uptimeMillis()
                instrumentation.uiAutomation.injectInputEvent(KeyEvent(now, now, e.action, e.keyCode, 0, e.metaState), true)
            }
            return
        }
        // Like the board: the text on the clipboard, then Ctrl+V.
        withContext(Dispatchers.Main) {
            val cm = instrumentation.targetContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Manina", text))
        }
        delay(150)
        key(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
    }

    override suspend fun back() { note("back"); device.pressBack() }

    override suspend fun home(): Boolean { note("home"); return device.pressHome() }

    override suspend fun reset() { note("reset") }

    private fun key(code: Int, meta: Int) {
        val now = SystemClock.uptimeMillis()
        val ui = instrumentation.uiAutomation
        ui.injectInputEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta), true)
        ui.injectInputEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta), true)
    }
}
