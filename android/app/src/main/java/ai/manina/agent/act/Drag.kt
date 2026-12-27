package ai.manina.agent.act

/** A single straight stroke. Coordinates are thousandths of the captured display. */
data class Drag(val x1: Int, val y1: Int, val x2: Int, val y2: Int) {
    fun valid() = listOf(x1, y1, x2, y2).all { it in 1..999 } &&
        kotlin.math.hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()) >= 25

    companion object {
        fun parse(words: List<String>): Drag? {
            if (words.size != 4) return null
            val p = words.map { it.toIntOrNull() ?: return null }
            return Drag(p[0], p[1], p[2], p[3]).takeIf { it.valid() }
        }

        val precise = Regex("""(?i)\b(drag|draw|trace|sketch)\b|拖动|拖動|拖拽|拖曳|画线|畫線|绘制|繪製""")
    }
}
