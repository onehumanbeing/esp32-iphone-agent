package ai.manina.agent

import ai.manina.agent.api.ApiError
import ai.manina.agent.api.Credentials
import ai.manina.agent.api.Env
import ai.manina.agent.api.InstallSource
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
        assertFalse(cb.maninaSession)
    }

    @Test fun maninaSessionCallback() {
        val body = "state=abc&session_token=s.1%2B2&token_kind=manina&email=a%40b.co"
        val cb = LoginServer.parseCallback("POST", "/callback", body, "abc")!!
        assertTrue(cb.maninaSession)
        assertEquals("s.1+2", cb.refreshToken)
        assertEquals("", cb.apiKey)
        assertEquals("a@b.co", cb.email)
        assertNull(LoginServer.parseCallback("POST", "/callback", "state=abc&token_kind=manina&email=a", "abc"))
        assertNull(LoginServer.parseCallback("POST", "/callback", "state=abc&token_kind=manina&refresh_token=r", "abc"))
    }

    @Test fun loginUrl() {
        val server = LoginServer()
        try {
            val url = server.url(Env.LIVE, "apk")
            assertTrue(url, url.startsWith("https://manina.ai/cli/login?port=${server.port}&state=${server.state}&"))
            assertTrue(url, url.endsWith("&kinds=firebase,manina&from=android-app&install=apk"))
            assertTrue(server.url(Env.LIVE, "apk", zh = true).startsWith("https://manina.ai/zh/cli/login?port=${server.port}&"))
            assertTrue(server.isOpen)
        } finally {
            server.close()
        }
        assertFalse(server.isOpen)
    }

    @Test fun installChannel() {
        assertEquals("play", InstallSource.channel("com.android.vending"))
        assertEquals("apk", InstallSource.channel("com.google.android.packageinstaller"))
        assertEquals("apk", InstallSource.channel("com.miui.packageinstaller"))
        assertEquals("unknown", InstallSource.channel(null))
        assertEquals("unknown", InstallSource.channel(""))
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
