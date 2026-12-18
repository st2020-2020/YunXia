package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.CryptoException
import app.yunxia.core.data.AppException
import app.yunxia.core.data.VaultUrls
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import kotlin.random.Random

class DecryptServerTest {

    // ---------- pure parsing ----------

    @Test fun rangeParsing() {
        val size = 1000L
        assertEquals(RangeResult.Full, parseRange(null, size))
        assertEquals(RangeResult.Partial(0, 99), parseRange("bytes=0-99", size))
        assertEquals(RangeResult.Partial(500, 999), parseRange("bytes=500-", size))
        assertEquals(RangeResult.Partial(900, 999), parseRange("bytes=-100", size))
        assertEquals(RangeResult.Partial(0, 999), parseRange("bytes=-5000", size))
        assertEquals(RangeResult.Partial(990, 999), parseRange("bytes=990-5000", size))
        assertEquals(RangeResult.Partial(5, 5), parseRange("Bytes= 5-5 ", size))
        assertEquals(RangeResult.Unsatisfiable, parseRange("bytes=1000-", size))
        assertEquals(RangeResult.Unsatisfiable, parseRange("bytes=-0", size))
        assertEquals(RangeResult.Unsatisfiable, parseRange("bytes=0-", 0))
        // Ignored → whole resource.
        assertEquals(RangeResult.Full, parseRange("bytes=0-1,5-6", size))
        assertEquals(RangeResult.Full, parseRange("items=0-1", size))
        assertEquals(RangeResult.Full, parseRange("bytes=9-3", size))
        assertEquals(RangeResult.Full, parseRange("bytes=abc", size))
        assertEquals(100L, RangeResult.Partial(0, 99).length)
    }

    @Test fun requestHeadParsing() {
        val head = parseRequestHead(listOf("GET /abc/name.mp4 HTTP/1.1", "Host: 127.0.0.1:1234", "Range: bytes=0-"))!!
        assertEquals("GET", head.method)
        assertEquals("/abc/name.mp4", head.target)
        assertEquals("bytes=0-", head.header("range"))
        assertEquals("bytes=0-", head.header("Range"))
        assertNull(parseRequestHead(listOf("GARBAGE")))
        assertNull(parseRequestHead(listOf("GET / HTTP/1.1", "no colon here")))
        assertNull(parseRequestHead(emptyList()))
        val raw = "HEAD /t/x?px=64 HTTP/1.1\r\nUser-Agent: test\r\n\r\nbody".byteInputStream()
        assertEquals("/t/x?px=64", DecryptServer.readHead(raw)!!.target)
    }

    @Test fun contentTypes() {
        assertEquals("video/mp4", mimeTypeOf("a.MP4"))
        assertEquals("image/jpeg", mimeTypeOf("照片.jpg"))
        assertEquals("application/pdf", mimeTypeOf("x.pdf"))
        assertEquals("application/octet-stream", mimeTypeOf("noext"))
    }

    // ---------- over a real loopback socket ----------

    private val data = Random(3).nextBytes(300_000)
    private var failAt: Long? = null
    private val opened = mutableListOf<LongRange>()

