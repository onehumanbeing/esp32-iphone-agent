// The hand a run acts with. BleBoard is the ESP32 board over BLE, the only board the app ships. A simulated board
// (androidTest's SimBoard, like the CLI's ESP32AGENT_SIM) is installed by instrumentation tests through [Boards.sim],
// so the app can be tested end to end on an emulator or in the cloud, where there is no board. The app itself never
// sets it: input into other apps only ever comes from the real board.
package ai.manina.agent.board

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Points are device pixels of the screen as it is now ([w] x [h] the real display size, [rotation] Display.getRotation()). */
interface Board {
    suspend fun tap(x: Double, y: Double, w: Int, h: Int, rotation: Int)
    suspend fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, w: Int, h: Int, rotation: Int)
    suspend fun type(text: String)
    /** Selects all text in the focused field (Ctrl+A), so what is typed next replaces it. */
    suspend fun selectAll() {}
    /** Puts [text] in through the clipboard and Ctrl+V. */
    suspend fun paste(text: String) = type(text)
    suspend fun back()
    /** Presses Home; false when the board has no Home key (the app then starts the launcher itself). */
    suspend fun home(): Boolean
    /** Lets go of every button and key (task end, stop, failure). */
    suspend fun reset()
}

object Boards {
    /** Instrumentation tests only: the simulated board a run uses instead of the paired one. Null in the app. */
    @VisibleForTesting
    @Volatile
    var sim: Board? = null
}

/** From writing the clipboard to Ctrl+V (was 150 ms). The run checks the screen after a paste (RunLoop.pasted). */
private const val PASTE_WAIT_MS = 500L

/** The paired ESP32 board: its pointer ([pointer], pen or mouse) and keyboard over the BLE command link. */
class BleBoard(private val context: Context, private val link: BoardLink, private val pointer: PointerMode, val checkInput: () -> Unit) : Board {
    val mouseScale get() = (pointer as? MousePointer)?.arrowScale

    override suspend fun tap(x: Double, y: Double, w: Int, h: Int, rotation: Int) = pointer.tap(x, y, w, h, rotation)

    override suspend fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, w: Int, h: Int, rotation: Int) =
        pointer.swipe(x1, y1, x2, y2, w, h, rotation)

    override suspend fun back() {
        if (!link.firstOk(HidCommands.BACK)) throw IllegalStateException("the board has no Back key")
    }

    override suspend fun home() = link.firstOk(HidCommands.HOME)

    override suspend fun type(text: String) {
        if (text.isEmpty()) return
        if (HidCommands.isTypable(text)) {
            for (chunk in text.chunked(HidCommands.TYPE_CHUNK)) {
                var rest = chunk
                while (rest.isNotEmpty()) { // firmware 0.2.6+ stops early on its budget: send the rest
                    val r = link.send(HidCommands.type(rest))
                    if (CommandReply.accepted(r)) break
                    val n = HidCommands.typedCount(r)?.takeIf { r.startsWith("err typed ") && it in 1..rest.length }
                        ?: throw BoardError("Text delivery is uncertain.", uncertain = true)
                    rest = rest.substring(n)
                }
            }
            return
        }
        // Chinese, emoji: the board's keyboard can't type them. Put the text on the clipboard and paste.
        paste(text)
    }

    override suspend fun selectAll() { link.ok(HidCommands.SELECT_ALL) }

    override suspend fun paste(text: String) {
        withContext(Dispatchers.Main) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Manina", text))
        }
        delay(PASTE_WAIT_MS)
        link.ok(HidCommands.PASTE)
    }

    override suspend fun reset() {
        runCatching {
            // Older firmware without `reset`: at least let go of the button.
            if (link.send(HidCommands.RESET).startsWith("err unknown")) link.send(HidCommands.RELEASE)
        }
    }
}
