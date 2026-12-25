package app.yunxia.core.data.internal.vault

import android.util.Log
import app.yunxia.core.crypto.CryptoException
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.VaultUrls
import app.yunxia.core.oss.BucketRef
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/** A decrypted vault file served over loopback. [plainName] picks the Content-Type. */
internal data class ServedObject(
    val accountId: String,
    val bucket: BucketRef,
    val objectKey: String,
    val vaultId: String,
    val plainName: String,
    /** Distinguishes revisions in the thumbnail cache; may be null for previews. */
    val eTag: String? = null,
    /**
     * A plain object to serve as it is when [objectKey] doesn't exist: the same name written by another tool,
     * for keys that were resolved without a listing. Null: never fall back.
     */
    val rawKey: String? = null,
) {
    val cipher get() = CipherObject(accountId, bucket, objectKey)
}

/** Plaintext of served objects. The real one fetches ciphertext blocks from OSS and decrypts them. */
internal interface PlainSource {
    /** Size and whatever random access needs; may do network I/O. */
    fun stat(obj: ServedObject): PlainStat

    /** Plaintext [start, endInclusive]. Reading throws (never returns unauthenticated bytes) when decryption fails. */
    fun open(obj: ServedObject, stat: PlainStat, start: Long, endInclusive: Long): InputStream
}

/** Generates (or returns cached) JPEG thumbnails; null when the file can't be decoded as an image. */
internal fun interface ThumbnailSource {
    fun thumbnail(obj: ServedObject, stat: PlainStat, px: Int, stillValid: () -> Boolean): File?
}

// ---------- pure HTTP helpers (unit-tested on the JVM) ----------

internal data class HttpRequestHead(val method: String, val target: String, val headers: Map<String, String>) {
    fun header(name: String) = headers[name.lowercase()]
}

/** Parses the request line and headers; null when malformed. Header names are lower-cased. */
internal fun parseRequestHead(lines: List<String>): HttpRequestHead? {
    val requestLine = lines.firstOrNull()?.split(' ') ?: return null
    if (requestLine.size != 3 || !requestLine[2].startsWith("HTTP/1.")) return null
    val headers = HashMap<String, String>()
    for (line in lines.drop(1)) {
        val colon = line.indexOf(':')
        if (colon <= 0) return null
        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
    }
    return HttpRequestHead(requestLine[0], requestLine[1], headers)
}

/** Result of a Range header against a resource of known size. */
internal sealed interface RangeResult {
    data object Full : RangeResult
    /** Inclusive bounds. */
    data class Partial(val start: Long, val endInclusive: Long) : RangeResult {
        val length get() = endInclusive - start + 1
    }
    data object Unsatisfiable : RangeResult
}

/**
 * Single byte ranges only ("bytes=a-b", "bytes=a-", "bytes=-n"). Anything else (other units, several ranges,
 * syntax errors) is ignored as RFC 9110 allows, and the whole resource is served.
 */
internal fun parseRange(header: String?, size: Long): RangeResult {
    if (header == null) return RangeResult.Full
    val value = header.trim()
    if (!value.startsWith("bytes=", ignoreCase = true)) return RangeResult.Full
    val spec = value.substring(6).trim()
    if (spec.contains(',')) return RangeResult.Full
    val dash = spec.indexOf('-')
    if (dash < 0) return RangeResult.Full
    val first = spec.substring(0, dash).trim()
    val last = spec.substring(dash + 1).trim()
    if (first.isEmpty()) {
        val suffix = last.toLongOrNull()?.takeIf { it >= 0 } ?: return RangeResult.Full
        if (suffix == 0L || size == 0L) return RangeResult.Unsatisfiable
        return RangeResult.Partial(maxOf(0, size - suffix), size - 1)
    }
    val start = first.toLongOrNull()?.takeIf { it >= 0 } ?: return RangeResult.Full
    val end = if (last.isEmpty()) size - 1 else last.toLongOrNull()?.takeIf { it >= start } ?: return RangeResult.Full
    if (start >= size) return RangeResult.Unsatisfiable
    return RangeResult.Partial(start, minOf(end, size - 1))
}

