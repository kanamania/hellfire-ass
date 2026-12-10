package com.hellfire.ass.provision

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The web site's owner password hash, `scrypt:<salt b64>:<key b64>` (N=32768, r=8, p=1), made on the phone so the password never leaves it in clear. */
object PasswordHash {
    const val MIN_LENGTH = 12
    private const val N = 1 shl 15
    private const val R = 8

    fun hash(password: String, salt: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }): String {
        require(password.length >= MIN_LENGTH) { "The web password needs at least $MIN_LENGTH characters" }
        val key = scrypt(password.toByteArray(Charsets.UTF_8), salt, N, R, 32)
        val b64 = Base64.getEncoder()
        return "scrypt:${b64.encodeToString(salt)}:${b64.encodeToString(key)}"
    }

    /** scrypt with p = 1 (RFC 7914). */
    fun scrypt(password: ByteArray, salt: ByteArray, n: Int, r: Int, length: Int): ByteArray {
        val b = pbkdf2(password, salt, 128 * r)
        val words = IntArray(32 * r)
        for (i in words.indices) words[i] = (b[4 * i].toInt() and 255) or ((b[4 * i + 1].toInt() and 255) shl 8) or ((b[4 * i + 2].toInt() and 255) shl 16) or ((b[4 * i + 3].toInt() and 255) shl 24)
        val v = Array(n) { IntArray(0) }
        val scratch = IntArray(32 * r)
        for (i in 0 until n) { v[i] = words.copyOf(); blockMix(words, scratch, r) }
        for (i in 0 until n) {
            val j = words[(2 * r - 1) * 16] and (n - 1)
            val other = v[j]
            for (k in words.indices) words[k] = words[k] xor other[k]
            blockMix(words, scratch, r)
        }
        for (i in words.indices) { b[4 * i] = words[i].toByte(); b[4 * i + 1] = (words[i] ushr 8).toByte(); b[4 * i + 2] = (words[i] ushr 16).toByte(); b[4 * i + 3] = (words[i] ushr 24).toByte() }
        return pbkdf2(password, b, length)
    }

    /** PBKDF2-HMAC-SHA256 with one iteration, as scrypt uses it. */
    private fun pbkdf2(password: ByteArray, salt: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password, "HmacSHA256")) }
        val out = ByteArray(length)
        var block = 1; var pos = 0
        while (pos < length) {
            mac.update(salt); mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            val t = mac.doFinal()
            val n = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, n); pos += n; block++
        }
        return out
    }

    private fun blockMix(b: IntArray, y: IntArray, r: Int) {
        val x = b.copyOfRange((2 * r - 1) * 16, 2 * r * 16)
        for (i in 0 until 2 * r) {
            for (k in 0 until 16) x[k] = x[k] xor b[i * 16 + k]
            salsa8(x)
            val dest = if (i % 2 == 0) (i / 2) * 16 else (r + i / 2) * 16
            System.arraycopy(x, 0, y, dest, 16)
        }
        System.arraycopy(y, 0, b, 0, b.size)
    }

    private fun salsa8(b: IntArray) {
        val x = b.copyOf()
        fun rot(a: Int, n: Int) = (a shl n) or (a ushr (32 - n))
        repeat(4) {
            x[4] = x[4] xor rot(x[0] + x[12], 7); x[8] = x[8] xor rot(x[4] + x[0], 9); x[12] = x[12] xor rot(x[8] + x[4], 13); x[0] = x[0] xor rot(x[12] + x[8], 18)
            x[9] = x[9] xor rot(x[5] + x[1], 7); x[13] = x[13] xor rot(x[9] + x[5], 9); x[1] = x[1] xor rot(x[13] + x[9], 13); x[5] = x[5] xor rot(x[1] + x[13], 18)
            x[14] = x[14] xor rot(x[10] + x[6], 7); x[2] = x[2] xor rot(x[14] + x[10], 9); x[6] = x[6] xor rot(x[2] + x[14], 13); x[10] = x[10] xor rot(x[6] + x[2], 18)
            x[3] = x[3] xor rot(x[15] + x[11], 7); x[7] = x[7] xor rot(x[3] + x[15], 9); x[11] = x[11] xor rot(x[7] + x[3], 13); x[15] = x[15] xor rot(x[11] + x[7], 18)
            x[1] = x[1] xor rot(x[0] + x[3], 7); x[2] = x[2] xor rot(x[1] + x[0], 9); x[3] = x[3] xor rot(x[2] + x[1], 13); x[0] = x[0] xor rot(x[3] + x[2], 18)
            x[6] = x[6] xor rot(x[5] + x[4], 7); x[7] = x[7] xor rot(x[6] + x[5], 9); x[4] = x[4] xor rot(x[7] + x[6], 13); x[5] = x[5] xor rot(x[4] + x[7], 18)
            x[11] = x[11] xor rot(x[10] + x[9], 7); x[8] = x[8] xor rot(x[11] + x[10], 9); x[9] = x[9] xor rot(x[8] + x[11], 13); x[10] = x[10] xor rot(x[9] + x[8], 18)
            x[12] = x[12] xor rot(x[15] + x[14], 7); x[13] = x[13] xor rot(x[12] + x[15], 9); x[14] = x[14] xor rot(x[13] + x[12], 13); x[15] = x[15] xor rot(x[14] + x[13], 18)
        }
        for (i in 0 until 16) b[i] += x[i]
    }
}
