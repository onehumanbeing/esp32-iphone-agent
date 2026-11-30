// Board firmware releases (iOS Board/Firmware.swift): a signed firmware.json next to the image on manina.ai
// (hardware/tools/fw_release.py), checked with the project's Ed25519 key, and the push to the board over its Wi-Fi
// (TCP 7300, hardware/hid_bridge/ota.h). The Android board (flash.sh --android) takes only its own channel, "android":
// manina.ai/firmware/android/firmware.json, signed with `target=android`, an image marked ESPA:android.
package ai.manina.agent.board

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** "0.2.9" as numbers; a plain n (boards from before semver) reads as 0.0.n (iOS FirmwareVersion). */
data class FirmwareVersion(val parts: List<Int>) : Comparable<FirmwareVersion> {
    override fun compareTo(other: FirmwareVersion): Int {
        for (i in 0 until 3) parts[i].compareTo(other.parts[i]).let { if (it != 0) return it }
        return 0
    }

    override fun toString() = "v" + parts.joinToString(".")

    companion object {
        fun of(text: String?): FirmwareVersion? {
            val p = text?.trim()?.trimStart('v', 'V')?.substringBefore('-')?.split('.')?.map { it.toIntOrNull() } ?: return null
            if (p.size !in 1..3 || p.any { it == null }) return null
            val n = p.filterNotNull()
            return FirmwareVersion(if (n.size == 1 && !text.contains('.')) listOf(0, 0, n[0]) else n + List(3 - n.size) { 0 })
        }
    }
}

data class FirmwareRelease(
    val version: String, // signed as written
    val size: Int,
    val sha256: String,
    val md5: String,
    val url: String, // the image, relative to the manifest
    val sig: String?,
    val notes: String?,
    val minApp: String?, // the oldest app that may install it; unsigned: it can only hold an update back
    val target: String?, // the channel, signed with it; null: the USB board's
) {
    val ver get() = FirmwareVersion.of(version) ?: FirmwareVersion(listOf(0, 0, 0))
    val channel get() = target ?: Firmware.USB_TARGET
    val signed get() = ("esp32agent-firmware\nversion=$version\nsize=$size\nsha256=$sha256\nmd5=$md5" +
        (target?.let { "\ntarget=$it" } ?: "")).toByteArray()

    /** This app may install it: no `min_app`, or this app is that version or newer. */
    fun fits(app: String) = minApp?.let { FirmwareVersion.of(it) }?.let { m -> FirmwareVersion.of(app)?.let { it >= m } ?: true } ?: true

    companion object {
        fun parse(json: String): FirmwareRelease? = runCatching {
            val j = JSONObject(json)
            fun opt(k: String) = j.optString(k).ifEmpty { null }
            FirmwareRelease(j.getString("version"), j.getInt("size"), j.getString("sha256"), j.getString("md5"),
                j.getString("url"), opt("sig"), opt("notes"), opt("min_app"), opt("target"))
        }.getOrNull()
    }
}

object Firmware {
    const val USB_TARGET = "usb-8m"
    const val ANDROID_TARGET = "android"
    const val PORT = 7300

    /** manina.ai, else handsy.tech while the new domain isn't served everywhere (iOS Firmware.sources). */
    private val SOURCES = listOf("https://manina.ai/firmware/", "https://handsy.tech/firmware/")
    fun sources(target: String) = SOURCES.map { if (target == USB_TARGET) "${it}firmware.json" else "$it$target/firmware.json" }

    /** The project's Ed25519 public key (iOS Firmware.publicKey). */
    val PUBLIC_KEY: ByteArray = base64("DfqjOJal/fdCPhpWbNJv1q2OdszGMXxExGH1qTzmO8k=")!!

    class Failure(message: String) : Exception(message)
    /** Every source answered and none has a release for this channel (404): nothing published yet. */
    class NoRelease : Exception("no release")

    /** The channel this board takes, or null: only the Android build, on firmware that opens its update listener. */
    fun target(s: BoardStatus?): String? = if (s?.board == "android" && s.ota == 1) ANDROID_TARGET else null

    fun verify(r: FirmwareRelease, key: ByteArray = PUBLIC_KEY): Boolean {
        val sig = base64(r.sig ?: return false) ?: return false
        return Ed25519.verify(key, r.signed, sig)
    }

    /** A signed release for exactly this channel. */
    fun accept(json: String, target: String, key: ByteArray = PUBLIC_KEY): FirmwareRelease {
        val r = FirmwareRelease.parse(json) ?: throw Failure("not a firmware release")
        if (!verify(r, key)) throw Failure("the firmware release isn't signed by Manina")
        if (r.channel != target) throw Failure("a release for ${r.channel}, not $target")
        return r
    }

