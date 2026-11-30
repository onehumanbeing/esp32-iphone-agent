package ai.manina.agent.board

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorFinderTest {
    /** A mid-grey screen with an Android-like arrow (white outline, black fill) whose tip is at (tx, ty). */
    private fun screen(w: Int, h: Int, tx: Int, ty: Int): (Int, Int) -> Int = { x, y ->
        val dx = x - tx
        val dy = y - ty
        when {
            dy < 0 || dy > 34 -> 128
            dx == -1 -> 255                                   // left outline
            dx >= 0 && dx <= (dy * 0.55).toInt() -> 0         // fill, widening downwards
            dx == (dy * 0.55).toInt() + 1 -> 255              // right outline
            else -> 128
        }
    }

    @Test fun findsTheArrowThatMoved() {
        val before = CursorFinder.candidates(300, 300, 1f, screen(300, 300, 2, 2))
        val after = CursorFinder.candidates(300, 300, 1f, screen(300, 300, 150, 100))
        val tip = CursorFinder.moved(before, after, 140.0, 110.0, 1f)!!
        assertEquals(150, tip.x)
        assertTrue(tip.y in 100..103) // the tip's first rows are thinner than the outline offset
    }

    @Test fun anArrowThatStayedIsNotThePointer() {
        val same = CursorFinder.candidates(300, 300, 1f, screen(300, 300, 150, 100))
        assertNull(CursorFinder.moved(same, same, 150.0, 100.0, 1f))
    }

    @Test fun plainScreenHasNoArrow() {
        assertEquals(0, CursorFinder.candidates(200, 200, 1f) { _, _ -> 128 }.size)
    }
}
