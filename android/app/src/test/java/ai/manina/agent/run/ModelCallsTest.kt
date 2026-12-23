package ai.manina.agent.run

import ai.manina.agent.data.RunStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCallsTest {
    @Test fun aCallIsItsRouteIdAndUtcTime() {
        val route = ModelCalls.route(java.net.URL("https://api.example.com/api/playground/act?key=secret"), "act")
        assertEquals("api.example.com/api/playground/act act", route) // never the query
        assertEquals("api.example.com/api/playground/act act request 0f0e at 2026-12-24T01:02:03.004Z",
            ModelCalls.line(route, "0f0e", 1798074123004L))
        assertTrue(ModelCalls.newId().matches(Regex("[0-9a-f-]{36}")))
    }

    @Test fun theStepKeepsItsCalls() {
        val g = RequestGuard(NoPhone)
        g.called("a"); g.called("b")
        assertEquals(listOf("a", "b"), g.take())
        assertEquals(emptyList<String>(), g.take())
        val st = Step(3, "TAP", "x", calls = listOf("host/v1/chat/completions request 1 at 2026-12-24T00:00:00.000Z"))
        assertEquals(st.calls, RunStore.stepFrom(RunStore.stepJson(st)).calls)
    }

    private object NoPhone : Phone {
        override suspend fun shot() = throw IllegalStateException()
        override suspend fun tap(s: ai.manina.agent.capture.Shot, x: Double, y: Double, what: String) {}
        override suspend fun swipe(s: ai.manina.agent.capture.Shot, direction: String) {}
        override suspend fun back() {}
        override suspend fun home() {}
        override suspend fun type(text: String) {}
        override suspend fun open(app: String) = true
        override fun isInstalled(app: String) = false
        override suspend fun reset() {}
    }
}
