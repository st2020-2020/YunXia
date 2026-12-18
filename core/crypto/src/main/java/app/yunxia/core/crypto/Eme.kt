package app.yunxia.core.crypto

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * EME (ECB-Mix-ECB) wide-block encryption by Halevi and Rogaway, ported from github.com/rfjakob/eme, which
 * rclone uses for file names. Only the AES block operations come from the platform (`AES/ECB/NoPadding`);
 * the mixing layer is not available in any library on Android, so it is implemented here line by line after
 * the Go original.
 *
 * Not thread-safe (JCA ciphers are stateful): callers synchronise.
 */
internal class Eme(key: ByteArray) {
    private val keySpec = SecretKeySpec(key, "AES")
    private val enc: Cipher = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keySpec) }
    private val dec: Cipher = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.DECRYPT_MODE, keySpec) }

    fun encrypt(tweak: ByteArray, data: ByteArray): ByteArray = transform(tweak, data, encrypt = true)

    fun decrypt(tweak: ByteArray, data: ByteArray): ByteArray = transform(tweak, data, encrypt = false)

    private fun aes(encrypt: Boolean, src: ByteArray, srcOff: Int, dst: ByteArray, dstOff: Int) {
        val c = if (encrypt) enc else dec
        val n = c.update(src, srcOff, BLOCK, dst, dstOff)
        check(n == BLOCK) { "AES produced $n bytes" }
    }

    private fun transform(tweak: ByteArray, p: ByteArray, encrypt: Boolean): ByteArray {
        require(tweak.size == BLOCK) { "tweak must be 16 bytes" }
        require(p.size % BLOCK == 0) { "data must be a multiple of 16 bytes" }
        val m = p.size / BLOCK
        require(m in 1..MAX_BLOCKS) { "EME operates on 1 to $MAX_BLOCKS blocks, got $m" }

        // L table: L0 = 2·AESenc(K, 0); Lj = 2^j · L0. Always uses the *encrypt* direction (as in the paper).
        val lTable = Array(m) { ByteArray(BLOCK) }
        val li = ByteArray(BLOCK)
        aes(true, ByteArray(BLOCK), 0, li, 0)
        for (j in 0 until m) {
            multByTwo(li, li)
            li.copyInto(lTable[j])
        }

        val c = ByteArray(p.size)
        val ppj = ByteArray(BLOCK)
        for (j in 0 until m) {
            xor(ppj, 0, p, j * BLOCK, lTable[j], 0)
            aes(encrypt, ppj, 0, c, j * BLOCK)
        }

        val mp = ByteArray(BLOCK)
        xor(mp, 0, c, 0, tweak, 0)
        for (j in 1 until m) xor(mp, 0, mp, 0, c, j * BLOCK)

        val mc = ByteArray(BLOCK)
        aes(encrypt, mp, 0, mc, 0)

        val mm = ByteArray(BLOCK)
        xor(mm, 0, mp, 0, mc, 0)
        for (j in 1 until m) {
            multByTwo(mm, mm)
            xor(c, j * BLOCK, c, j * BLOCK, mm, 0)
        }

        val ccc1 = ByteArray(BLOCK)
        xor(ccc1, 0, mc, 0, tweak, 0)
        for (j in 1 until m) xor(ccc1, 0, ccc1, 0, c, j * BLOCK)
        ccc1.copyInto(c, 0)

        val tmp = ByteArray(BLOCK)
        for (j in 0 until m) {
            aes(encrypt, c, j * BLOCK, tmp, 0)
            xor(c, j * BLOCK, tmp, 0, lTable[j], 0)
        }
        return c
    }

    companion object {
        const val BLOCK = 16
        const val MAX_BLOCKS = 16 * 8

        /** GF(2^128) doubling exactly as in the EME-32 draft (little-endian bytes, reduction constant 135). */
        internal fun multByTwo(out: ByteArray, input: ByteArray) {
            val tmp = ByteArray(BLOCK)
            tmp[0] = ((input[0].toInt() shl 1) xor (if (input[15].toInt() and 0x80 != 0) 135 else 0)).toByte()
            for (j in 1 until BLOCK) {
                tmp[j] = ((input[j].toInt() shl 1) + ((input[j - 1].toInt() and 0xFF) ushr 7)).toByte()
            }
            tmp.copyInto(out)
        }

        private fun xor(out: ByteArray, outOff: Int, a: ByteArray, aOff: Int, b: ByteArray, bOff: Int) {
            for (i in 0 until BLOCK) out[outOff + i] = (a[aOff + i].toInt() xor b[bOff + i].toInt()).toByte()
        }
    }
}
