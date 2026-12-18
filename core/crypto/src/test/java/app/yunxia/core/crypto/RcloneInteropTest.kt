package app.yunxia.core.crypto

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Files produced by the official rclone v1.76.1 binary (see `src/test/resources/rclone-interop/README.md`).
 * Proves byte-level compatibility of names, contents, sizes and random access with real rclone output.
 */
class RcloneInteropTest {
    private class Variant(
        val dir: String,
        val password: String,
        val salt: String,
        val mode: NameEncryption,
        val encryptDirs: Boolean,
    )

    private val variants = listOf(
        Variant("standard", "yunxia-interop-test", "s4ltV4lue-0123", NameEncryption.Standard, true),
        Variant("standard-plaindirs", "yunxia-interop-test", "s4ltV4lue-0123", NameEncryption.Standard, false),
        Variant("off", "yunxia-interop-test", "s4ltV4lue-0123", NameEncryption.Off, true),
        Variant("default-salt", "nosalt-password", "", NameEncryption.Standard, true),
    )

    private val keyCache = HashMap<Pair<String, String>, VaultKeys>()
    private fun keys(v: Variant) = keyCache.getOrPut(v.password to v.salt) { VaultKeys.derive(v.password, v.salt) }

    @Test fun fixturesArePresent() {
        val files = Fixtures.plainFiles()
        assertTrue(files.contains("相册/2026/照片 01.jpg"))
        assertEquals(6, files.size)
    }

    @Test fun namesMapExactlyToRcloneObjectKeys() {
        for (v in variants) {
            val names = NameCipher(keys(v), v.mode, v.encryptDirs)
            val root = File(Fixtures.root, v.dir)
            val expected = Fixtures.relativeFiles(root)
            val mapped = Fixtures.plainFiles().map { names.encryptPath(it) }.toSet()
            assertEquals(v.dir, expected, mapped)
            for (key in expected) {
                val plain = names.decryptPath(key)
                assertNotNull("${v.dir}/$key", plain)
                assertTrue("${v.dir}/$key -> $plain", File(Fixtures.plain, plain!!).isFile)
                assertEquals(key, names.encryptPath(plain))
            }
            // Folder paths (trailing slash) too.
            assertEquals("相册/2026/", names.decryptPath(names.encryptPath("相册/2026/")))
        }
    }

    @Test fun contentsDecryptAndSizesAgree() {
        for (v in variants) {
            val names = NameCipher(keys(v), v.mode, v.encryptDirs)
            for (rel in Fixtures.plainFiles()) {
                val plain = File(Fixtures.plain, rel).readBytes()
                val cipherFile = File(Fixtures.root, "${v.dir}/${names.encryptPath(rel)}")
                val cipher = cipherFile.readBytes()
                assertEquals(rel, plain.size.toLong(), ContentCipher.decryptedSize(cipher.size.toLong()))
                assertEquals(rel, cipher.size.toLong(), ContentCipher.encryptedSize(plain.size.toLong()))
                val decrypted = ContentCipher.decrypt(keys(v), cipherFile.inputStream()).readAllAndClose()
                assertArrayEquals("${v.dir}/$rel", plain, decrypted)
            }
        }
    }

    @Test fun reEncryptingWithTheFixtureNonceReproducesRcloneBytes() {
        for (v in variants) {
            val names = NameCipher(keys(v), v.mode, v.encryptDirs)
            for (rel in Fixtures.plainFiles()) {
                val cipher = File(Fixtures.root, "${v.dir}/${names.encryptPath(rel)}").readBytes()
                val nonce = ContentCipher.readHeader(cipher.copyOf(ContentCipher.HEADER_SIZE))
                val ours = ContentCipher.encrypt(keys(v), File(Fixtures.plain, rel).inputStream(), nonce)
                    .readAllAndClose()
                assertArrayEquals("${v.dir}/$rel", cipher, ours)
            }
        }
    }

