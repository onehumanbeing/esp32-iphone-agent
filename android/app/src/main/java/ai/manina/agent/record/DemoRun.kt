// A recording becomes a run (iOS DemoRecorder.writeRun, Henry 2026-11-12: "a recording must be a run"): listed in Runs,
// reviewed step by step (the unsure ones marked, detours marked wrong), and saved as an intent whose recorded steps
// are the reviewed ones with their screens (replayed first by run/Replay.kt).
package ai.manina.agent.record

import ai.manina.agent.data.DraftStep
import ai.manina.agent.data.IntentLearner
import ai.manina.agent.data.RecordedStep
import ai.manina.agent.data.RunReview
import ai.manina.agent.data.RunStore
import ai.manina.agent.data.SavedIntent
import ai.manina.agent.data.SavedRun
import ai.manina.agent.run.Replay
import ai.manina.agent.run.RunState
import ai.manina.agent.run.Step
import org.json.JSONObject
import java.io.File

object DemoRun {
    /** The op of a demonstrated step. */
    const val OP = "DEMO"

    fun isDemo(run: SavedRun) = run.steps.any { it.op == OP }

    /** A demonstrated step as a run's step number [n]: its words, value and spot; unsure ones under the review's bar. */
    fun step(n: Int, d: DemoStep): Step {
        val a = d.action
        val value = when (d.name) {
            "tap" -> a.optString("label")
            "swipe" -> a.optString("direction")
            "type" -> a.optString("text")
            "open" -> a.optString("app")
            "key" -> a.optString("combo")
            "ai" -> a.optString("goal")
            "read" -> a.optString("what")
            else -> ""
        }
        return Step(n, OP, Replay.words(a), value, confidence = if (d.sure) 1.0 else 0.0, action = d.name,
            x = if (a.has("x")) a.optInt("x") else null, y = if (a.has("y")) a.optInt("y") else null, changed = true)
    }

    /** A run's step back as a recorded step's action (iOS's format, 0-1000). */
    fun action(s: Step): JSONObject = when (s.action) {
        "tap" -> IntentLearner.action(s).apply { if (s.value.length >= 2 && !DemoAnalysis.clockLike(s.value)) put("label", s.value) }
        "swipe", "type", "open" -> IntentLearner.action(s)
        "key" -> JSONObject().put("action", "key").put("combo", s.value)
        "note" -> JSONObject().put("action", "note").put("text", s.text)
        "ai" -> JSONObject().put("action", "ai").put("goal", s.value)
        "read" -> JSONObject().put("action", "read").put("what", s.value)
        else -> JSONObject().put("action", s.action)
    }

    /** The draft written as run [id] in [runs]: one step per action, each with the keyframe it was done on. */
    fun write(runs: RunStore, id: String, draft: DemoDraft, frames: List<File>, startedAt: Long): SavedRun? {
        val steps = draft.steps.mapIndexed { i, d -> step(i + 1, d) }
        steps.forEachIndexed { i, s ->
            draft.steps[i].frame?.let(frames::getOrNull)?.takeIf { it.exists() }?.let { runs.frame(id, s.n, it.readBytes()) }
        }
        val state = RunState(id, draft.prompt.ifEmpty { draft.name }, status = "stopped", plan = steps.joinToString("\n") { "${it.n}. ${it.text}" },
            steps = steps, message = draft.name)
        runs.save(state, startedAt, noBoard = true)
        val run = runs.get(id) ?: return null
        if (draft.steps.any { it.detour }) RunReview.save(run, steps.mapIndexed { i, s ->
            val d = draft.steps[i]
            DraftStep(s, verdict = if (d.detour) false else null, uncertain = !d.sure)
        })
        return run
    }

    /**
     * The intent [base] with the reviewed steps (not marked wrong) as its recorded steps, their screens copied into
     * [folder] as sNN.jpg. Marked correct: trusted; unmarked: as sure as the recording was.
     */
    fun intent(base: SavedIntent, run: SavedRun, steps: List<DraftStep>, folder: File): SavedIntent {
        folder.mkdirs()
        // a wrong tap with its right spot marked is kept, at that spot (iOS recordedSteps)
        val kept = steps.filter { (it.verdict != false || it.fix != null) && it.step.action.isNotEmpty() }
        val recorded = kept.mapIndexed { i, d ->
            val name = d.frameFile(run).takeIf { it.exists() }?.let { f ->
                "s%02d.jpg".format(i + 1).also { runCatching { f.copyTo(File(folder, it), overwrite = true) } }
            }
            val fixed = d.fix?.takeIf { d.step.action == "tap" }
            val a = action(fixed?.let { (x, y) -> d.step.copy(x = x, y = y) } ?: d.step)
            RecordedStep(a.toString(), sure = fixed != null || d.verdict == true || !d.uncertain, frame = name)
        }
        return base.copy(name = base.name.ifEmpty { run.message }, recorded = recorded, refRun = run.id, icon = base.icon ?: "record.circle")
    }
}
