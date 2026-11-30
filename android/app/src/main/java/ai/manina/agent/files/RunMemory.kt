// What a run may write into MEMORY.md (ios/IPhoneAgent/Agent/AgentLoop+Memory.swift, `remember` / `learn`):
// `remember` keeps only the person's own words (most of the line must be in what they wrote), as a preference, at once;
// `learn` lessons ("App: fact") are kept only when the run ends with done. MemoryStore drops sensitive and repeated
// lines. Only the person's own model can ask for either: Manina's /act has no such ops.
package ai.manina.agent.files

class RunMemory(private val store: MemoryStore, private val words: String) {
    private val learned = mutableListOf<String>()

    /** The reason the run's step shows. */
    fun remember(text: String): String =
        if (saidByUser(text, words) && store.add(text, MemoryEntry.Kind.Preference) != null) "remembered"
        else "not remembered: only what the user said, nothing sensitive"

    fun learn(text: String): String {
        if (text.isNotBlank()) learned += text.trim()
        return "kept if the task ends with done"
    }

    /** At the run's end: a done run keeps its lessons, as app notes under the app's name when they start with "App:". */
    fun keepLessons(done: Boolean) {
        if (done) for (text in learned) {
            val parts = text.split(":", limit = 2)
            val topic = if (parts.size == 2 && parts[0].length <= 30) parts[0] else ""
            store.add(text, MemoryEntry.Kind.App, topic)
        }
        learned.clear()
    }

    companion object {
        /** At least 60% of the line's character pairs are in what the person wrote. */
        fun saidByUser(text: String, words: String): Boolean {
            val t = MemoryStore.bigrams(text)
            if (t.isEmpty()) return false
            return t.intersect(MemoryStore.bigrams(words)).size.toDouble() / t.size >= 0.6
        }
    }
}
