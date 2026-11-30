package ai.manina.agent.share

import ai.manina.agent.share.ScreenProto.hex
import ai.manina.agent.share.ScreenProto.unhex
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.SecureRandom

class ScreenProtoTest {
    /** The CLI's half (cli/internal/proto/screen.go ScreenHello), enough to drive the phone's end in tests. */
    private class Cli(val input: InputStream, val out: OutputStream, s: ByteArray, wrongKey: Boolean = false) {
        val send: ScreenProto.Aead
        val recv: ScreenProto.Aead
        var ctrSend = 0
        var ctrRecv = 0

        init {
            val c = ByteArray(16).also { SecureRandom().nextBytes(it) }
            ScreenProto.writeRecord(out, byteArrayOf(ScreenProto.HELLO) + c)
            val w = ScreenProto.readFrame(input)
            assertEquals(ScreenProto.WELCOME, w[0])
            val a = w.copyOfRange(1, 17)
            assertTrue("the phone proves it holds S", ScreenProto.same(ScreenProto.welcomeMac(s, c, a), w.copyOfRange(17, 33)) || wrongKey)
            val (c2a, a2c) = ScreenProto.sessionKeys(if (wrongKey) ByteArray(16) else s, c, a)
            send = ScreenProto.Aead(c2a); recv = ScreenProto.Aead(a2c)
            message('h', "{\"cli\":\"test\"}".toByteArray())
        }

        fun message(kind: Char, body: ByteArray = ByteArray(0)) {
            ctrSend++
            ScreenProto.writeRecord(out, send.seal(ScreenProto.STREAM_CLI, ctrSend, byteArrayOf(kind.code.toByte()) + body))
        }

        fun next(): Pair<Char, ByteArray> {
            val (ctr, plain) = recv.open(ScreenProto.STREAM_PHONE, ScreenProto.readFrame(input))
            assertEquals(ctrRecv + 1, ctr)
            ctrRecv = ctr
            return plain[0].toInt().toChar() to plain.copyOfRange(1, plain.size)
        }
    }

    @Test fun vectorsMatchTheCli() {
        val v = JSONObject(File("../../cli/testdata/screen_vectors.json").readText())
        val s = unhex(v.getString("S")); val c = unhex(v.getString("CNonce")); val a = unhex(v.getString("ANonce"))
        assertEquals(v.getString("WelcomeMAC"), hex(ScreenProto.welcomeMac(s, c, a)))
        val (c2a, a2c) = ScreenProto.sessionKeys(s, c, a)
        assertEquals(v.getString("C2A"), hex(c2a))
        assertEquals(v.getString("A2C"), hex(a2c))
        val plain = unhex(v.getString("Plain"))
        assertEquals(v.getString("SealedP1"), hex(ScreenProto.Aead(a2c).seal(ScreenProto.STREAM_PHONE, 1, plain)))
        val (ctr, opened) = ScreenProto.Aead(c2a).open(ScreenProto.STREAM_CLI, unhex(v.getString("SealedC1")))
        assertEquals(1, ctr)
        assertArrayEquals(plain, opened)
    }

    @Test fun offerLine() {
        val key = ByteArray(16) { it.toByte() }
        assertEquals("manina-screen/1 192.168.1.23:40123 000102030405060708090a0b0c0d0e0f",
            ScreenProto.offerLine(listOf("192.168.1.23:40123"), key))
        val many = (1..9).map { "192.168.100.$it:40123" }
        val line = ScreenProto.offerLine(many, key)
        assertTrue(line.length <= 110 && line.contains("192.168.100.1:40123"))
    }

    @Test fun tamperedFrameIsRefused() {
        val k = ByteArray(16) { 3 }
        val f = ScreenProto.Aead(k).seal(ScreenProto.STREAM_PHONE, 1, "hello".toByteArray())
        f[7] = (f[7].toInt() xor 1).toByte()
        try { ScreenProto.Aead(k).open(ScreenProto.STREAM_PHONE, f); fail("tampered frame opened") } catch (e: ShareAuthError) {}
        val g = ScreenProto.Aead(k).seal(ScreenProto.STREAM_PHONE, 1, "hello".toByteArray())
        try { ScreenProto.Aead(k).open(ScreenProto.STREAM_CLI, g); fail("other stream opened") } catch (e: ShareAuthError) {}
    }

    private class Frames : FrameSource {
        @Volatile override var count = 1L
        override fun jpeg() = byteArrayOf(0xff.toByte(), 0xd8.toByte(), count.toByte()) to 1
    }

    @Test fun serverSendsStatusFramesAndTicks() {
        val key = ScreenProto.newKey()
        val frames = Frames()
        val clients = mutableListOf<Boolean>()
        val server = ShareServer(key, frames, status = { "{\"w\":1080,\"h\":2400,\"rot\":0,\"pointer\":\"abs\"}" }, onClient = { synchronized(clients) { clients += it } })
        server.start()
        Socket("127.0.0.1", server.port).use { s ->
            s.soTimeout = 3000
            val cli = Cli(BufferedInputStream(s.getInputStream()), s.getOutputStream(), key)
            val (k1, status) = cli.next()
            assertEquals('s', k1)
            assertTrue(String(status).contains("\"pointer\":\"abs\""))
            val (k2, frame) = cli.next()
            assertEquals('v', k2)
            assertEquals(1, frame[8].toInt()) // rotation
            assertEquals(1, frame[11].toInt()) // the first frame
            assertEquals('n', cli.next().first) // nothing new: a tick
            frames.count = 2
            var k: Pair<Char, ByteArray>
            do { k = cli.next() } while (k.first == 'n')
            assertEquals('v', k.first)
            assertEquals(2, k.second[11].toInt())
            cli.message('p')
            server.stop("busy: the Manina app is running a task on the phone")
            do { k = cli.next() } while (k.first != 'e')
            assertTrue(String(k.second).startsWith("busy"))
        }
        Thread.sleep(200)
        assertEquals(listOf(true, false), synchronized(clients) { clients.toList() })
    }

    @Test fun clientWithoutTheKeyGetsNothing() {
        val key = ScreenProto.newKey()
        val server = ShareServer(key, Frames(), status = { "{}" })
        server.start()
        Socket("127.0.0.1", server.port).use { s ->
            s.soTimeout = 3000
            val input = BufferedInputStream(s.getInputStream())
            Cli(input, s.getOutputStream(), key, wrongKey = true)
            // the phone checks the hello, fails, and closes without sending a single frame
            assertEquals(-1, input.read())
        }
        server.stop("stopped")
    }
}