/** Content-Type from a plaintext file name; octet-stream when unknown. */
internal fun mimeTypeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "heic" -> "image/heic"
    "heif" -> "image/heif"
    "bmp" -> "image/bmp"
    "avif" -> "image/avif"
    "svg" -> "image/svg+xml"
    "mp4", "m4v" -> "video/mp4"
    "mov" -> "video/quicktime"
    "webm" -> "video/webm"
    "mkv" -> "video/x-matroska"
    "3gp" -> "video/3gpp"
    "avi" -> "video/x-msvideo"
    "mp3" -> "audio/mpeg"
    "m4a" -> "audio/mp4"
    "aac" -> "audio/aac"
    "wav" -> "audio/wav"
    "flac" -> "audio/flac"
    "ogg" -> "audio/ogg"
    "opus" -> "audio/opus"
    "pdf" -> "application/pdf"
    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "json" -> "application/json"
    "txt", "md", "log", "csv", "tsv" -> "text/plain; charset=utf-8"
    "html", "htm" -> "text/html; charset=utf-8"
    else -> "application/octet-stream"
}

/**
 * In-process HTTP/1.1 server on 127.0.0.1 that decrypts vault files on the fly, so Media3 (seekable video),
 * Coil and the preview's downloads consume plain http URLs. Each URL carries a 128-bit random token mapped to
 * one object; tokens expire after an hour and immediately when their vault locks. One request per connection.
 *
 * Decrypted bytes never touch disk here (thumbnails excepted, see [ThumbnailSource]); responses say
 * `Cache-Control: no-store`. When decryption fails after the headers went out, the socket is reset instead of
 * finishing the body, so a client never mistakes a truncated response for the file.
 */
