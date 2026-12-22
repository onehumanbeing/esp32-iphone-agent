package ai.manina.agent

import ai.manina.agent.capture.Shot
import ai.manina.agent.keyboard.KeyboardPicker
import ai.manina.agent.keyboard.ManinaIme
import ai.manina.agent.keyboard.ManinaKeyboard
import ai.manina.agent.ocr.TextLine
import ai.manina.agent.ocr.norm
import ai.manina.agent.run.Safety
import android.text.InputType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardTest {
    @After fun closeList() { KeyboardPicker.current.value = null }

    @Test fun keyboardTextTakesAnyScriptButNothingPrivate() {
        assertTrue(Safety.keyboardText("Buy milk 牛奶 2 boxes 🥛", "Add a note: Buy milk 牛奶 2 boxes 🥛"))
        assertTrue(Safety.keyboardText("明天上午十点开会", "新建笔记：明天上午十点开会"))
        assertTrue("digits the task has", Safety.keyboardText("2048", "search for 2048"))
        assertFalse("digits the run made up", Safety.keyboardText("4821", "search for a game"))
        assertFalse("a line break can send", Safety.keyboardText("hello\nworld", "write hello world"))
        assertFalse(Safety.keyboardText("   ", "x"))
        assertFalse("a password task", Safety.keyboardText("tulip", "type my password tulip"))
    }

    @Test fun passwordFieldsAreKnown() {
        val text = InputType.TYPE_CLASS_TEXT
        assertTrue(ManinaIme.isPassword(text or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(ManinaIme.isPassword(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(ManinaIme.isPassword(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(ManinaIme.isPassword(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertFalse(ManinaIme.isPassword(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertFalse(ManinaIme.isPassword(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertFalse(ManinaIme.isPassword(InputType.TYPE_CLASS_NUMBER))
    }

    @Test fun rowNames() {
        val names = setOf("Manina 键盘", "Manina keyboard").map(::norm).toSet()
        assertTrue(ManinaKeyboard.matches("Manina 键盘", names))
        assertTrue(ManinaKeyboard.matches("Manina Keyboard", names))
        assertFalse(ManinaKeyboard.matches("Sample keyboard", names))
        assertFalse("a line that only mentions it", ManinaKeyboard.matches("Turn on Manina keyboard in Settings", names))
    }

    private fun shot() = Shot("img", 540, 1200, 1080, 2400, 0, ByteArray(Shot.THUMB_W * Shot.THUMB_H), ByteArray(0))
    private fun line(text: String, y: Int) = TextLine(text, 60, y - 20, 60 + 20 * text.length, y + 20)

    /** A list that folds extra keyboards and switches on OK (as MIUI's): unfold, tap the row, then OK. */
    @Test fun picksThroughAFoldedListWithOk() = runTest {
        KeyboardPicker.current.value = KeyboardPicker()
        var unfolded = false
        var row = false
        var switched = false
        val taps = mutableListOf<String>()
        fun lines() = listOfNotNull(line("Sample keyboard", 1500), line("Other input methods", 1900),
            if (unfolded) line("Manina 键盘", 2000) else null, line("Cancel", 2180), line("OK", 2180))
        val ui = ManinaKeyboard.BoardUi(
            shot = { shot() },
            words = { lines() },
            tap = { _, x, y ->
                val hit = lines().first { kotlin.math.abs(it.cx - x) < 1 && kotlin.math.abs(it.cy - y) < 1 }.text
                taps += hit
                when (hit) { "Other input methods" -> unfolded = true; "Manina 键盘" -> row = true; "OK" -> switched = row }
            },
            refocusField = {},
        )
        assertTrue(ui.pick(setOf(norm("Manina 键盘"))) { switched })
        assertEquals(listOf("Other input methods", "Manina 键盘", "OK"), taps)
    }

    /** A plain list switches on the row's tap: nothing else is tapped. */
    @Test fun picksAPlainListWithOneTap() = runTest {
        KeyboardPicker.current.value = KeyboardPicker()
        var switched = false
        val taps = mutableListOf<String>()
        val lines = listOf(line("Sample keyboard", 1500), line("Manina keyboard", 1700))
        val ui = ManinaKeyboard.BoardUi({ shot() }, { if (switched) emptyList() else lines },
            { _, _, y -> taps += lines.first { it.cy == y }.text; switched = true }, {})
        assertTrue(ui.pick(setOf(norm("Manina keyboard"))) { switched })
        assertEquals(listOf("Manina keyboard"), taps)
    }

    /** Another build's Manina keyboard on too (a test phone): the row named exactly is tapped, not neither. */
    @Test fun picksTheExactRowWhenTwoMatch() = runTest {
        KeyboardPicker.current.value = KeyboardPicker()
        var switched = false
        val taps = mutableListOf<String>()
        val lines = listOf(line("Manina keyboard", 1500), line("Manina keyboard 2", 1700))
        val ui = ManinaKeyboard.BoardUi({ shot() }, { if (switched) emptyList() else lines },
            { _, _, y -> taps += lines.first { it.cy == y }.text; switched = true }, {})
        assertTrue(ui.pick(setOf(norm("Manina keyboard"))) { switched })
        assertEquals(listOf("Manina keyboard"), taps)
    }
}