    private val source = object : PlainSource {
        override fun stat(obj: ServedObject) = PlainStat(if (obj.plainName == "empty.txt") 0 else data.size.toLong())
        override fun open(obj: ServedObject, stat: PlainStat, start: Long, endInclusive: Long): InputStream {
            synchronized(opened) { opened += start..endInclusive }
            val bytes = data.copyOfRange(start.toInt(), endInclusive.toInt() + 1)
            val fail = failAt
            return object : InputStream() {
                val inner = ByteArrayInputStream(bytes)
                var pos = start
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (fail != null && pos + len > fail) {
                        if (pos >= fail) throw CryptoException(CryptoException.Kind.AuthenticationFailed, "tag mismatch")
                        val n = inner.read(b, off, (fail - pos).toInt())
                        pos += n
                        return n
                    }
                    val n = inner.read(b, off, len)
                    if (n > 0) pos += n
                    return n
                }
            }
        }
    }

    private val server = DecryptServer(source, thumbnails = null)
    private val video = ServedObject("acc", BUCKET, "v/f.x", "vault-1", "电影 1.mp4")

    @After fun stop() = server.close()

    private fun get(url: String, range: String? = null, method: String = "GET"): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            if (range != null) setRequestProperty("Range", range)
        }

    @Test fun servesWholeFileAndRanges() {
        val url = server.urlFor(video)
        assertTrue(VaultUrls.isDecrypted(url))
        assertTrue(url.endsWith("/%E7%94%B5%E5%BD%B1%201.mp4"))

        val full = get(url)
        assertEquals(200, full.responseCode)
        assertEquals("video/mp4", full.contentType)
        assertEquals("bytes", full.getHeaderField("Accept-Ranges"))
        assertEquals("no-store", full.getHeaderField("Cache-Control"))
        assertEquals(data.size.toLong(), full.contentLengthLong)
        assertArrayEquals(data, full.inputStream.use { it.readBytes() })

        val part = get(url, "bytes=70000-70099")
        assertEquals(206, part.responseCode)
        assertEquals("bytes 70000-70099/${data.size}", part.getHeaderField("Content-Range"))
        assertArrayEquals(data.copyOfRange(70_000, 70_100), part.inputStream.use { it.readBytes() })

        val tail = get(url, "bytes=-10")
        assertEquals(206, tail.responseCode)
        assertArrayEquals(data.copyOfRange(data.size - 10, data.size), tail.inputStream.use { it.readBytes() })

        assertEquals(416, get(url, "bytes=999999-").responseCode)

        val head = get(url, method = "HEAD")
        assertEquals(200, head.responseCode)
        assertEquals(data.size.toLong(), head.contentLengthLong)
    }

    @Test fun emptyFile() {
        val url = server.urlFor(video.copy(plainName = "empty.txt"))
        val c = get(url)
        assertEquals(200, c.responseCode)
        assertEquals(0L, c.contentLengthLong)
    }

    @Test fun unknownAndRevokedTokens() {
        val url = server.urlFor(video)
        val port = URL(url).port
        assertEquals(404, get("http://127.0.0.1:$port/nonexistenttoken/x.mp4").responseCode)
        assertEquals(405, get(url, method = "POST").responseCode)
        server.invalidateVault("vault-1")
        assertEquals(423, get(url).responseCode) // locked, not unknown
        // A new URL works again (after unlocking).
        assertEquals(206, get(server.urlFor(video), "bytes=0-0").responseCode)
    }

    @Test fun tokensAreReusedButExpire() {
        var now = 1_000_000L
        val timed = DecryptServer(source, null, now = { now })
        try {
            val first = timed.urlFor(video)
            assertEquals(first, timed.urlFor(video))
            assertNotEquals(first, timed.urlFor(video.copy(objectKey = "v/other")))
            now += 3_600_001
            assertEquals(404, get(first).responseCode)
            assertNotEquals(first, timed.urlFor(video))
        } finally {
            timed.close()
        }
    }

    @Test fun tamperedFirstBlockGetsAnErrorStatus() {
        failAt = 0
        assertEquals(422, get(server.urlFor(video)).responseCode)
    }

    @Test fun tamperedLaterBlockResetsTheConnection() {
        failAt = 200_000
        val c = get(server.urlFor(video))
        assertEquals(200, c.responseCode)
        var got = 0
        val failed = try {
            c.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    got += n
                }
            }
            false
        } catch (e: IOException) {
            true
        }
        // Never a clean, complete-looking body: either an error or a short read against Content-Length.
        assertTrue(failed || got < data.size)
        assertTrue(got <= 200_000)
    }

    @Test fun lockedWhileStreamingAndBrokenSources() {
        val locked = DecryptServer(object : PlainSource {
            override fun stat(obj: ServedObject): PlainStat = when (obj.plainName) {
                "locked.mp4" -> throw AppException(app.yunxia.core.data.internal.error.VaultErrors.locked())
                "bad.mp4" -> throw CryptoException(CryptoException.Kind.BadHeader, "not rclone")
                else -> throw IOException("network down")
            }
            override fun open(obj: ServedObject, stat: PlainStat, start: Long, endInclusive: Long) = error("unused")
        }, null)
        try {
            assertEquals(423, get(locked.urlFor(video.copy(plainName = "locked.mp4"))).responseCode)
            assertEquals(422, get(locked.urlFor(video.copy(plainName = "bad.mp4"))).responseCode)
            assertEquals(502, get(locked.urlFor(video.copy(plainName = "offline.mp4"))).responseCode)
        } finally {
            locked.close()
        }
    }

    @Test fun malformedRequest() {
        server.urlFor(video)
        Socket("127.0.0.1", server.port).use { s ->
            s.getOutputStream().write("NONSENSE\r\n\r\n".toByteArray())
            val response = s.getInputStream().readBytes().decodeToString()
            assertTrue(response.startsWith("HTTP/1.1 400"))
        }
    }
}
