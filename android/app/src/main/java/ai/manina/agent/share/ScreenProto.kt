// The phone's half of the CLI's Android screen link (docs/cli-protocol.md, "Android screen"; the Go side is
// cli/internal/proto/screen.go, checked against the same vectors, cli/testdata/screen_vectors.json).
// A fresh 16-byte key S per sharing session reaches the CLI through the board (`heard manina-screen/1 …` over the
// bonded BLE link, read back by a paired CLI over its encrypted session); only who holds S finishes this handshake.
// Pure JVM: unit tested without a device.
package ai.manina.agent.share

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class ShareAuthError(message: String) : IOException(message)

object ScreenProto {
    const val OFFER_PREFIX = "manina-screen/1 "
    const val KEY_SIZE = 16
    const val HELLO: Byte = 0x21
    const val WELCOME: Byte = 0xA1.toByte()
    const val DATA: Byte = 0x10
    const val STREAM_CLI = 'C'.code.toByte()
    const val STREAM_PHONE = 'P'.code.toByte()
    /** Bounds one record against a garbage length (the Go side's MaxScreenRecord). */
    const val MAX_RECORD = 32 shl 20
    private const val NONCE = 16
    private const val MAC = 16
    private const val TAG_BITS = 96

    // Messages: CLI hello / ping; phone status / frame / tick / end.
    const val MSG_HELLO = 'h'
    const val MSG_PING = 'p'
    const val MSG_STATUS = 's'
    const val MSG_FRAME = 'v'
    const val MSG_TICK = 'n'
    const val MSG_END = 'e'

    private val random = SecureRandom()

    fun newKey(): ByteArray = ByteArray(KEY_SIZE).also { random.nextBytes(it) }

    /** `manina-screen/1 ip:port[,ip:port] <S hex>`; addresses are dropped from the end until it fits [maxLen]. */
    fun offerLine(addrs: List<String>, key: ByteArray, maxLen: Int = 110): String {
        var list = addrs
        while (true) {
            val line = OFFER_PREFIX + list.joinToString(",") + " " + hex(key)
            if (line.length <= maxLen || list.size <= 1) return line
            list = list.dropLast(1)
        }
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach { update(it) }; doFinal() }

    /** HKDF-SHA256 (RFC 5869) for 32 bytes. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val prk = hmac(salt, ikm)
        return hmac(prk, info, byteArrayOf(1))
    }

    fun welcomeMac(s: ByteArray, cNonce: ByteArray, aNonce: ByteArray): ByteArray =
        hmac(s, "screen-welcome".toByteArray(), cNonce, aNonce).copyOf(MAC)

    /** (CLI→phone, phone→CLI) AES-128 keys. */
    fun sessionKeys(s: ByteArray, cNonce: ByteArray, aNonce: ByteArray): Pair<ByteArray, ByteArray> {
        val okm = hkdf(s, cNonce + aNonce, "manina-screen-session-v1".toByteArray())
        return okm.copyOfRange(0, 16) to okm.copyOfRange(16, 32)
    }

    /** AES-128-GCM with a 12-byte tag; a DATA frame is [0x10][ctr u32 LE][ciphertext][tag], aad = the 5 header bytes. */
    class Aead(private val key: ByteArray) {
        private fun nonce(stream: Byte, ctr: Int) = ByteArray(12).also { it[0] = stream; le32(it, 8, ctr) }

        fun seal(stream: Byte, ctr: Int, plain: ByteArray): ByteArray {
            val hdr = ByteArray(5).also { it[0] = DATA; le32(it, 1, ctr) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce(stream, ctr)))
            c.updateAAD(hdr)
            return hdr + c.doFinal(plain)
        }

        /** The counter and plaintext; throws ShareAuthError on anything forged. */
        fun open(stream: Byte, frame: ByteArray): Pair<Int, ByteArray> {
            if (frame.size < 5 + 12 || frame[0] != DATA) throw ShareAuthError("not a data frame")
            val ctr = readLe32(frame, 1)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce(stream, ctr)))
            c.updateAAD(frame, 0, 5)
            val plain = try { c.doFinal(frame, 5, frame.size - 5) } catch (e: Exception) { throw ShareAuthError("frame does not authenticate") }
            return ctr to plain
        }
    }

    fun le32(b: ByteArray, at: Int, v: Int) { for (i in 0 until 4) b[at + i] = (v ushr (8 * i)).toByte() }
    fun readLe32(b: ByteArray, at: Int): Int = (0 until 4).sumOf { (b[at + it].toInt() and 0xff) shl (8 * it) }
    fun le64(v: Long) = ByteArray(8) { (v ushr (8 * it)).toByte() }

    /** Records: [u32 LE length][frame]; an empty one is a keepalive. */
    fun writeRecord(out: OutputStream, frame: ByteArray) {
        val h = ByteArray(4).also { le32(it, 0, frame.size) }
        out.write(h + frame)
        out.flush()
    }

    fun readRecord(input: InputStream): ByteArray {
        val d = DataInputStream(input)
        val h = ByteArray(4)
        d.readFully(h)
        val n = readLe32(h, 0)
        if (n < 0 || n > MAX_RECORD) throw IOException("record of $n bytes")
        return ByteArray(n).also { d.readFully(it) }
    }

    /** The next non-empty record. */
    fun readFrame(input: InputStream): ByteArray {
        while (true) { val f = readRecord(input); if (f.isNotEmpty()) return f }
    }

    /** A frame message's body: captured ms (phone clock), rotation, JPEG. */
    fun frameBody(capturedMs: Long, rotation: Int, jpeg: ByteArray) = le64(capturedMs) + byteArrayOf(rotation.toByte()) + jpeg

    /** Answers HELLO with WELCOME and returns the session once the CLI's hello authenticates (it proves S). */
    fun accept(input: InputStream, out: OutputStream, s: ByteArray): Pair<Session, ByteArray> {
        val f = readFrame(input)
        if (f[0] != HELLO || f.size != 1 + NONCE) throw ShareAuthError("bad HELLO")
        val cNonce = f.copyOfRange(1, f.size)
        val aNonce = ByteArray(NONCE).also { random.nextBytes(it) }
        writeRecord(out, byteArrayOf(WELCOME) + aNonce + welcomeMac(s, cNonce, aNonce))
        val (c2a, a2c) = sessionKeys(s, cNonce, aNonce)
        val session = Session(input, out, Aead(a2c), Aead(c2a))
        val (kind, hello) = session.recv()
        if (kind != MSG_HELLO) throw ShareAuthError("no hello first")
        return session to hello
    }

    /** One authenticated link, the phone's end: sends on stream P, receives on C, counters exactly +1. */
    class Session(private val input: InputStream, private val out: OutputStream, private val send: Aead, private val recv: Aead) {
        private var ctrSend = 0
        private var ctrRecv = 0

        @Synchronized fun send(kind: Char, body: ByteArray = ByteArray(0)) {
            ctrSend++
            writeRecord(out, send.seal(STREAM_PHONE, ctrSend, byteArrayOf(kind.code.toByte()) + body))
        }

        fun recv(): Pair<Char, ByteArray> {
            val f = try { readFrame(input) } catch (e: EOFException) { throw IOException("the computer closed the link") }
            val (ctr, plain) = recv.open(STREAM_CLI, f)
            if (ctr != ctrRecv + 1 || plain.isEmpty()) throw ShareAuthError("out of order")
            ctrRecv = ctr
            return (plain[0].toInt() and 0xff).toChar() to plain.copyOfRange(1, plain.size)
        }
    }

    /** Constant-time compare (tests and the CLI's side of the handshake in tests). */
    fun same(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)
}
