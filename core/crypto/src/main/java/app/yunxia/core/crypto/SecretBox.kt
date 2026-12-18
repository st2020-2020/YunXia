package app.yunxia.core.crypto

import org.bouncycastle.crypto.engines.XSalsa20Engine
import org.bouncycastle.crypto.macs.Poly1305
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.util.Arrays as BcArrays

/**
 * NaCl `crypto_secretbox` (XSalsa20-Poly1305) in the layout used by Go's `nacl/secretbox` and therefore by
 * rclone: `tag(16) || ciphertext`.
 *
 * The first 32 bytes of the XSalsa20 key stream are the one-time Poly1305 key; the message is XORed with the
 * key stream from byte 32 on; the tag is Poly1305 over the ciphertext only.
 *
 * Not thread-safe: one instance per stream. The engines are reused across blocks to avoid per-block allocation.
 */
internal class SecretBox(key: ByteArray) {
    private val key = key.copyOf()
    private val stream = XSalsa20Engine()
    private val mac = Poly1305()
    private val polyKey = ByteArray(32)
    private val tag = ByteArray(TAG_SIZE)

    init {
        require(key.size == 32) { "SecretBox key must be 32 bytes" }
    }

    /** Seals [len] bytes of [src] at [srcOff] into [dst] at [dstOff]; writes `len + 16` bytes. */
    fun seal(nonce: ByteArray, src: ByteArray, srcOff: Int, len: Int, dst: ByteArray, dstOff: Int) {
        startStream(nonce)
        stream.processBytes(src, srcOff, len, dst, dstOff + TAG_SIZE)
        mac.update(dst, dstOff + TAG_SIZE, len)
        mac.doFinal(dst, dstOff)
        clearPolyKey()
    }

    /**
     * Opens a box of [len] bytes (tag included) from [src] into [dst]. Returns false, without writing anything
     * to [dst], when the tag does not verify: unauthenticated plaintext must never leave this function.
     */
    fun open(nonce: ByteArray, src: ByteArray, srcOff: Int, len: Int, dst: ByteArray, dstOff: Int): Boolean {
        require(len >= TAG_SIZE) { "box shorter than its tag" }
        startStream(nonce)
        mac.update(src, srcOff + TAG_SIZE, len - TAG_SIZE)
        mac.doFinal(tag, 0)
        clearPolyKey()
        // Constant time, so a forger learns nothing from timing about how many tag bytes matched.
        if (!BcArrays.constantTimeAreEqual(TAG_SIZE, tag, 0, src, srcOff)) return false
        stream.processBytes(src, srcOff + TAG_SIZE, len - TAG_SIZE, dst, dstOff)
        return true
    }

    /** Wipes the key copy. The box is unusable afterwards. */
    fun destroy() {
        key.fill(0)
        polyKey.fill(0)
        stream.reset()
    }

    private fun startStream(nonce: ByteArray) {
        require(nonce.size == 24) { "nonce must be 24 bytes" }
        stream.init(true, ParametersWithIV(KeyParameter(key), nonce))
        polyKey.fill(0)
        stream.processBytes(polyKey, 0, 32, polyKey, 0)
        mac.init(KeyParameter(polyKey))
    }

    private fun clearPolyKey() = polyKey.fill(0)

    companion object {
        const val TAG_SIZE = 16
    }
}
