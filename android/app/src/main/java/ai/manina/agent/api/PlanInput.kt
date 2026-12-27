package ai.manina.agent.api

/** Native HTTP only. String.length counts UTF-16 units, including both halves of a supplementary character. */
internal object PlanInput {
    private const val LIMIT = 1000
    private val id = Regex("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

    private fun reject(code: String): Nothing = throw ApiError(0, "input", code)

    private fun valid(text: String) = text.toByteArray().toString(Charsets.UTF_8) == text

    fun goal(instructions: String, memory: String = "", context: String = ""): String {
        val base = instructions.trim { it.isWhitespace() || it == '\uFEFF' }
        if (base.isEmpty() || !valid(base)) reject("goal_invalid")
        if (base.length > LIMIT) reject("goal_too_long")
        // Keep complete sections, including their headers. Reserve room for the preceding turn first.
        fun fits(text: String, room: Int) = text.isNotBlank() && text.length + 2 <= room && valid(text)
        val room = LIMIT - base.length
        val previous = context.takeIf { fits(it, room) }
        val notes = memory.takeIf { fits(it, room - (previous?.let { s -> s.length + 2 } ?: 0)) }
        return listOfNotNull(base, notes, previous).joinToString("\n\n")
    }

    fun validate(text: String, image: String, runId: String, ask: Ask): String {
        val checked = goal(text)
        if (image.length !in 1..1_900_000 || !id.matches(runId) ||
            ask.kind !in setOf("plan", "replan", "open", "type", "check") ||
            (ask.platform.isNotEmpty() && ask.platform.trim().length !in 1..32) ||
            (ask.kind != "plan" && (ask.plan.length > 4000 || ask.history.length > 8000)) ||
            (ask.kind in setOf("open", "type") && ask.step.length > 1000)
        ) reject("plan_invalid")
        return checked
    }
}
