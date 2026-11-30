package ai.manina.agent

import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Credentials
import ai.manina.agent.api.Env
import ai.manina.agent.api.LoginServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiTest {
    @Test fun callback() {
        val body = "state=abc&refresh_token=r%2B1&api_key=AIza&email=a%40b.co"
        val cb = LoginServer.parseCallback("POST", "/callback", body, "abc")!!
        assertEquals("r+1", cb.refreshToken)
        assertEquals("a@b.co", cb.email)
        assertEquals("AIza", cb.apiKey)
        assertNull(LoginServer.parseCallback("POST", "/callback", body, "other"))
        assertNull(LoginServer.parseCallback("GET", "/callback", body, "abc"))
        assertNull(LoginServer.parseCallback("POST", "/x", body, "abc"))
        assertNull(LoginServer.parseCallback("POST", "/callback", "state=abc", "abc"))
    }

    @Test fun request() {
        val raw = "POST /callback HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 7\r\n\r\nstate=1"
        assertEquals(Triple("POST", "/callback", "state=1"), LoginServer.readRequest(raw.byteInputStream()))
    }

    @Test fun errors() {
        assertEquals("signin", ApiError.from(401, "").kind)
        assertEquals("signin", ApiError.from(410, """{"error":{"code":"account_deleted"}}""").kind)
        assertEquals("topup", ApiError.from(402, """{"error":{"code":"insufficient_balance"}}""").kind)
        assertEquals("limit", ApiError.from(429, """{"error":{"code":"planner_daily_limit"}}""").kind)
        assertEquals("soon", ApiError.from(404, "").kind)
        assertEquals("input", ApiError.from(400, """{"error":{"code":"invalid_request"}}""").kind)
        assertEquals("content", ApiError.from(400, """{"error":{"code":"content_filtered"}}""").kind)
        assertEquals("unavailable", ApiError.from(503, """{"error":{"code":"model_unavailable"}}""").kind)
    }

    @Test fun keysAndEnv() {
        assertTrue(Credentials.isKey("hsk_live_" + "a".repeat(43)))
        assertFalse(Credentials.isKey("hsk_live_short"))
        assertFalse(Credentials.isKey("sk-" + "a".repeat(43)))
        assertEquals(Env.LIVE, Env.named("sandbox", debug = false))
        assertEquals(Env.SANDBOX, Env.named("sandbox", debug = true))
    }
}