    @Test fun randomAccessIntoRcloneFiles() {
        val v = variants[0]
        val names = NameCipher(keys(v), v.mode, v.encryptDirs)
        for (rel in listOf("block_plus_one.bin", "相册/2026/照片 01.jpg", "block.bin")) {
            val plain = File(Fixtures.plain, rel).readBytes()
            val cipher = File(Fixtures.root, "${v.dir}/${names.encryptPath(rel)}").readBytes()
            val nonce = ContentCipher.readHeader(cipher)
            for (offset in listOf(0, 1, 4096, 65535, 65536, 65537, 69_999, plain.size - 1).filter { it < plain.size }) {
                val block = ContentCipher.blockIndexOf(offset.toLong())
                val start = ContentCipher.cipherOffsetOfBlock(block).toInt()
                val stream = ContentCipher.decryptBlocks(keys(v), nonce, block, cipher.copyOfRange(start, cipher.size).stream())
                stream.skip(offset - block * ContentCipher.BLOCK_DATA_SIZE)
                assertArrayEquals("$rel@$offset", plain.copyOfRange(offset, plain.size), stream.readAllAndClose())
            }
        }
    }

    @Test fun tamperingAndTruncationAreDetected() {
        val v = variants[0]
        val names = NameCipher(keys(v), v.mode, v.encryptDirs)
        for (rel in Fixtures.plainFiles().filter { File(Fixtures.plain, it).length() > 0 }) {
            val cipher = File(Fixtures.root, "${v.dir}/${names.encryptPath(rel)}").readBytes()
            for (pos in listOf(8, 31, 32, 47, 48, cipher.size / 2, cipher.size - 1).distinct()) {
                val bad = cipher.copyOf().also { it[pos] = (it[pos].toInt() xor 0x01).toByte() }
                assertCrypto(CryptoException.Kind.AuthenticationFailed, "$rel flip@$pos") {
                    ContentCipher.decrypt(keys(v), bad.stream()).readAllAndClose()
                }
            }
            val bad = cipher.copyOf().also { it[0] = 'X'.code.toByte() }
            assertCrypto(CryptoException.Kind.BadHeader) { ContentCipher.decrypt(keys(v), bad.stream()).readAllAndClose() }
            for (cut in listOf(1, 16, 17)) {
                val cutSize = cipher.size - cut
                if (cutSize <= ContentCipher.HEADER_SIZE) continue
                // Dropping whole trailing blocks yields a valid shorter file: the format cannot detect it
                // (same in rclone); callers compare against the expected size instead.
                if ((cutSize - ContentCipher.HEADER_SIZE) % (ContentCipher.BLOCK_DATA_SIZE + 16) == 0) continue
                try {
                    ContentCipher.decrypt(keys(v), cipher.copyOf(cipher.size - cut).stream()).readAllAndClose()
                    throw AssertionError("$rel truncated by $cut decrypted")
                } catch (e: CryptoException) {
                    assertTrue(
                        "$rel cut $cut: ${e.kind}",
                        e.kind == CryptoException.Kind.Truncated || e.kind == CryptoException.Kind.AuthenticationFailed,
                    )
                }
            }
        }
    }

    @Test fun wrongPasswordOrSaltIsRejected() {
        val right = variants[0]
        val names = NameCipher(keys(right), right.mode, right.encryptDirs)
        val key = names.encryptPath("docs/readme.md")
        val cipher = File(Fixtures.root, "standard/$key").readBytes()
        for (wrong in listOf(VaultKeys.derive("yunxia-interop-tesT", right.salt), VaultKeys.derive(right.password, ""))) {
            assertCrypto(CryptoException.Kind.AuthenticationFailed) {
                ContentCipher.decrypt(wrong, cipher.stream()).readAllAndClose()
            }
            // Names under the wrong key almost always fail PKCS#7; at least they never round-trip.
            val wrongNames = NameCipher(wrong, NameEncryption.Standard, true)
            val decoded = wrongNames.decryptPath(key)
            assertTrue(decoded != "docs/readme.md")
        }
        // A plain file dropped into the vault by another tool is not a valid name.
        assertNull(names.decryptFileName("readme.md"))
        assertNull(names.decryptFileName(".yunxia-vault"))
    }
}
