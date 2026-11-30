// Debug builds keep each step's frame and the result for the harness (android/harness/pull.sh):
// <external files>/traces/<run id 8>/NN.jpg + result.json. Release builds pass a null root and keep nothing.
package ai.manina.agent.service

import ai.manina.agent.run.RunState
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Tracer(private val root: File?) {
    private var dir: File? = null

    fun begin(runId: String) {
        dir = root?.let { File(it, runId.take(8)).apply { mkdirs() } }
    }

    fun frame(n: Int, jpeg: ByteArray) {
        val d = dir ?: return
        runCatching { File(d, "%02d.jpg".format(n)).writeBytes(jpeg) }
    }

    fun result(s: RunState) {
        val d = dir ?: return
        val steps = JSONArray()
        s.steps.forEach {
            steps.put(JSONObject().put("n", it.n).put("op", it.op).put("text", it.text).put("value", it.value).put("confidence", it.confidence))
        }
        val j = JSONObject().put("id", s.id).put("goal", s.goal).put("status", s.status).put("message", s.message)
            .put("error", s.error?.kind).put("plan", s.plan).put("steps", steps)
        runCatching { File(d, "result.json").writeText(j.toString(2)) }
    }
}
