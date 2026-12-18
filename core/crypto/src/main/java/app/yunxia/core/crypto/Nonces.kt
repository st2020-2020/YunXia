package app.yunxia.core.crypto

/**
 * rclone treats the 24-byte file nonce as a little-endian counter: block `i` of a file is sealed with
 * `headerNonce + i`. Overflow wraps around to zero, exactly like rclone's `nonce.carry`.
 */
internal object Nonces {
    /** Adds one in place. */
    fun increment(nonce: ByteArray) {
        for (i in nonce.indices) {
            val v = (nonce[i].toInt() and 0xFF) + 1
            nonce[i] = v.toByte()
            if (v <= 0xFF) return
        }
    }

    /**
     * Adds [x], an unsigned 64-bit value, in place. Carries propagate through all 24 bytes, which is what
     * rclone's `nonce.add` does (it adds to the low 8 bytes and carries one into the rest).
     */
    fun add(nonce: ByteArray, x: Long) {
        var carry = 0
        var rest = x
        for (i in nonce.indices) {
            if (i >= 8 && carry == 0) return
            val digit = if (i < 8) (rest and 0xFF).toInt() else 0
            rest = rest ushr 8
            val sum = (nonce[i].toInt() and 0xFF) + digit + carry
            nonce[i] = sum.toByte()
            carry = sum ushr 8
        }
    }
}
