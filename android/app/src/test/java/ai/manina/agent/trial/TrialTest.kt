package ai.manina.agent.trial

import ai.manina.agent.model.useGateway
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TrialTest {
    private val bytes = ByteArray(32) { (it * 7 + 250).toByte() } // has bytes that encode to + / in standard base64

    @Test fun keyIdIsStandardBase64Of32Bytes() {
        val k = TrialWire.keyId(bytes)
        assertEquals(44, k.length)
        assertTrue(k.endsWith("="))
        assertEquals(bytes.toList(), B64.decode(k)!!.toList())
    }

    @Test fun candidateIsUnpaddedBase64Url() {
        val c = TrialWire.candidate(bytes)
        assertEquals(43, c.length)
        assertFalse(c.any { it == '+' || it == '/' || it == '=' })
    }

    @Test fun nonceReencodesTheChallenge() {
        val challenge = B64.encode(bytes, url = false)
        assertTrue(challenge.contains('+') || challenge.contains('/'))
        val nonce = TrialWire.nonce(challenge)!!
        assertEquals(43, nonce.length)
        assertEquals(challenge.replace('+', '-').replace('/', '_').trimEnd('='), nonce)
        assertNull(TrialWire.nonce("not base64!"))
        assertNull(TrialWire.nonce(B64.encode(ByteArray(16), url = false))) // not 32 bytes
    }

    @Test fun base64MatchesKnownVectors() {
        assertEquals("Zm9vYmFy", B64.encode("foobar".toByteArray(), url = false))
        assertEquals("Zm9vYg==", B64.encode("foob".toByteArray(), url = false))
        assertEquals("Zm9vYg", B64.encode("foob".toByteArray(), url = true))
        assertEquals("foob", String(B64.decode("Zm9vYg==")!!))
        assertNull(B64.decode("Zm9vYg"))
    }

    @Test fun deviceModelHeader() {
        assertEquals("Google Pixel 8", TrialWire.deviceModel("Google", "Pixel 8"))
        assertEquals("samsung SM-S911B", TrialWire.deviceModel("samsung", "SM-S911B"))
        assertEquals("Xiaomi Mi Note 10", TrialWire.deviceModel("Xiaomi", "Xiaomi Mi Note 10")) // no doubled maker
        assertEquals("HUAWEI P40", TrialWire.deviceModel("HUAWEI", "P40 华为"))
        assertEquals(40, TrialWire.deviceModel("Maker", "M".repeat(80))!!.length)
        assertNull(TrialWire.deviceModel("", "华为"))
        val pattern = Regex("[A-Za-z0-9 ._()+-]{1,40}")
        listOf("OnePlus" to "  CPH2449 ", "a" to "b/c#d").forEach { (m, d) ->
            val v = TrialWire.deviceModel(m, d)!!
            assertTrue(v, pattern.matches(v) && v.trim() == v)
        }
    }

    @Test fun refusalMapping() {
        fun busy(r: String) = """{"status":"busy","reason":"$r"}"""
        assertEquals(TrialWire.EnrollAnswer.Off, TrialWire.enrollAnswer(503, busy("enrollment_off")))
        assertEquals(TrialWire.EnrollAnswer.IntegrityLater, TrialWire.enrollAnswer(503, busy("integrity_unavailable")))
        assertEquals(TrialWire.EnrollAnswer.Refused, TrialWire.enrollAnswer(401, """{"error":"unauthorized"}"""))
        assertEquals(TrialWire.EnrollAnswer.Busy, TrialWire.enrollAnswer(503, busy("enroll_rate")))
        assertEquals(TrialWire.EnrollAnswer.Ok, TrialWire.enrollAnswer(200, "{}"))

        assertEquals(TrialWire.PLATFORM_OFF, TrialWire.finalRefusal(503, busy("platform_off"))!!.code)
        assertEquals(TrialWire.USED_UP, TrialWire.finalRefusal(503, busy("quota"))!!.code)
        assertEquals(TrialWire.USED_UP_TODAY, TrialWire.finalRefusal(503, busy("rate_limit_day"))!!.code)
        assertEquals(TrialWire.TIME_UP, TrialWire.finalRefusal(503, busy("lease_time_exhausted"))!!.code)
        assertEquals(TrialWire.INTERRUPTED, TrialWire.finalRefusal(503, busy("lease_interrupted"))!!.code)
        assertEquals(TrialWire.RUN_ENDED, TrialWire.finalRefusal(503, busy("admin_paused"))!!.code)
        assertEquals(TrialWire.RUN_ENDED, TrialWire.finalRefusal(401, "")!!.code)
        assertNull(TrialWire.finalRefusal(503, busy("call_in_progress")))
        assertNull(TrialWire.finalRefusal(502, "bad gateway"))
        assertEquals(TrialWire.BUSY, TrialWire.refusal(502, "bad gateway").code)
        assertEquals(TrialWire.COOLDOWN, TrialWire.refusal(503, """{"status":"waiting","reason":"cooldown"}""").code)
        assertEquals(TrialWire.KIND, TrialWire.refusal(503, busy("x")).kind)
    }

    @Test fun runEndBody() {
        val j = TrialWire.runEnd("stopped", 12, "0.1.0-debug")
        assertEquals("user_stop", j.getString("reason"))
        assertEquals("stopped", j.getString("outcome"))
        assertEquals("0.1.0", j.getString("app_version"))
        assertEquals("other", TrialWire.runEnd(null, 0, "x").getString("reason"))
        assertEquals("blind_mirroring", TrialWire.runEnd("secure", 3, "x").getString("reason"))
        assertEquals("secure", TrialWire.runEnd("secure", 3, "x").getString("error"))
        assertEquals("capture_stopped", TrialWire.runEnd("capture", 5, "x").getString("error"))
        assertFalse(TrialWire.runEnd("done", 5, "x").has("error"))
        assertFalse(TrialWire.runEnd(null, 0, "x").has("app_version"))
    }

    @Test fun restartEndBody() {
        val j = TrialWire.restartEnd("user_quit", 7, "0.3.16")
        assertEquals("app_restart", j.getString("reason"))
        assertEquals("running", j.getString("stage"))
        assertEquals("failed", j.getString("outcome"))
        assertEquals("user_quit", j.getString("error"))
        assertEquals(7, j.getInt("steps"))
        assertFalse(TrialWire.restartEnd(null, 0, "x").has("error"))
        // every word fits the gateway's new-word rule, so it is kept rather than read as "other"
        val word = Regex("[a-z][a-z0-9_]{0,23}")
        for (reason in 0..16) TrialWire.exitKind(reason)?.let { assertTrue(it, word.matches(it)) }
    }

    @Test fun typingHelpStop() {
        val hint = TrialWire.runEnd("needs", 3, "x", ai.manina.agent.run.RunLoop.KEYBOARD_HINT)
        assertEquals("help_stop", hint.getString("reason"))
        assertEquals("typing", hint.getString("error"))
        assertEquals("typing", TrialWire.runEnd("needs", 3, "x", ai.manina.agent.run.RunLoop.TYPE_MANUAL).getString("error"))
        assertEquals("open", TrialWire.runEnd("needs", 3, "x", "open the app").getString("error"))
        assertEquals("typing", TrialWire.runEnd("needs", 3, "x", ai.manina.agent.run.BackToModel.NOT_TYPED).getString("error"))
        assertFalse(TrialWire.runEnd("done", 3, "x", ai.manina.agent.run.RunLoop.TYPE_MANUAL).has("error"))
    }

    @Test fun exitKinds() {
        assertEquals("user_quit", TrialWire.exitKind(10))
        assertEquals("crash", TrialWire.exitKind(4))
        assertEquals("crash", TrialWire.exitKind(5))
        assertEquals("anr", TrialWire.exitKind(6))
        assertEquals("low_memory", TrialWire.exitKind(3))
        assertEquals("killed", TrialWire.exitKind(13))
        assertEquals("other", TrialWire.exitKind(12))
        assertNull(TrialWire.exitKind(null))
    }

    // ---- enrollment and the fallback choice

    private class Gateway(var challenge: List<Reply>, var register: List<Reply>, var status: Int = 401) : Http {
        val calls = mutableListOf<String>()
        val headers = mutableListOf<Map<String, String>>()
        val bodies = mutableListOf<JSONObject>()
        var registerDrops = 0
        override suspend fun send(method: String, path: String, headers: Map<String, String>, body: String?): Reply {
            calls += path
            this.headers += headers
            body?.let { bodies += JSONObject(it) }
            return when (path) {
                "/trial/challenge" -> challenge.first().also { if (challenge.size > 1) challenge = challenge.drop(1) }
                "/trial/register" -> {
                    if (registerDrops > 0) { registerDrops--; throw IOException("dropped") }
                    val r = register.first().also { if (register.size > 1) register = register.drop(1) }
                    if (r.body == "ECHO") Reply(200, JSONObject().put("device_token", JSONObject(body!!).getString("device_token")).toString()) else r
                }
                "/trial/status" -> Reply(status, """{"status":"free"}""")
                else -> Reply(404, "")
            }
        }
    }

    private val challengeOk = Reply(200, JSONObject().put("challenge_id", "c1").put("challenge", B64.encode(ByteArray(32) { 1 }, url = false)).toString())
    private fun busy(r: String) = Reply(503, """{"status":"busy","reason":"$r"}""")

    private class Clock(var t: Long = 1_000_000L)

    private fun enroller(g: Http, attestor: Attestor? = Attestor { "token-for-$it" }, store: MutableMap<String, String> = mutableMapOf(), clock: Clock = Clock()) =
        Enroller(g, attestor, Kv({ store[it] }, { k, v -> if (v == null) store.remove(k) else store[k] = v },
            { store["s:$it"] }, { k, v -> if (v == null) store.remove("s:$k") else store["s:$k"] = v }),
            "Google Pixel 8", random = { n -> ByteArray(n) { 9 } }, now = { clock.t })

    @Test fun enrollsWithTheChallengeAsNonce() = runTest {
        val g = Gateway(listOf(challengeOk), listOf(Reply(200, "ECHO")))
        val e = enroller(g).ensure()
        assertTrue(useGateway(e))
        val register = g.bodies.last()
        assertEquals("token-for-" + TrialWire.nonce(B64.encode(ByteArray(32) { 1 }, url = false)), register.getString("attestation"))
        assertEquals(TrialWire.keyId(ByteArray(32) { 9 }), register.getString("key_id"))
        assertEquals((e as Enrollment.Enrolled).token, register.getString("device_token"))
        val enrollHeaders = g.headers.filterIndexed { i, _ -> g.calls[i] != "/trial/status" }
        assertTrue(enrollHeaders.all { it["X-Device-Platform"] == "android" && it["X-Device-Model"] == "Google Pixel 8" })
    }

    @Test fun switchOffFallsBackAndWaitsAnHour() = runTest {
        val g = Gateway(listOf(busy("enrollment_off")), listOf(Reply(200, "ECHO")))
        val clock = Clock()
        val en = enroller(g, clock = clock)
        assertEquals(Enrollment.Off, en.ensure())
        assertFalse(useGateway(Enrollment.Off))
        assertEquals(listOf("/trial/challenge"), g.calls) // no Integrity call, no register
        clock.t += Enroller.OFF_RECHECK_MS - 1
        assertEquals(Enrollment.Off, en.ensure())
        assertEquals(1, g.calls.size)
        g.challenge = listOf(challengeOk)
        clock.t += 1
        assertTrue(en.ensure().usesGateway)
    }

    @Test fun integrityUnavailableKeepsTheProofAndRetriesLater() = runTest {
        var asked = 0
        val g = Gateway(listOf(challengeOk), listOf(busy("integrity_unavailable"), Reply(200, "ECHO")))
        val clock = Clock()
        val en = enroller(g, attestor = { asked++; "t" }, clock = clock)
        assertEquals(Enrollment.Later, en.ensure())
        assertEquals(Enrollment.Later, en.ensure()) // no tight loop: nothing sent before the gap
        assertEquals(2, g.calls.size)
        clock.t += Enroller.RETRY_GAP_MS
        assertTrue(en.ensure().usesGateway)
        assertEquals(1, asked) // the same proof, no new challenge
        assertEquals(1, g.calls.count { it == "/trial/challenge" })
    }

    @Test fun unauthorizedGetsOneFreshChallengeAndToken() = runTest {
        var asked = 0
        val g = Gateway(listOf(challengeOk), listOf(Reply(401, ""), Reply(200, "ECHO")))
        assertTrue(enroller(g, attestor = { asked++; "t$asked" }).ensure().usesGateway)
        assertEquals(2, asked)
        assertEquals(2, g.calls.count { it == "/trial/challenge" })

        val twice = Gateway(listOf(challengeOk), listOf(Reply(401, "")))
        assertEquals(Enrollment.Refused, enroller(twice).ensure())
        assertEquals(2, twice.calls.count { it == "/trial/register" })
    }

    @Test fun lostReplyIsRecoveredFromTheCandidate() = runTest {
        val g = Gateway(listOf(challengeOk), listOf(Reply(200, "ECHO")), status = 200)
        g.registerDrops = 1
        val e = enroller(g).ensure()
        assertTrue(e.usesGateway)
        assertEquals(1, g.calls.count { it == "/trial/register" })
    }

    @Test fun noPlayServicesKeepsThePlayground() = runTest {
        val g = Gateway(listOf(challengeOk), listOf(Reply(200, "ECHO")))
        assertEquals(Enrollment.Unsupported, enroller(g, attestor = null).ensure())
        assertTrue(g.calls.isEmpty())
        val noPlay = enroller(g, attestor = { throw AttestFailed(transient = false) })
        assertEquals(Enrollment.Unsupported, noPlay.ensure())
        assertEquals(Enrollment.Unsupported, noPlay.ensure())
        assertEquals(1, g.calls.size) // asked Google once per process
        assertEquals(Enrollment.Later, enroller(Gateway(listOf(challengeOk), emptyList()), attestor = { throw AttestFailed(transient = true) }).ensure())
    }

    @Test fun platformOffHoldsAnEnrolledInstallOff() = runTest {
        val store = mutableMapOf<String, String>()
        val clock = Clock()
        val en = enroller(Gateway(listOf(challengeOk), listOf(Reply(200, "ECHO"))), store = store, clock = clock)
        assertTrue(en.ensure().usesGateway)
        en.switchedOff()
        assertEquals(Enrollment.Off, en.ensure())
        clock.t += Enroller.OFF_RECHECK_MS
        assertTrue(en.ensure().usesGateway) // the token was kept
    }
}