    /** Standard base64 (java.util.Base64 is API 26, android.util.Base64 is absent in unit tests); null if malformed. */
    fun base64(s: String): ByteArray? {
        val abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val t = s.trim().trimEnd('=')
        if (t.any { abc.indexOf(it) < 0 } || t.length % 4 == 1) return null
        val out = java.io.ByteArrayOutputStream()
        var acc = 0
        var bits = 0
        for (c in t) {
            acc = (acc shl 6) or abc.indexOf(c)
            bits += 6
            if (bits >= 8) { bits -= 8; out.write((acc shr bits) and 0xff) }
        }
        return out.toByteArray()
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun digest(alg: String, b: ByteArray) = hex(MessageDigest.getInstance(alg).digest(b))

    /** The image is the release's and an app image for the target's board (ota_image.h ota_app_for), before it goes out. */
    fun matches(image: ByteArray, r: FirmwareRelease): Boolean =
        image.size == r.size && digest("SHA-256", image) == r.sha256.lowercase() && digest("MD5", image) == r.md5.lowercase() &&
            fitsBoard(image, r.channel)

    fun fitsBoard(p: ByteArray, target: String): Boolean {
        if (p.size < 304 || p[0] != 0xe9.toByte() || (p[3].toInt() and 0xff) shr 4 != 3 || p[12] != 9.toByte() || p[13] != 0.toByte()) return false
        if (!(p[32] == 0x32.toByte() && p[33] == 0x54.toByte() && p[34] == 0xcd.toByte() && p[35] == 0xab.toByte())) return false
        val want = "ESPA:$target".toByteArray().copyOf(16)
        return p.copyOfRange(288, 304).contentEquals(want)
    }

    /** The newest signed release for [target] from the first source that answers. */
    fun latest(target: String, get: (String) -> Pair<Int, String> = ::httpGet): Pair<FirmwareRelease, String> {
        var last: Exception? = null
        var missing = 0
        for (url in sources(target)) {
            try {
                val (code, body) = get(url)
                if (code == 404) { missing++; continue }
                if (code != 200) throw Failure("HTTP $code")
                return accept(body, target) to url
            } catch (e: Exception) {
                last = e
            }
        }
        if (missing > 0 || last == null) throw NoRelease()
        throw last
    }

    /** The image, from the cache when it was downloaded before; always checked against the signed manifest. */
    fun image(r: FirmwareRelease, manifest: String, cacheDir: File): ByteArray {
        val cache = File(cacheDir, "firmware-${r.channel}-${r.version}.bin")
        if (cache.exists()) cache.readBytes().let { if (matches(it, r)) return it }
        val conn = URL(URL(manifest), r.url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        val data = try {
            if (conn.responseCode != 200) throw Failure("HTTP ${conn.responseCode}")
            conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
        if (!matches(data, r)) throw Failure("the downloaded firmware is damaged")
        runCatching { cache.writeBytes(data) }
        return data
    }

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 8_000
        conn.useCaches = false
        conn.setRequestProperty("User-Agent", "ESP32Agent")
        return try {
            val code = conn.responseCode
            code to if (code == 200) conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } else ""
        } finally { conn.disconnect() }
    }

    /** HMAC-SHA256(token, message), lower-case hex (docs/ble-protocol.md "LAN mode"; iOS LanAuth). */
    fun mac(token: String, message: String): String =
        hex(Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(token.toByteArray(), "HmacSHA256")); doFinal(message.toByteArray()) })

    /** The proven header (ota.cpp): the token never travels and the board checks the image's SHA-256 before it boots it. */
    fun header(image: ByteArray, token: String, nonce: String): String {
        val sha = digest("SHA-256", image)
        return "ota2 ${image.size} $sha ${mac(token, "ota $nonce ${image.size} $sha")}\n"
    }

    /** A step that failed before the board was reached: the phone isn't on the board's network. */
    class Unreachable : IOException("unreachable")

    /** Sends the image over Wi-Fi (blocking). Returns when the board has checked and installed it and is restarting.
     *  A cut connection leaves the running firmware as it was. */
    fun push(image: ByteArray, host: String, token: String, progress: (Double) -> Unit) {
        Socket().use { s ->
            try { s.connect(InetSocketAddress(host, PORT), 5_000) } catch (e: IOException) { throw Unreachable() }
            s.soTimeout = 15_000 // also bounds the board's flash erase before "ok"
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            fun line(): String {
                val b = StringBuilder()
                while (b.length < 200) {
                    val c = inp.read()
                    if (c < 0 || c == '\n'.code) break
                    b.append(c.toChar())
                }
                return b.toString()
            }
            fun refused(l: String): Nothing = throw Failure(if (l.startsWith("err ")) "the board refused the update: ${l.drop(4)}" else "the board stopped answering")
            out.write("chal\n".toByteArray())
            val chal = line()
            if (!chal.startsWith("chal ") || chal.length != 37) refused(chal)
            out.write(header(image, token, chal.drop(5)).toByteArray())
            line().let { if (it != "ok") refused(it) }
            var sent = 0
            while (sent < image.size) {
                val n = minOf(16 * 1024, image.size - sent)
                out.write(image, sent, n)
                sent += n
                progress(sent.toDouble() / image.size)
            }
            out.flush()
            line().let { if (it != "done") refused(it) }
        }
    }
}
