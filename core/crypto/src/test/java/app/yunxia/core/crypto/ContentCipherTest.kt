package app.yunxia.core.crypto

import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ContentCipherTest {
    private val keys = VaultKeys.fromBytes(ByteArray(80) { (it * 7 + 3).toByte() })
    private val sizes = listOf(0, 1, 15, 16, 17, 65535, 65536, 65537, 2 * 65536, 2 * 65536 + 5, 300_001)

    /** Returns at most [chunk] bytes per read, like a network stream. */
    private class Trickle(input: InputStream, private val chunk: Int) : FilterInputStream(input) {
        var closed = false
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, chunk))
        override fun close() { closed = true; super.close() }
    }

    @Test fun sizesMatchActualOutput() {
        for (n in sizes) {
            val cipher = ContentCipher.encrypt(keys, patternBytes(n).stream()).readAllAndClose()
            assertEquals("$n", ContentCipher.encryptedSize(n.toLong()), cipher.size.toLong())
            assertEquals("$n", n.toLong(), ContentCipher.decryptedSize(cipher.size.toLong()))
        }
        assertEquals(32L + 5_000_000_000L + 16L * 76294, ContentCipher.encryptedSize(5_000_000_000L))
    }

    @Test fun decryptedSizeIsInverseOrNull() {
        // Every cipher size up to three blocks either maps back exactly or is impossible.
        var valid = 0
        for (c in 0L..(32L + 3 * 65552 + 40)) {
            val p = ContentCipher.decryptedSize(c)
            if (p != null) {
                valid++
                assertEquals("$c", c, ContentCipher.encryptedSize(p))
            }
        }
        assertEquals(3 * 65536 + 40 - 16 + 1, valid)
    }

    @Test fun roundTripWithShortReadsAndDeterministicNonce() {
        for (n in sizes) {
            val plain = patternBytes(n, seed = n)
            val nonce = ContentCipher.newNonce()
            val a = ContentCipher.encrypt(keys, plain.stream(), nonce).readAllAndClose()
            // Same nonce and short source reads: identical bytes (block boundaries depend only on the data).
            val b = ContentCipher.encrypt(keys, Trickle(plain.stream(), 1000), nonce).readAllAndClose()
            assertArrayEquals("$n", a, b)
            assertArrayEquals("$n", nonce, ContentCipher.readHeader(a))
            val back = ContentCipher.decrypt(keys, Trickle(a.stream(), 777)).readAllAndClose()
            assertArrayEquals("$n", plain, back)
        }
    }

    @Test fun freshNoncesDiffer() {
        val a = ContentCipher.encrypt(keys, ByteArray(10).stream()).readAllAndClose()
        val b = ContentCipher.encrypt(keys, ByteArray(10).stream()).readAllAndClose()
        assertFalse(a.contentEquals(b))
        assertNotEquals(ContentCipher.newNonce().toList(), ContentCipher.newNonce().toList())
    }

    @Test fun nonceArgumentIsNotMutated() {
        val nonce = ByteArray(24) { 0xFF.toByte() }
        ContentCipher.encrypt(keys, ByteArray(200_000).stream(), nonce).readAllAndClose()
        assertTrue(nonce.all { it == 0xFF.toByte() })
    }

    @Test fun randomAccessAtEveryInterestingOffset() {
        val n = 3 * 65536 + 1234
        val plain = patternBytes(n, seed = 5)
        val cipher = ContentCipher.encrypt(keys, plain.stream()).readAllAndClose()
        val nonce = ContentCipher.readHeader(cipher.copyOf(32))
        for (offset in listOf(0L, 1L, 65535L, 65536L, 65537L, 131072L, 3L * 65536, n - 1L, n.toLong())) {
            val block = ContentCipher.blockIndexOf(offset)
            val start = ContentCipher.cipherOffsetOfBlock(block).toInt()
            val stream = ContentCipher.decryptBlocks(keys, nonce, block, cipher.copyOfRange(start, cipher.size).stream())
            val skip = offset - block * ContentCipher.BLOCK_DATA_SIZE
            assertEquals(skip, stream.skip(skip))
            assertArrayEquals("$offset", plain.copyOfRange(offset.toInt(), n), stream.readAllAndClose())
        }
        // A bounded range (one block only), as a Range request would return.
        val start = ContentCipher.cipherOffsetOfBlock(1).toInt()
        val oneBlock = cipher.copyOfRange(start, start + 65552)
        assertArrayEquals(
            plain.copyOfRange(65536, 131072),
            ContentCipher.decryptBlocks(keys, nonce, 1, oneBlock.stream()).readAllAndClose(),
        )
        // Wrong block index -> wrong nonce -> authentication failure, not garbage.
        assertCrypto(CryptoException.Kind.AuthenticationFailed) {
            ContentCipher.decryptBlocks(keys, nonce, 2, oneBlock.stream()).readAllAndClose()
        }
    }

    @Test fun failingBlockEmitsNothingAndIsSticky() {
        val plain = patternBytes(3 * 65536)
        val cipher = ContentCipher.encrypt(keys, plain.stream()).readAllAndClose()
        val bad = cipher.copyOf().also { it[32 + 65552 + 100] = (it[32 + 65552 + 100] + 1).toByte() }
        val stream = ContentCipher.decrypt(keys, bad.stream())
        val buf = ByteArray(200_000)
        var total = 0
        try {
            while (true) {
                val r = stream.read(buf, total, buf.size - total)
                if (r < 0) break
                total += r
            }
            fail("expected an authentication failure")
        } catch (e: CryptoException) {
            assertEquals(CryptoException.Kind.AuthenticationFailed, e.kind)
        }
        // Exactly the first (good) block was delivered; nothing of the tampered one.
        assertEquals(65536, total)
        assertArrayEquals(plain.copyOf(65536), buf.copyOf(total))
        assertCrypto(CryptoException.Kind.AuthenticationFailed) { stream.read() }
        assertEquals(0, stream.available())
        stream.close()
    }

    @Test fun wrongKeyFailsAuthentication() {
        val cipher = ContentCipher.encrypt(keys, patternBytes(100).stream()).readAllAndClose()
        assertCrypto(CryptoException.Kind.AuthenticationFailed) {
            ContentCipher.decrypt(zeroKeys(), cipher.stream()).readAllAndClose()
        }
    }

    @Test fun truncationAtBlockBoundaries() {
        val cipher = ContentCipher.encrypt(keys, patternBytes(65536 + 100).stream()).readAllAndClose()
        // Cutting exactly after a whole block is indistinguishable from a shorter file (as in rclone).
        assertEquals(65536, ContentCipher.decrypt(keys, cipher.copyOf(32 + 65552).stream()).readAllAndClose().size)
        assertCrypto(CryptoException.Kind.Truncated) {
            ContentCipher.decrypt(keys, cipher.copyOf(32 + 65552 + 10).stream()).readAllAndClose()
        }
        assertCrypto(CryptoException.Kind.AuthenticationFailed) {
            ContentCipher.decrypt(keys, cipher.copyOf(cipher.size - 1).stream()).readAllAndClose()
        }
        assertCrypto(CryptoException.Kind.AuthenticationFailed) {
            ContentCipher.decrypt(keys, cipher.copyOf(32 + 1000).stream()).readAllAndClose()
        }
    }

    @Test fun inputStreamContract() {
        val plain = patternBytes(70_000)
        val cipher = ContentCipher.encrypt(keys, plain.stream()).readAllAndClose()
        val source = Trickle(cipher.stream(), 4096)
        val s = ContentCipher.decrypt(keys, source)
        assertEquals(0, s.available()) // lazy: nothing read yet
        assertEquals(0, s.read(ByteArray(4), 0, 0))
        assertEquals(plain[0].toInt() and 0xFF, s.read())
        assertEquals(65535, s.available())
        assertEquals(65535L, s.skip(65535))
        assertEquals(10L, s.skip(10))
        val rest = ByteArray(100_000)
        var total = 0
        while (true) {
            val r = s.read(rest, total, rest.size - total)
            if (r < 0) break
            assertTrue(r > 0)
            total += r
        }
        assertArrayEquals(plain.copyOfRange(65546, 70_000), rest.copyOf(total))
        assertEquals(-1, s.read())
        assertEquals(-1, s.read(rest, 0, 10))
        assertEquals(0L, s.skip(10))
        s.close()
        assertTrue(source.closed)
        s.close() // idempotent
        try {
            s.read()
            fail("read after close")
        } catch (_: IOException) {
        }
        try {
            ContentCipher.decrypt(keys, cipher.stream()).read(ByteArray(4), 2, 3)
            fail("bad bounds")
        } catch (_: IndexOutOfBoundsException) {
        }
    }

    @Test fun encryptStreamContractAndClose() {
        val source = Trickle(ByteArrayInputStream(patternBytes(10)), 3)
        val s = ContentCipher.encrypt(keys, source)
        assertEquals(32, s.available()) // header is ready without touching the source
        val header = ByteArray(32)
        assertEquals(32, s.read(header))
        assertEquals("RCLONE", String(header, 0, 6))
        assertEquals(26, s.readBytes().size)
        s.close()
        assertTrue(source.closed)
    }

    @Test fun underlyingErrorsPropagateUnchanged() {
        val cipher = ContentCipher.encrypt(keys, patternBytes(65536 * 2).stream()).readAllAndClose()
        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("network down")
        }
        val s = ContentCipher.decrypt(keys, SequenceInputStream(cipher.copyOf(32 + 65552).stream(), failing))
        assertEquals(65536, s.readNBytes(65536).size)
        try {
            s.read()
            fail()
        } catch (e: IOException) {
            assertFalse(e is CryptoException)
            assertEquals("network down", e.message)
        }
    }

    @Test fun headerOnlyAndEmptyBlocks() {
        val empty = ContentCipher.encrypt(keys, ByteArray(0).stream()).readAllAndClose()
        assertEquals(32, empty.size)
        assertEquals(0, ContentCipher.decrypt(keys, empty.stream()).readAllAndClose().size)
        assertEquals(-1, ContentCipher.decryptBlocks(keys, ByteArray(24), 7, ByteArray(0).stream()).read())
    }

    @Test fun keysAfterDestroyThrow() {
        val k = VaultKeys.fromBytes(ByteArray(80) { 1 })
        assertArrayEquals(ByteArray(80) { 1 }, k.toBytes())
        val names = NameCipher(k, NameEncryption.Standard, true)
        val encrypted = names.encryptFileName("a.txt")
        k.destroy()
        assertTrue(k.isDestroyed)
        try {
            ContentCipher.encrypt(k, ByteArray(1).stream())
            fail()
        } catch (_: IllegalStateException) {
        }
        // A NameCipher built before destroy() keeps working with its own copy.
        assertEquals("a.txt", names.decryptFileName(encrypted))
    }

    @Test fun deriveRejectsEmptyPasswordAndUsesDefaultSalt() {
        try {
            VaultKeys.derive("", "salt")
            fail()
        } catch (_: IllegalArgumentException) {
        }
        val explicitDefault = VaultKeys.derive("pw", "")
        val other = VaultKeys.derive("pw", "x")
        assertFalse(explicitDefault.toBytes().contentEquals(other.toBytes()))
        assertNull(ContentCipher.decryptedSize(31))
    }

    @Test fun deriveTiming() {
        VaultKeys.derive("warm-up", "s")
        val t = System.nanoTime()
        VaultKeys.derive("correct horse battery staple", "0123456789abcdef")
        val ms = (System.nanoTime() - t) / 1_000_000
        println("scrypt N=16384 r=8 p=1 on the JVM: $ms ms")
        assertTrue(ms < 5000)
    }
}
