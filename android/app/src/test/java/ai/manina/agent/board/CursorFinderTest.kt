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

    /**
     * Android's text pointer over a notes editor, as captured on our test phone (scale 0.92): a 3 px stem 39 rows long
     * between two bars. Found with its hot spot (the stem's middle) as the tip; a plain "l" of text is not.
     */
    @Test fun findsTheTextPointer() {
        fun beam(cx: Int, top: Int): (Int, Int) -> Int = { x, y ->
            val dx = x - cx
            val dy = y - top
            when {
                dy in -4..-2 && Math.abs(dx) in 2..9 -> 0     // top bar
                dy == -1 && Math.abs(dx) <= 2 -> 0
                dy in 0..38 && Math.abs(dx) <= 1 -> 0          // stem
                dy == 39 && Math.abs(dx) <= 2 -> 0
                dy in 40..42 && Math.abs(dx) in 2..9 -> 0     // bottom bar
                else -> 250
            }
        }
        val before = CursorFinder.candidates(300, 300, 0.92f, beam(20, 10))
        val after = CursorFinder.candidates(300, 300, 0.92f, beam(150, 100))
        val tip = CursorFinder.moved(before, after, 150.0, 120.0, 0.92f)!!
        assertEquals(150, tip.x)
        assertTrue(tip.y in 117..121)
        val letter: (Int, Int) -> Int = { x, y -> if (x in 149..151 && y in 100..140) 0 else 250 }
        assertEquals(0, CursorFinder.candidates(300, 300, 0.92f, letter).size)
    }

    /** Android's link pointer as captured on our test phone (scale 0.92): its tip is the top of the raised finger. */
    @Test fun findsTheLinkPointer() {
        val hand = listOf(
            "...++...................................",
            "..++++.........................+........",
            "...+++........................+++.......",
            "...+++...........+++++++......++++.....+",
            "...++++.........++#####++......++++....+",
            "...+++++......++#########+.....++++....+",
            "+++++++++++++++###+...+##+......++++....",
            "+++++++++++++++##+.....+##.......++++...",
            "............+++##+.....+##........+++...",
            "...............+#+.....+##+........+....",
            ".........+.....+#+.....+##+.............",
            "........++++...+#+.....+##+.............",
            "+.......+++++..+#+.....+##+.............",
            ".........+++++++#+.....+##+.............",
            "...........++++##+.....+##+.+++++++.....",
            "............+++##+.....+##+.+++++++.....",
            ".............++##+.....+##+++++++++.....",
            "..............+##+.....+##+++++++++.....",
            "..........++...##+.....+#########++.....",
            "..........+++..+#+.....+##########++....",
            ".........++++..+#+.....+##+....+#######+",
            "+.......++#++..+#+.....+##+....+########",
            "+.....++####+++##+.....+##.....+###++++#",
            "++...+########+##+.....+##.....+##+....+",
            "+++.+###++.+#####+.....+##.....+##+.....",
            "+++++##+....++###+.....+##.....+##+.....",
            ".+++##+......+###+.....+##.....+##+.....",
            "..+##++.......+##+......++......++......",
            "..++##+........+#+......................",
            "++++##+........+++......................",
            "++++###+........++......................",
            "+++.++##+........+......................",
            "+....+##++..............................",
            ".....++##+..............................",
            "......++##+.............................",
            ".......++##+............................",
            "........+###+...........................",
            ".........+##+...........................",
            ".........++##+..........................",
            "..........+##+..........................",
            "..........++##..........................",
            "...........+##+.........................",
            "...........++##.........................",
            "............+##+........................",
            "............++#++.......................",
            ".............+##+.......................",
            ".............+##++......................",
            "..............+##+......................",
            "..............++##+.....................",
            "...............+###+...................+",
            "................+###+++++++++++++++++++#",
        )
        fun at(ox: Int, oy: Int): (Int, Int) -> Int = { x, y ->
            when (hand.getOrNull(y - oy)?.getOrNull(x - ox)) { '#' -> 20; '+' -> 130; else -> 250 }
        }
        val before = CursorFinder.candidates(300, 300, 0.92f, at(5, 5))
        val after = CursorFinder.candidates(300, 300, 0.92f, at(150, 100))
        val tip = CursorFinder.moved(before, after, 170.0, 104.0, 0.92f)!!
        assertTrue("$tip", tip.x in 168..172 && tip.y in 103..105)
    }
}
