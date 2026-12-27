package ai.manina.agent.run

import ai.manina.agent.ocr.TextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DualChooserTest {
    private val w = 1080
    private val h = 2400

    /** A chooser sheet: the app's name under two icons side by side, the copy on the right. */
    @Test fun sideBySideTheLeftIsTheApp() {
        val lines = listOf(TextLine("选择要打开的应用", 300, 1500, 780, 1560), TextLine("优酷视频", 640, 1900, 880, 1950), TextLine("优酷视频", 200, 1900, 440, 1950))
        val at = DualChooser.main("优酷视频", lines, w, h)!!
        assertEquals(320.0, at.x, 1.0)
        assertEquals(1925.0, at.y, 1.0)
    }

    @Test fun stackedTheUpperIsTheApp() {
        val lines = listOf(TextLine("Notes", 100, 1700, 300, 1750), TextLine("Notes", 100, 1500, 300, 1550))
        assertEquals(1525.0, DualChooser.main("Notes", lines, w, h)!!.y, 1.0)
    }

    /** One name is no chooser (the icon tap's own check); three or more are a list, not a pair of copies. */
    @Test fun onlyAPairIsAChooser() {
        assertNull(DualChooser.main("Notes", listOf(TextLine("Notes", 100, 1500, 300, 1550)), w, h))
        val three = listOf(TextLine("Notes", 100, 500, 300, 550), TextLine("Notes", 100, 900, 300, 950), TextLine("Notes", 100, 1300, 300, 1350))
        assertNull(DualChooser.main("Notes", three, w, h))
        assertNull(DualChooser.main("Notes", listOf(TextLine("Weather", 100, 500, 300, 550)), w, h))
    }

    /** The app and its copy on one Home page (Xiaomi puts the copy's icon after the app's). */
    @Test fun aHomePageWithTheCopyTapsTheApp() {
        val lines = listOf(TextLine("优酷视频", 287, 1240, 541, 1290), TextLine("优酷视频", 539, 1240, 793, 1290), TextLine("相机", 600, 2100, 700, 2150))
        assertEquals(414.0, DualChooser.main("优酷视频", lines, w, h)!!.x, 1.0)
    }
}