internal class DecryptServer(
    private val source: PlainSource,
    private val thumbnails: ThumbnailSource?,
    private val now: () -> Long = System::currentTimeMillis,
    private val tokenTtlMillis: Long = 3_600_000,
) : Closeable {

    private class Entry(val token: String, val obj: ServedObject, val expiresAt: Long) {
        @Volatile var stat: PlainStat? = null
    }

    private val tokens = ConcurrentHashMap<String, Entry>()
    /** Reuse a token per object while it has a while to live: list screens ask for URLs on every bind. */
    private val byObject = ConcurrentHashMap<ServedObject, Entry>()
    /** Tokens revoked by a vault lock, with their original expiry. */
    private val revoked = ConcurrentHashMap<String, Long>()
    private val random = SecureRandom()
    private val thumbnailPermits = java.util.concurrent.Semaphore(2)

    @Volatile private var server: ServerSocket? = null
    private var executor: ExecutorService? = null

    val port: Int get() = ensureStarted().localPort

    /** URL of the decrypted content of [obj]; the plaintext name at the end only helps extension sniffing. */
    fun urlFor(obj: ServedObject): String =
        "http://${VaultUrls.HOST}:$port/${entryFor(obj).token}/${encodeName(obj.plainName)}"

    fun thumbnailUrlFor(obj: ServedObject, px: Int): String =
        "http://${VaultUrls.HOST}:$port/t/${entryFor(obj).token}?px=$px"

    /**
     * Drops every token of [vaultId] because it locked; in-flight responses are not interrupted. Until they would
     * have expired, those tokens answer 423 (Locked) so the UI can offer to unlock rather than say "not found".
     */
    fun invalidateVault(vaultId: String) {
        val gone = tokens.values.filter { it.obj.vaultId == vaultId }
        gone.forEach { revoked[it.token] = it.expiresAt }
        tokens.values.removeAll(gone.toSet())
        byObject.values.removeIf { it.obj.vaultId == vaultId }
    }

    fun invalidateAll() {
        tokens.clear()
        byObject.clear()
        revoked.clear()
    }

    private fun entryFor(obj: ServedObject): Entry {
        val t = now()
        byObject[obj]?.takeIf { it.expiresAt - t > tokenTtlMillis / 6 && tokens[it.token] === it }?.let { return it }
        // Expired tokens are swept whenever a new one is issued.
        tokens.values.removeIf { it.expiresAt <= t }
        byObject.values.removeIf { it.expiresAt <= t }
        revoked.values.removeIf { it <= t }
        val bytes = ByteArray(16).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val entry = Entry(token, obj, t + tokenTtlMillis)
        tokens[token] = entry
        byObject[obj] = entry
        return entry
    }

    @Synchronized
    private fun ensureStarted(): ServerSocket {
        server?.takeIf { !it.isClosed }?.let { return it }
        // The address the URLs name. Not getLoopbackAddress(): on Android that is ::1, where 127.0.0.1 can't connect.
        val socket = ServerSocket(0, 50, InetAddress.getByName(VaultUrls.HOST))
        val pool = Executors.newCachedThreadPool(DaemonThreads("vault-http"))
        server = socket
        executor = pool
        Thread({ acceptLoop(socket, pool) }, "vault-http-accept").apply { isDaemon = true }.start()
        return socket
    }

    private fun acceptLoop(socket: ServerSocket, pool: ExecutorService) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                break
            }
            try {
                pool.execute { serve(client) }
            } catch (e: Exception) {
                runCatching { client.close() }
            }
        }
    }

    @Synchronized
    override fun close() {
        runCatching { server?.close() }
        executor?.shutdownNow()
        server = null
        executor = null
        invalidateAll()
    }

    // ---------- one connection ----------

    internal fun serve(client: Socket) {
        client.use { socket ->
            try {
                socket.soTimeout = 30_000
                // Any app on the device can connect to loopback: a client trickling its request head must not hold a
                // thread for long (each read alone may take up to soTimeout).
                val deadline = System.nanoTime() + HEAD_TIMEOUT_NANOS
                val head = readHead(socket.getInputStream()) { System.nanoTime() - deadline > 0 }
                    ?: return respondEmpty(socket, 400, "Bad Request")
                handle(socket, head)
            } catch (e: SocketException) {
                // Client went away (e.g. a seek cancelled the previous range request).
            } catch (e: IOException) {
                // Same as above, or a read timeout.
            } catch (e: Exception) {
                Log.w(TAG, "request failed: ${e.javaClass.simpleName}")
                abort(socket)
            }
        }
    }

    private fun handle(socket: Socket, head: HttpRequestHead) {
        val method = head.method
        if (method != "GET" && method != "HEAD") return respondEmpty(socket, 405, "Method Not Allowed", "Allow: GET, HEAD")
        val path = head.target.substringBefore('?')
        val query = head.target.substringAfter('?', "")
        val thumbnail = path.startsWith("/t/")
        val token = (if (thumbnail) path.removePrefix("/t/") else path.removePrefix("/")).substringBefore('/')
        val entry = tokens[token]?.takeIf { it.expiresAt > now() }
        if (entry == null) {
            val lockedUntil = revoked[token]
            return if (lockedUntil != null && lockedUntil > now()) respondEmpty(socket, LOCKED, "Locked")
            else respondEmpty(socket, 404, "Not Found")
        }
        val stat = try {
            entry.stat ?: source.stat(entry.obj).also { entry.stat = it }
        } catch (e: Exception) {
            return failBeforeHeaders(socket, e, "stat")
        }
        if (thumbnail) return serveThumbnail(socket, head, entry, stat, query)

        val size = stat.size
        val type = mimeTypeOf(entry.obj.plainName)
        when (val range = parseRange(head.header("Range"), size)) {
            RangeResult.Unsatisfiable -> respondEmpty(socket, 416, "Range Not Satisfiable", "Content-Range: bytes */$size")
            RangeResult.Full -> stream(socket, method, 200, "OK", type, size, 0, size - 1, null, entry, stat)
            is RangeResult.Partial -> stream(
                socket, method, 206, "Partial Content", type, size, range.start, range.endInclusive,
                "Content-Range: bytes ${range.start}-${range.endInclusive}/$size", entry, stat,
            )
        }
    }

    private fun stream(
        socket: Socket, method: String, code: Int, reason: String, type: String, size: Long,
        start: Long, endInclusive: Long, extra: String?, entry: Entry, stat: PlainStat,
    ) {
        val length = if (size == 0L) 0 else endInclusive - start + 1
        val headers = buildHeaders(code, reason, type, length, extra)
        val out = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
        if (method == "HEAD" || length == 0L) {
            out.write(headers)
            out.flush()
            return
        }
        val input = try {
            source.open(entry.obj, stat, start, endInclusive)
        } catch (e: Exception) {
            return failBeforeHeaders(socket, e, "open")
        }
        input.use { plain ->
            val buffer = ByteArray(64 * 1024)
            // Decrypt the first block before committing to a status: a tampered file then gets an error status.
            val first = try {
                plain.read(buffer)
            } catch (e: Exception) {
                return failBeforeHeaders(socket, e, "decrypt")
            }
            out.write(headers)
            var sent = 0L
            if (first > 0) {
                out.write(buffer, 0, first)
                sent += first
            }
            try {
                while (sent < length) {
                    val n = plain.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    sent += n
                }
                out.flush()
            } catch (e: CryptoException) {
                // Checked first: CryptoException is an IOException too, but never a client disconnect.
                Log.w(TAG, "decrypt failed mid-stream: ${e.kind}")
                return abort(socket)
            } catch (e: SocketException) {
                return
            } catch (e: Exception) {
                return abort(socket)
            }
            // rclone's format can't detect whole trailing blocks cut off: a short plaintext is an error, not EOF.
            if (sent < length) {
                Log.w(TAG, "plaintext shorter than expected")
                abort(socket)
            }
        }
    }

    private fun serveThumbnail(socket: Socket, head: HttpRequestHead, entry: Entry, stat: PlainStat, query: String) {
        val px = query.split('&').firstOrNull { it.startsWith("px=") }?.removePrefix("px=")?.toIntOrNull()
            ?.coerceIn(16, 2048) ?: 256
        val file = try {
            thumbnailPermits.acquire()
            try {
                thumbnails?.thumbnail(entry.obj, stat, px) { tokens[entry.token] === entry }
            } finally {
                thumbnailPermits.release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "thumbnail failed: ${e.javaClass.simpleName}")
            null
        } ?: return respondEmpty(socket, 404, "Not Found")
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            return respondEmpty(socket, 404, "Not Found")
        }
        val out = BufferedOutputStream(socket.getOutputStream())
        out.write(buildHeaders(200, "OK", "image/jpeg", bytes.size.toLong(), null))
        if (head.method == "GET") out.write(bytes)
        out.flush()
    }

    /**
     * Nothing was sent yet, so the status can say what went wrong: 422 for ciphertext that fails authentication or
     * isn't rclone crypt (the UI shows "文件已损坏或被篡改"), 423 when the vault locked meanwhile, 502 otherwise.
     */
    private fun failBeforeHeaders(socket: Socket, e: Exception, step: String) {
        when {
            e is CryptoException -> {
                Log.w(TAG, "$step: decryption failed (${e.kind})")
                respondEmpty(socket, TAMPERED, "Unprocessable Content")
            }
            e is AppException && e.error.kind == ErrorKind.VaultLocked -> respondEmpty(socket, LOCKED, "Locked")
            else -> {
                Log.w(TAG, "$step failed: ${e.javaClass.simpleName}")
                respondEmpty(socket, 502, "Bad Gateway")
            }
        }
    }

    private fun respondEmpty(socket: Socket, code: Int, reason: String, extra: String? = null) {
        val out: OutputStream = socket.getOutputStream()
        out.write(buildHeaders(code, reason, "text/plain", 0, extra))
        out.flush()
    }

    /** Resets the connection so the client sees an error rather than a short, seemingly complete body. */
    private fun abort(socket: Socket) {
        runCatching { socket.setSoLinger(true, 0) }
        runCatching { socket.close() }
    }

    companion object {
        private const val TAG = "VaultHttp"
        /** Decryption failed before any byte was sent: corrupted or tampered ciphertext. */
        const val TAMPERED = 422
        /** The vault locked: its tokens were revoked, or its keys are gone. */
        const val LOCKED = 423
        private const val MAX_HEAD = 16 * 1024

        internal fun buildHeaders(code: Int, reason: String, type: String, length: Long, extra: String?): ByteArray =
            buildString {
                append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                append("Content-Type: ").append(type).append("\r\n")
                append("Content-Length: ").append(length).append("\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n")
                if (extra != null) append(extra).append("\r\n")
                append("\r\n")
            }.encodeToByteArray()

        private const val HEAD_TIMEOUT_NANOS = 10_000_000_000L

        /** Reads up to the blank line ending the request head; null when malformed, too long or [expired]. */
        internal fun readHead(input: InputStream, expired: () -> Boolean = { false }): HttpRequestHead? {
            val lines = ArrayList<String>()
            val line = StringBuilder()
            var total = 0
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (++total > MAX_HEAD || expired()) return null
                when (b) {
                    '\r'.code -> continue
                    '\n'.code -> {
                        if (line.isEmpty()) return parseRequestHead(lines)
                        lines += line.toString()
                        line.setLength(0)
                    }
                    else -> line.append(b.toChar())
                }
            }
        }

        fun encodeName(name: String): String = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
    }
}

private class DaemonThreads(private val prefix: String) : ThreadFactory {
    private val count = AtomicInteger()
    override fun newThread(r: Runnable) = Thread(r, "$prefix-${count.incrementAndGet()}").apply { isDaemon = true }
}
