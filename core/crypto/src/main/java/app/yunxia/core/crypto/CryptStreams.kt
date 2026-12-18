package app.yunxia.core.crypto

import app.yunxia.core.crypto.ContentCipher.BLOCK_DATA_SIZE
import app.yunxia.core.crypto.ContentCipher.BLOCK_OVERHEAD
import app.yunxia.core.crypto.ContentCipher.HEADER_SIZE
import app.yunxia.core.crypto.ContentCipher.NONCE_SIZE
import java.io.IOException
import java.io.InputStream

private const val BLOCK_SIZE = BLOCK_DATA_SIZE + BLOCK_OVERHEAD

internal val FILE_MAGIC = byteArrayOf('R'.code.toByte(), 'C'.code.toByte(), 'L'.code.toByte(), 'O'.code.toByte(),
    'N'.code.toByte(), 'E'.code.toByte(), 0, 0)

/**
 * Reads until [len] bytes are in [buf] or the stream ends, like Go's `readers.ReadFill`. Needed because
 * network streams return short reads, but block boundaries must depend only on the data.
 */
private fun InputStream.readFill(buf: ByteArray, off: Int, len: Int): Int {
    var n = 0
    while (n < len) {
        val r = read(buf, off + n, len - n)
        if (r < 0) break
        n += r
    }
    return n
}

/** Shared read/skip/available plumbing over a one-block output buffer that [fill] refills. */
internal abstract class BlockInputStream(protected val source: InputStream) : InputStream() {
    protected var buf = ByteArray(0)
    protected var pos = 0
    protected var limit = 0
    private var eof = false
    private var failure: IOException? = null
    private var closed = false

    /** Refill [buf]/[pos]/[limit]; return false at the end of the data. */
    protected abstract fun fill(): Boolean

    /** Wipe key material. */
    protected abstract fun wipe()

    private fun ensure(): Boolean {
        if (closed) throw IOException("Stream closed")
        failure?.let { throw it }
        if (pos < limit) return true
        if (eof) return false
        try {
            if (fill()) return true
        } catch (e: IOException) {
            // Sticky: once a block failed, nothing after it may be served either.
            failure = e
            wipe()
            throw e
        }
        eof = true
        buf.fill(0)
        wipe()
        return false
    }

    override fun read(): Int = if (ensure()) buf[pos++].toInt() and 0xFF else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
        if (len == 0) return 0
        if (!ensure()) return -1
        // Serve only from the current (already authenticated) block; the next call fills the next one.
        val n = minOf(len, limit - pos)
        System.arraycopy(buf, pos, b, off, n)
        pos += n
        return n
    }

    override fun skip(n: Long): Long {
        if (n <= 0) return 0
        var skipped = 0L
        while (skipped < n && ensure()) {
            val step = minOf((n - skipped), (limit - pos).toLong()).toInt()
            pos += step
            skipped += step
        }
        return skipped
    }

    override fun available(): Int = if (closed || failure != null) 0 else limit - pos

    override fun close() {
        if (closed) return
        closed = true
        buf.fill(0)
        wipe()
        source.close()
    }
}

/** Plaintext in, rclone crypt file (header + sealed blocks) out. */
internal class EncryptingInputStream(dataKey: ByteArray, plain: InputStream, nonce: ByteArray) :
    BlockInputStream(plain) {
    private val box = SecretBox(dataKey)
    private val nonce = nonce.copyOf()
    private val plainBuf = ByteArray(BLOCK_DATA_SIZE)

    init {
        require(nonce.size == NONCE_SIZE) { "nonce must be $NONCE_SIZE bytes" }
        buf = ByteArray(BLOCK_SIZE)
        FILE_MAGIC.copyInto(buf)
        nonce.copyInto(buf, FILE_MAGIC.size)
        limit = HEADER_SIZE
    }

    override fun fill(): Boolean {
        val n = source.readFill(plainBuf, 0, BLOCK_DATA_SIZE)
        if (n == 0) return false
        box.seal(nonce, plainBuf, 0, n, buf, 0)
        plainBuf.fill(0, 0, n)
        Nonces.increment(nonce)
        pos = 0
        limit = n + BLOCK_OVERHEAD
        return true
    }

    override fun wipe() {
        box.destroy()
        plainBuf.fill(0)
    }
}

/**
 * Sealed blocks in, plaintext out. With [readHeader] the stream starts with the 32-byte file header, which is
 * read (and checked) lazily on the first read; otherwise it starts at a block boundary and [startNonce] is
 * the nonce of that block.
 */
internal class DecryptingInputStream(
    dataKey: ByteArray,
    cipher: InputStream,
    startNonce: ByteArray?,
    private var readHeader: Boolean,
) : BlockInputStream(cipher) {
    private val box = SecretBox(dataKey)
    private val nonce = startNonce?.copyOf() ?: ByteArray(NONCE_SIZE)
    private val cipherBuf = ByteArray(BLOCK_SIZE)

    init {
        require(nonce.size == NONCE_SIZE) { "nonce must be $NONCE_SIZE bytes" }
        buf = ByteArray(BLOCK_DATA_SIZE)
    }

    override fun fill(): Boolean {
        if (readHeader) {
            val header = ByteArray(HEADER_SIZE)
            val h = source.readFill(header, 0, HEADER_SIZE)
            if (h < HEADER_SIZE) throw CryptoException(CryptoException.Kind.BadHeader, "file is too short to be encrypted")
            ContentCipher.readHeader(header).copyInto(nonce)
            readHeader = false
        }
        val n = source.readFill(cipherBuf, 0, BLOCK_SIZE)
        if (n == 0) return false
        if (n <= BLOCK_OVERHEAD) {
            throw CryptoException(CryptoException.Kind.Truncated, "file has truncated block header")
        }
        if (!box.open(nonce, cipherBuf, 0, n, buf, 0)) {
            throw CryptoException(
                CryptoException.Kind.AuthenticationFailed,
                "failed to authenticate decrypted block - bad password or corrupted file",
            )
        }
        Nonces.increment(nonce)
        pos = 0
        limit = n - BLOCK_OVERHEAD
        return true
    }

    override fun wipe() {
        box.destroy()
        cipherBuf.fill(0)
    }
}
