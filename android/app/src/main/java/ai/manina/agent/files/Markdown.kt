// The Markdown the agent and the user write (README.md, notes), split into blocks for MarkdownView. Small on purpose:
// headings, paragraphs, lists, quotes, code, rules, tables and images; inline styles are handled by the view.
package ai.manina.agent.files

sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data class Item(val marker: String, val text: String, val depth: Int) : MdBlock()
    data class Quote(val text: String) : MdBlock()
    data class Code(val text: String) : MdBlock()
    data class Table(val rows: List<List<String>>) : MdBlock()
    data class Image(val alt: String, val src: String) : MdBlock()
    data object Rule : MdBlock()
}

object Markdown {
    private val heading = Regex("""^(#{1,6})\s+(.*?)\s*#*$""")
    private val bullet = Regex("""^(\s*)([-*+]|\d+[.)])\s+(.*)$""")
    private val image = Regex("""^!\[([^\]]*)]\(\s*<?([^)>\s]+)>?(?:\s+"[^"]*")?\s*\)$""")
    private val rule = Regex("""^(\*\s*){3,}$|^(-\s*){3,}$|^(_\s*){3,}$""")
    private val tableDivider = Regex("""^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?$""")

    fun blocks(text: String): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        val lines = text.replace("\r\n", "\n").lines()
        val para = mutableListOf<String>()
        fun flush() { if (para.isNotEmpty()) { out += MdBlock.Paragraph(para.joinToString(" ")); para.clear() } }
        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trim()
            when {
                line.startsWith("```") || line.startsWith("~~~") -> {
                    flush()
                    val fence = line.take(3)
                    val code = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith(fence)) code += lines[i++]
                    out += MdBlock.Code(code.joinToString("\n"))
                }
                line.isEmpty() -> flush()
                heading.matches(line) -> { flush(); heading.find(line)!!.let { out += MdBlock.Heading(it.groupValues[1].length, it.groupValues[2]) } }
                rule.matches(line) -> { flush(); out += MdBlock.Rule }
                image.matches(line) -> { flush(); image.find(line)!!.let { out += MdBlock.Image(it.groupValues[1], it.groupValues[2]) } }
                line.startsWith(">") -> {
                    flush()
                    val quote = mutableListOf<String>()
                    while (i < lines.size && lines[i].trim().startsWith(">")) quote += lines[i++].trim().removePrefix(">").trim()
                    out += MdBlock.Quote(quote.joinToString(" "))
                    continue
                }
                line.startsWith("|") && i + 1 < lines.size && tableDivider.matches(lines[i + 1].trim()) -> {
                    flush()
                    val rows = mutableListOf(cells(line))
                    i += 2
                    while (i < lines.size && lines[i].trim().startsWith("|")) rows += cells(lines[i++].trim())
                    out += MdBlock.Table(rows)
                    continue
                }
                bullet.matches(raw) -> {
                    flush()
                    val m = bullet.find(raw)!!
                    val marker = m.groupValues[2].let { if (it[0].isDigit()) it.dropLast(1) + "." else "•" }
                    out += MdBlock.Item(marker, m.groupValues[3], m.groupValues[1].replace("\t", "  ").length / 2)
                }
                else -> para += line
            }
            i++
        }
        flush()
        return out
    }

    private fun cells(row: String) = row.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

    /** An image path from a Markdown file, relative to the folder it sits in; null for the web (results stay local). */
    fun localImage(folder: String, src: String): String? {
        if (src.contains("://") || src.startsWith("data:")) return null
        val path = java.net.URLDecoder.decode(src.replace("+", "%2B"), "UTF-8").removePrefix("./")
        if (path.startsWith("/")) return null
        val parts = FileSandbox.join(folder, path).split("/").fold(mutableListOf<String>()) { acc, p ->
            when (p) { "", "." -> {}; ".." -> if (acc.isEmpty()) return null else acc.removeAt(acc.lastIndex); else -> acc += p }
            acc
        }
        return parts.joinToString("/")
    }
}
