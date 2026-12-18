package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.ContentCipher
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.internal.account.GatewayPool
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** The encrypted object behind a plaintext vault file. */
internal data class CipherObject(val accountId: String, val bucket: BucketRef, val key: String)

/** A ranged read of ciphertext. [totalSize] is the object size when the server reported it. */
internal class CipherRange(val stream: InputStream, val totalSize: Long?)

internal fun interface CipherFetcher {
    /** Bytes [offset, endInclusive] of the object; the server clips [endInclusive] to the object size. */
    fun open(obj: CipherObject, offset: Long, endInclusive: Long): CipherRange
}

/**
 * Ranged GETs through a short-lived presigned URL, so only the blocks needed for a seek are downloaded.
 * Blocking; call on an IO thread.
 */
internal class PresignedCipherFetcher(private val pool: GatewayPool) : CipherFetcher {
    override fun open(obj: CipherObject, offset: Long, endInclusive: Long): CipherRange {
        val url = pool.acquire(obj.accountId).use { it.gateway.presignGet(obj.bucket, obj.key, 900) }
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.useCaches = false
        conn.setRequestProperty("Range", "bytes=$offset-$endInclusive")
        conn.setRequestProperty("Accept-Encoding", "identity")
        val code = try {
            conn.responseCode
        } catch (e: IOException) {
            conn.disconnect()
            throw OssException(OssErrorKind.Network, message = "ranged read failed", cause = e)
        }
        val wanted = endInclusive - offset + 1
        return when (code) {
            HttpURLConnection.HTTP_PARTIAL -> {
                val total = conn.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                CipherRange(Bounded(conn.inputStream, wanted) { conn.disconnect() }, total)
            }
            HttpURLConnection.HTTP_OK -> {
                // OSS answers 200 with the whole object for a range it cannot satisfy as asked.
                val total = conn.getHeaderFieldLong("Content-Length", -1).takeIf { it >= 0 }
                val input = conn.inputStream
                skipFully(input, offset)
                CipherRange(Bounded(input, wanted) { conn.disconnect() }, total)
            }
            416 -> {
                conn.disconnect()
                CipherRange(java.io.ByteArrayInputStream(ByteArray(0)), null)
            }
            else -> {
                conn.disconnect()
                throw OssException(
                    kind = when (code) {
                        403 -> OssErrorKind.AccessDenied
                        404 -> OssErrorKind.NoSuchKey
                        in 500..599 -> OssErrorKind.Server
                        else -> OssErrorKind.Unknown
                    },
                    message = "HTTP $code",
                    httpStatus = code,
                    deniedAction = "oss:GetObject",
                )
            }
        }
    }
}

/** What random access needs to know about one encrypted object. */
internal open class PlainStat(val size: Long)

internal class CipherStat(size: Long, val cipherSize: Long, val nonce: ByteArray) : PlainStat(size)

/** A plain object inside a vault (written by another tool), served without decryption. */
internal class PassthroughStat(size: Long, val key: String) : PlainStat(size)

/** Random-access plaintext of encrypted objects: fetches only the 64 KiB blocks that cover a range. */
internal class PlainRangeReader(private val fetcher: CipherFetcher) {

    /** Reads the 32-byte header: nonce and (from the response) the ciphertext size. */
    fun stat(obj: CipherObject, knownCipherSize: Long? = null): CipherStat {
        val range = fetcher.open(obj, 0, ContentCipher.HEADER_SIZE - 1L)
        // A shorter object is not rclone crypt at all: readHeader reports BadHeader for it.
        val header = range.stream.use { readUpTo(it, ContentCipher.HEADER_SIZE) }
        val nonce = ContentCipher.readHeader(header)
        val cipherSize = range.totalSize ?: knownCipherSize ?: throw IOException("unknown object size")
        val plainSize = ContentCipher.decryptedSize(cipherSize)
            ?: throw app.yunxia.core.crypto.CryptoException(
                app.yunxia.core.crypto.CryptoException.Kind.Truncated, "impossible ciphertext size",
            )
        return CipherStat(plainSize, cipherSize, nonce)
    }

    /**
     * Plaintext bytes [start, endInclusive] (inclusive, within the plaintext size). The returned stream throws
     * [app.yunxia.core.crypto.CryptoException] before it hands out any byte of a block that fails authentication.
     * [keys] must stay valid until the stream is closed.
     */
    fun open(keys: VaultKeys, obj: CipherObject, stat: CipherStat, start: Long, endInclusive: Long): InputStream {
        require(start in 0..endInclusive) { "bad range" }
        val first = ContentCipher.blockIndexOf(start)
        val last = ContentCipher.blockIndexOf(endInclusive)
        val cipherStart = ContentCipher.cipherOffsetOfBlock(first)
        val cipherEnd = minOf(ContentCipher.cipherOffsetOfBlock(last + 1), stat.cipherSize) - 1
        val raw = fetcher.open(obj, cipherStart, cipherEnd).stream
        try {
            val plain = ContentCipher.decryptBlocks(keys, stat.nonce, first, raw)
            skipFully(plain, start - first * ContentCipher.BLOCK_DATA_SIZE)
            return Bounded(plain, endInclusive - start + 1) { raw.close() }
        } catch (t: Throwable) {
            raw.close()
            throw t
        }
    }
}

/** At most [limit] bytes of [input]; [onClose] runs once after the wrapped stream is closed. */
internal class Bounded(input: InputStream, private var limit: Long, private val onClose: () -> Unit = {}) :
    FilterInputStream(input) {
    private var closed = false

    override fun read(): Int {
        if (limit <= 0) return -1
        val b = super.read()
        if (b >= 0) limit--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (limit <= 0) return -1
        val n = super.read(b, off, minOf(len.toLong(), limit).toInt())
        if (n > 0) limit -= n
        return n
    }

    override fun skip(n: Long): Long {
        val s = super.skip(minOf(n, limit))
        if (s > 0) limit -= s
        return s
    }

    override fun available() = minOf(super.available().toLong(), limit).toInt()

    override fun close() {
        if (closed) return
        closed = true
        try {
            super.close()
        } finally {
            onClose()
        }
    }
}

/** Wraps [input] so that [onClose] runs after it is closed (e.g. to destroy keys used while reading). */
internal fun InputStream.onClose(onClose: () -> Unit): InputStream = Bounded(this, Long.MAX_VALUE, onClose)

internal fun skipFully(input: InputStream, count: Long) {
    var left = count
    val buffer = ByteArray(8192)
    while (left > 0) {
        val skipped = input.skip(left)
        if (skipped > 0) {
            left -= skipped
            continue
        }
        // skip() may return 0 without being at the end: read instead to tell the two apart.
        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
        if (n < 0) throw EOFException("stream ended while skipping")
        left -= n
    }
}

/** Up to [size] bytes, fewer only at the end of the stream (InputStream.readNBytes needs API 33). */
internal fun readUpTo(input: InputStream, size: Int): ByteArray {
    val out = ByteArray(size)
    var done = 0
    while (done < size) {
        val n = input.read(out, done, size - done)
        if (n < 0) break
        done += n
    }
    return if (done == size) out else out.copyOf(done)
}

internal fun readFully(input: InputStream, size: Int): ByteArray {
    val out = ByteArray(size)
    var done = 0
    while (done < size) {
        val n = input.read(out, done, size - done)
        if (n < 0) throw EOFException("stream ended after $done of $size bytes")
        done += n
    }
    return out
}
