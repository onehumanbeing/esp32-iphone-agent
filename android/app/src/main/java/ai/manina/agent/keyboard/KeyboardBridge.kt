// The run and the Manina keyboard (ManinaIme) talk inside the app's own process: the keyboard is a service of this
// app, so nothing crosses a process boundary and nothing is exported. A typing step opens a session with a random
// token; the keyboard inserts text only for that session's token, while it is fresh, into a field of another app.
// Outside a session the keyboard hands the phone straight back to the person's own keyboard.
package ai.manina.agent.keyboard

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

object KeyboardBridge {
    /** A typing step that may use the keyboard: its token, and the keyboard to give back afterwards. */
    data class Session(val token: String, val previous: String?, val started: Long)

    /** The field the keyboard is attached to now: its app, input type and when it attached (elapsed ms). */
    data class Field(val pkg: String, val inputType: Int, val at: Long, val password: Boolean)

    /** What happened to one insert. */
    data class Inserted(val ok: Boolean, val readBack: String?, val reason: String = "")

    @Volatile var session: Session? = null
        private set

    private val _field = MutableStateFlow<Field?>(null)
    val field: StateFlow<Field?> = _field

    /** The keyboard's own end, set while Android has it running (ManinaIme.onCreate / onDestroy). */
    @Volatile internal var ime: Ime? = null

    internal interface Ime {
        fun insert(text: String): Inserted
        fun giveBack(previous: String?): Boolean
    }

    /** A session lives as long as one typing step: 30 s is far above the ~3 s one takes, and only guards a lost step. */
    const val SESSION_MS = 30_000L

    fun open(context: Context, previous: String?): Session {
        val s = Session(UUID.randomUUID().toString(), previous, SystemClock.elapsedRealtime())
        session = s
        prefs(context).edit().putString(PREVIOUS, previous).apply()
        return s
    }

    fun close(s: Session) {
        if (session?.token == s.token) session = null
    }

    fun live(token: String?): Boolean {
        val s = session ?: return false
        return token != null && s.token == token && SystemClock.elapsedRealtime() - s.started < SESSION_MS
    }

    internal fun attached(f: Field?) { _field.value = f }

    /** Puts [text] into the attached field for the session [token]. */
    fun insert(token: String, text: String): Inserted {
        if (!live(token)) return Inserted(false, null, "no session")
        val ime = ime ?: return Inserted(false, null, "keyboard not running")
        return ime.insert(text)
    }

    /** Asks the keyboard to switch back to [previous]; false when it is not running (nothing to give back). */
    fun giveBack(previous: String?): Boolean = ime?.giveBack(previous) ?: false

    /** The keyboard to give back, kept on disk: a run that died mid-step still gets the person's keyboard back. */
    fun storedPrevious(context: Context): String? = prefs(context).getString(PREVIOUS, null)

    private fun prefs(context: Context) = context.getSharedPreferences("manina_keyboard", Context.MODE_PRIVATE)
    private const val PREVIOUS = "previous"
}
