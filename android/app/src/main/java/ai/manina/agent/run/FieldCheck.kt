// Typing checked through the screen check (probe/ScreenProbe.kt): the focused field's text read from Android, not
// from OCR of the screenshot. Null field: no screen check, or no field with focus; Delivery then uses its OCR checks.
package ai.manina.agent.run

import ai.manina.agent.probe.ScreenProbe
import kotlinx.coroutines.delay

internal object FieldCheck {
    /** The editable field with focus in another app (Manina's own screen is never typed into), or null. */
    fun field(): ScreenProbe.Field? = ScreenProbe.read { it.focused() }
        ?.takeIf { it.editable && it.pkg.isNotEmpty() && !it.pkg.startsWith("ai.manina.agent") }

    /** The field holds [text]: exactly, or with only spaces around it that a field adds itself. */
    fun holds(f: ScreenProbe.Field, text: String) = f.text == text || f.text.trim() == text.trim()

    /** Whether the field holds [text] now or within [ms]; the app can apply typed text a moment late. */
    suspend fun typed(text: String, ms: Long = 1_500): Boolean {
        val tries = (ms / POLL_MS).toInt().coerceAtLeast(1)
        repeat(tries) {
            val f = field()
            if (f != null && !f.password && holds(f, text)) return true
            delay(POLL_MS)
        }
        return false
    }

    private const val POLL_MS = 150L
}
