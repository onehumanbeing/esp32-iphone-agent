package ai.manina.agent.run

import ai.manina.agent.probe.ScreenProbe
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Typing read back through the screen check (FieldCheck.kt), with a stand-in for the accessibility service. */
class FieldCheckTest {
    private class Fake(var field: ScreenProbe.Field?, val fail: Boolean = false) : ScreenProbe.Source {
        var reads = 0
        override fun foreground(): String? = field?.pkg
        override fun focused(): ScreenProbe.Field? { reads++; if (fail) throw IllegalStateException(); return field }
        override fun keyboardShown() = true
        override fun switchKeyboard(id: String) = false
    }

    private fun f(text: String, pkg: String = "com.android.settings", password: Boolean = false, editable: Boolean = true) =
        ScreenProbe.Field(pkg, text, "Search", password, editable)

    @After fun off() { ScreenProbe.source = null }

    @Test fun noScreenCheckNoField() {
        assertNull(FieldCheck.field())
    }

    @Test fun manina_s_own_and_read_only_fields_are_not_fields() {
        ScreenProbe.source = Fake(f("", pkg = "ai.manina.agent"))
        assertNull(FieldCheck.field())
        ScreenProbe.source = Fake(f("", editable = false))
        assertNull(FieldCheck.field())
        ScreenProbe.source = Fake(f(""))
        assertEquals("com.android.settings", FieldCheck.field()?.pkg)
    }

    @Test fun a_failing_read_is_no_answer() {
        ScreenProbe.source = Fake(f(""), fail = true)
        assertNull(FieldCheck.field())
    }

    @Test fun typed_text_read_back() = runTest {
        ScreenProbe.source = Fake(f("battery"))
        assertTrue(FieldCheck.typed("battery"))
        ScreenProbe.source = Fake(f("battery "))
        assertTrue(FieldCheck.typed("battery"))
    }

    @Test fun other_text_or_a_password_field_is_not_typed() = runTest {
        // a keyboard that keeps the board's letters as pinyin leaves other text in the field
        val fake = Fake(f("ba"))
        ScreenProbe.source = fake
        assertFalse(FieldCheck.typed("battery", ms = 450))
        assertTrue(fake.reads >= 3)
        ScreenProbe.source = Fake(f("battery", password = true))
        assertFalse(FieldCheck.typed("battery", ms = 300))
    }
}
