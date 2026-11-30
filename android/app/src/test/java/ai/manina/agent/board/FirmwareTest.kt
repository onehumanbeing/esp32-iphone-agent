package ai.manina.agent.board

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature

class FirmwareTest {
    /** manina.ai/firmware/firmware.json as published (USB channel, v0.2.6): signed with the production key. */
    private val published = """{"version":"0.2.6","size":1510208,
        "sha256":"8a9345e63f977b3b646976a7155da39a0409bd7b2eef994768e9cb37003aa4de","md5":"d199cf035dd4a3afdc9b71a5f346c354",
        "url":"v0.2.6/hid_bridge-0.2.6.bin",
        "sig":"I2KcXf2H7OE/JHXT4wnWJityXq0phmsv86veXpMsJm84ioJxV74zHloE2T0bIcieiIkhnnNU0NhZqigLj24gCg==",
        "notes":"Long text no longer resets the board; home Wi-Fi (LAN) mode with the LAN lock."}"""

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** A test key (the JDK's Ed25519) and an android-channel manifest signed with it. */
    private class TestKey {
        private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val raw: ByteArray = pair.public.encoded.takeLast(32).toByteArray() // X.509 prefix, then the 32-byte key
        fun sign(data: ByteArray): String = java.util.Base64.getEncoder().encodeToString(
            Signature.getInstance("Ed25519").run { initSign(pair.private); update(data); sign() })
        fun manifest(version: String = "0.3.0", target: String? = "android", minApp: String? = null): String {
            val unsigned = FirmwareRelease(version, 1524160, "ab".repeat(32), "cd".repeat(16), "hid_bridge-$version.bin",
                null, "notes", minApp, target)
            return JSONObject().apply {
                put("version", version); put("size", 1524160); put("sha256", unsigned.sha256); put("md5", unsigned.md5)
                put("url", unsigned.url); put("sig", sign(unsigned.signed)); put("notes", "notes")
                target?.let { put("target", it) }
                minApp?.let { put("min_app", it) }
            }.toString()
        }
    }

    @Test fun rfc8032Vector() {
        val pub = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val sig = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
        assertTrue(Ed25519.verify(pub, ByteArray(0), sig))
        assertFalse(Ed25519.verify(pub, byteArrayOf(0), sig))
        sig[63] = (sig[63] + 0x10).toByte() // s >= L or simply wrong
        assertFalse(Ed25519.verify(pub, ByteArray(0), sig))
    }

    @Test fun publishedReleaseVerifiesWithTheProductionKey() {
        val r = FirmwareRelease.parse(published)!!
        assertTrue(Firmware.verify(r))
        assertFalse(Firmware.verify(r.copy(version = "0.2.7")))
        assertFalse(Firmware.verify(r.copy(target = "android"))) // a USB release can't be moved to another channel
        assertEquals("usb-8m", r.channel)
        try { Firmware.accept(published, Firmware.ANDROID_TARGET); fail() } catch (e: Firmware.Failure) {}
    }

    @Test fun testKeySignsAndroidRelease() {
        val key = TestKey()
        val r = Firmware.accept(key.manifest(), "android", key.raw)
        assertEquals("android", r.channel)
        assertEquals(FirmwareVersion(listOf(0, 3, 0)), r.ver)
        assertFalse(Firmware.verify(r)) // not the production key
        assertFalse(Firmware.verify(r.copy(size = r.size + 1), key.raw))
        assertFalse(Firmware.verify(r.copy(target = null), key.raw))
        try { Firmware.accept(key.manifest(target = null), "android", key.raw); fail() } catch (e: Firmware.Failure) {}
        try { Firmware.accept(key.manifest(), "android", TestKey().raw); fail() } catch (e: Firmware.Failure) {}
    }

    @Test fun parse() {
        val key = TestKey()
        val r = FirmwareRelease.parse(key.manifest(minApp = "0.2.0"))!!
        assertEquals("0.3.0", r.version)
        assertEquals("hid_bridge-0.3.0.bin", r.url)
        assertEquals("0.2.0", r.minApp)
        assertFalse(r.fits("0.1.0"))
        assertTrue(r.fits("0.2.0") && r.fits("0.10.1"))
        assertTrue(r.copy(minApp = null).fits("0.1.0"))
        assertNull(FirmwareRelease.parse("""{"version":"1.0.0"}"""))
        assertNull(FirmwareRelease.parse("<!DOCTYPE html>"))
        assertEquals("ESPA", String(Firmware.base64("RVNQQQ==")!!))
        assertNull(Firmware.base64("not base64!"))
    }

    @Test fun versions() {
        assertTrue(FirmwareVersion.of("0.2.10")!! > FirmwareVersion.of("v0.2.9")!!)
        assertEquals(FirmwareVersion(listOf(0, 0, 3)), FirmwareVersion.of("3"))
        assertEquals(FirmwareVersion(listOf(0, 2, 0)), FirmwareVersion.of("0.2"))
        assertEquals(FirmwareVersion(listOf(0, 1, 0)), FirmwareVersion.of("0.1.0-debug"))
        assertNull(FirmwareVersion.of("x.y"))
        assertEquals("v0.2.9", FirmwareVersion.of("0.2.9").toString())
    }

    @Test fun channelChoice() {
        fun status(json: String) = BoardStatus.parse(json)
        assertEquals("android", Firmware.target(status("""{"fw":"0.3.0","hid":"ok","abs":1,"board":"android","ota":1}""")))
        assertNull(Firmware.target(status("""{"fw":"0.2.9","hid":"ok","abs":1}"""))) // today's --android build: USB once
        assertNull(Firmware.target(status("""{"fw":"0.2.9","board":"android"}"""))) // no update listener
        assertNull(Firmware.target(status("""{"fw":"0.2.9","board":"stopwatch","ota":1}""")))
        assertNull(Firmware.target(status("""{"fw":"0.2.9","usb":"mounted"}"""))) // the USB board's channel isn't ours
        assertNull(Firmware.target(null))
        assertEquals(listOf("https://manina.ai/firmware/android/firmware.json", "https://handsy.tech/firmware/android/firmware.json"),
            Firmware.sources("android"))
    }

    @Test fun latestFromSources() {
        val key = TestKey()
        // Production key here, so a test-signed body is refused: the fetch logic is what's tested.
        try { Firmware.latest("android") { 404 to "" }; fail() } catch (e: Firmware.NoRelease) {}
        try { Firmware.latest("android") { if (it.contains("manina")) 404 to "" else throw java.io.IOException("offline") }; fail() }
        catch (e: Firmware.NoRelease) {}
        try { Firmware.latest("android") { 200 to key.manifest() }; fail() } catch (e: Firmware.Failure) {}
        try { Firmware.latest("android") { 500 to "" }; fail() } catch (e: Firmware.Failure) {}
        val (r, url) = Firmware.latest("usb-8m") { if (it.contains("manina")) 503 to "" else 200 to published }
        assertEquals("0.2.6", r.version)
        assertEquals("https://handsy.tech/firmware/firmware.json", url)
    }

    @Test fun imageMarker() {
        val image = ByteArray(400)
        image[0] = 0xe9.toByte(); image[3] = 0x3f; image[12] = 9
        byteArrayOf(0x32, 0x54, 0xcd.toByte(), 0xab.toByte()).copyInto(image, 32)
        "ESPA:android".toByteArray().copyInto(image, 288)
        assertTrue(Firmware.fitsBoard(image, "android"))
        assertFalse(Firmware.fitsBoard(image, "usb-8m"))
        assertFalse(Firmware.fitsBoard(image.copyOf(300), "android"))
        "ESPA:ble-8m\u0000".toByteArray().copyInto(image, 288)
        assertFalse(Firmware.fitsBoard(image, "android"))
        "ESPA:android".toByteArray().copyInto(image, 288)
        image[3] = 0x4f // a 16 MiB image
        assertFalse(Firmware.fitsBoard(image, "android"))
    }

    @Test fun otaProof() {
        // hardware/tests/test_main.c (test_lan_lock) and docs/ble-protocol.md "LAN mode"
        assertEquals("37fa45d2f82c619a4cef6dd88ac0978791255d6ca3acad4f54acc49442b6e3a2",
            Firmware.mac("00112233445566778899aabbccddeeff",
                "ota 0f0e0d0c0b0a09080706050403020100 1234 ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
        val h = Firmware.header("abc".toByteArray(), "00112233445566778899aabbccddeeff", "0f0e0d0c0b0a09080706050403020100")
        assertTrue(h.startsWith("ota2 3 ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad ") && h.endsWith("\n"))
    }

    @Test fun boardNet() {
        val n = BoardNet.parse("""{"mode":"ap","ssid":"ESP32Agent-1A2B","pass":"abcdefabcdef","ip":"192.168.4.1","vtok":"00ff"}""")!!
        assertTrue(n.reachable)
        assertEquals("ESP32Agent-1A2B", n.ssid)
        assertFalse(BoardNet.parse("""{"mode":"sta","ip":"0.0.0.0","vtok":"00ff"}""")!!.reachable)
    }
}
