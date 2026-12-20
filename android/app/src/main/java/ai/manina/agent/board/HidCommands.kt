// Every command line the app sends to the board, in one place: adjust here after a hardware test.
// The pen (absolute) takes press/release/click after an `abs`; the mouse takes them after a `move`/`home`.
// The board is a Bluetooth HID absolute pointer + keyboard + consumer control paired to this phone; its GATT `cmd`
// characteristic takes `<id> <command>` (docs/ble-protocol.md, hardware/hid_bridge/hid_bridge.ino).
package ai.manina.agent.board

object HidCommands {
    /** Absolute pointer range on each axis, across the whole screen (firmware `abs`). */
    const val ABS_MAX = 32767

    /** Per-report step for a swipe's glide (firmware default 245 per 8 ms; 400 ≈ a 300 ms swipe across half the screen). */
    const val SWIPE_STEP = 400

    /** Bytes per `type` line: short, so one line stays well inside the firmware's 4 s type budget. */
    const val TYPE_CHUNK = 16

    const val PING = "ping"
    const val CLICK = "click"
    const val PRESS = "press"
    const val RELEASE = "release"
    /** Releases every button, key and consumer control. Sent when a task ends, stops or fails. */
    const val RESET = "reset"

    /** Mouse path: slam the mouse pointer into the top-left corner. */
    const val HOME_CORNER = "home"

    /** Mouse path: a paced relative move in mouse units (the firmware caps it at one screen). */
    fun move(dx: Int, dy: Int) = "move $dx $dy"
    /** [pace]: units per report (firmware default 10); slow for small corrections, which Android doesn't accelerate. */
    fun move(dx: Int, dy: Int, pace: Int) = "move $dx $dy $pace"

    fun abs(x: Int, y: Int) = "abs $x $y"
    fun absGlide(x: Int, y: Int, step: Int = SWIPE_STEP) = "abs $x $y $step"
    fun pressFor(ms: Int) = "press_for $ms"
    fun type(text: String) = "type $text"
    fun key(combo: String) = "key $combo"

    /** Paste what the app put on the clipboard (non-ASCII text: Chinese, emoji). Firmware keys: `ctrl`, single chars. */
    val PASTE = key("ctrl+v")
    /** Select all in the focused field, so the next text replaces what is there. */
    val SELECT_ALL = key("ctrl+a")

    /**
     * Back: Escape (Android's Generic.kcm turns it into BACK; measured on the Mi Note). Options tried in order until
     * the board answers ok.
     */
    val BACK: List<String> = listOf(key("esc"))

    /**
     * Home: Alt+Escape. Android's Generic.kcm falls back to HOME for Escape with Alt (or Meta) held; checked on our
     * test phone (Android 13). Never the Meta (Windows/Command) key: newer Android versions and vendor skins give it
     * system actions of their own (the assistant, all apps, the keyboard shortcut help). The consumer `homescreen`
     * key is refused over Bluetooth HID by the firmware, so it isn't sent. Tried in order until one answers ok;
     * after that the app starts the launcher itself.
     */
    val HOME: List<String> = listOf(key("alt+esc"))

    /** ASCII the board's US keyboard can type (printable 0x20..0x7e). Anything else goes through the clipboard. */
    fun isTypable(text: String) = text.isNotEmpty() && text.all { it in ' '..'~' }

    /** Swipe: put the pointer down at the start, press, glide to the end, release. */
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): List<String> = listOf(abs(x1, y1), PRESS, absGlide(x2, y2), RELEASE)

    /** Tap: move there, click. */
    fun tap(x: Int, y: Int): List<String> = listOf(abs(x, y), CLICK)

    /** `err typed N of M: budget|asleep` (firmware 0.2.6+): how many bytes went out before it stopped. */
    fun typedCount(reply: String): Int? = Regex("""typed (\d+) of \d+""").find(reply)?.groupValues?.get(1)?.toIntOrNull()

    /** A partial receipt authorizes only the remaining suffix of this exact chunk. */
    fun partial(reply: String, length: Int): Int? {
        val match = Regex("""err typed (\d+) of (\d+): budget""").matchEntire(reply) ?: return null
        if (match.groupValues[2].toIntOrNull() != length) return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it in 1..length }
    }
}
