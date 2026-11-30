// Ed25519 signature check (RFC 8032 §5.1.7), verify only: the firmware manifest is signed with it (Firmware.kt).
// Android has Ed25519 only from API 33 and the oss build runs on 23, so it is done here with BigInteger; one check
// takes a few milliseconds, which is plenty for one manifest.
package ai.manina.agent.board

import java.math.BigInteger
import java.security.MessageDigest

object Ed25519 {
    private val TWO = BigInteger.valueOf(2) // BigInteger.TWO is API 33
    private val P = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
    private val L = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
    private val D = BigInteger.valueOf(-121665).mod(P) * BigInteger.valueOf(121666).modInverse(P) % P
    private val SQRT_M1 = TWO.modPow((P - BigInteger.ONE) shr 2, P)

    /** A point in extended coordinates: x = X/Z, y = Y/Z, x*y = T/Z. */
    private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val ZERO_POINT = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    private val BASE: Point = run {
        val y = BigInteger.valueOf(4) * BigInteger.valueOf(5).modInverse(P) % P
        val x = recoverX(y, 0)!!
        Point(x, y, BigInteger.ONE, x * y % P)
    }

    /** True when [sig] (64 bytes) is [publicKey]'s (32 bytes) signature of [message]. */
    fun verify(publicKey: ByteArray, message: ByteArray, sig: ByteArray): Boolean {
        if (publicKey.size != 32 || sig.size != 64) return false
        val a = decode(publicKey) ?: return false
        val rBytes = sig.copyOfRange(0, 32)
        val r = decode(rBytes) ?: return false
        val s = littleEndian(sig.copyOfRange(32, 64))
        if (s >= L) return false
        val h = MessageDigest.getInstance("SHA-512").run { update(rBytes); update(publicKey); update(message); digest() }
        val k = littleEndian(h) % L
        return same(times(BASE, s), add(r, times(a, k)))
    }

    private fun littleEndian(b: ByteArray) = BigInteger(1, b.reversedArray())

    private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
        if (y >= P) return null
        val y2 = y * y % P
        val x2 = (y2 - BigInteger.ONE) * (D * y2 + BigInteger.ONE).modInverse(P) % P
        if (x2.signum() == 0) return if (sign == 0) BigInteger.ZERO else null
        var x = x2.modPow((P + BigInteger.valueOf(3)) shr 3, P)
        if ((x * x - x2).mod(P).signum() != 0) x = x * SQRT_M1 % P
        if ((x * x - x2).mod(P).signum() != 0) return null
        if (x.testBit(0) != (sign == 1)) x = P - x
        return x
    }

    private fun decode(b: ByteArray): Point? {
        val v = littleEndian(b)
        val y = v.clearBit(255)
        val x = recoverX(y, if (v.testBit(255)) 1 else 0) ?: return null
        return Point(x, y, BigInteger.ONE, x * y % P)
    }

    private fun add(a: Point, b: Point): Point {
        val aa = (a.y - a.x) * (b.y - b.x) % P
        val bb = (a.y + a.x) * (b.y + b.x) % P
        val c = a.t * TWO * D * b.t % P
        val d = a.z * TWO * b.z % P
        val e = bb - aa
        val f = d - c
        val g = d + c
        val h = bb + aa
        return Point(e * f % P, g * h % P, f * g % P, e * h % P)
    }

    private fun times(p: Point, n: BigInteger): Point {
        var q = ZERO_POINT
        for (i in n.bitLength() - 1 downTo 0) {
            q = add(q, q)
            if (n.testBit(i)) q = add(q, p)
        }
        return q
    }

    private fun same(a: Point, b: Point) =
        (a.x * b.z - b.x * a.z).mod(P).signum() == 0 && (a.y * b.z - b.y * a.z).mod(P).signum() == 0
}
