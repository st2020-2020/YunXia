package app.yunxia.core.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test vectors ported from rclone v1.76.1 `backend/crypt/cipher_test.go` (and `lib/version`). rclone's tests
 * use all-zero keys (its empty-password special case), hence [zeroKeys].
 */
class RcloneVectorsTest {
    private val standard = NameCipher(zeroKeys(), NameEncryption.Standard, encryptDirectoryNames = true)
    private val standardPlainDirs = NameCipher(zeroKeys(), NameEncryption.Standard, encryptDirectoryNames = false)
    private val off = NameCipher(zeroKeys(), NameEncryption.Off, encryptDirectoryNames = true)

    // TestEncodeFileNameBase32
    private val base32Cases = listOf(
        "" to "", "1" to "64", "12" to "64p0", "123" to "64p36", "1234" to "64p36d0", "12345" to "64p36d1l",
        "123456" to "64p36d1l6o", "1234567" to "64p36d1l6org", "12345678" to "64p36d1l6orjg",
        "123456789" to "64p36d1l6orjge8", "1234567890" to "64p36d1l6orjge9g", "12345678901" to "64p36d1l6orjge9g64",
        "123456789012" to "64p36d1l6orjge9g64p0", "1234567890123" to "64p36d1l6orjge9g64p36",
        "12345678901234" to "64p36d1l6orjge9g64p36d0", "123456789012345" to "64p36d1l6orjge9g64p36d1l",
        "1234567890123456" to "64p36d1l6orjge9g64p36d1l6o",
    )

    // TestEncryptSegmentBase32
    private val segmentCases = listOf(
        "1" to "p0e52nreeaj0a5ea7s64m4j72s",
        "12" to "l42g6771hnv3an9cgc8cr2n1ng",
        "123" to "qgm4avr35m5loi1th53ato71v0",
        "1234" to "8ivr2e9plj3c3esisjpdisikos",
        "12345" to "rh9vu63q3o29eqmj4bg6gg7s44",
        "123456" to "bn717l3alepn75b2fb2ejmi4b4",
        "1234567" to "n6bo9jmb1qe3b1ogtj5qkf19k8",
        "12345678" to "u9t24j7uaq94dh5q53m3s4t9ok",
        "123456789" to "37hn305g6j12d1g0kkrl7ekbs4",
        "1234567890" to "ot8d91eplaglb62k2b1trm2qv0",
        "12345678901" to "h168vvrgb53qnrtvvmb378qrcs",
        "123456789012" to "s3hsdf9e29ithrqbjqu01t8q2s",
        "1234567890123" to "cf3jimlv1q2oc553mv7s3mh3eo",
        "12345678901234" to "moq0uqdlqrblrc5pa5u5c7hq9g",
        "123456789012345" to "eeam3li4rnommi3a762h5n7meg",
        "1234567890123456" to "mijbj0frqf6ms7frcr6bd9h0env53jv96pjaaoirk7forcgpt70g",
    )

    @Test fun base32Encode() {
        for ((plain, encoded) in base32Cases) {
            assertEquals(plain, encoded, Base32Hex.encode(plain.toByteArray()))
            assertArrayEquals(plain, plain.toByteArray(), Base32Hex.decode(encoded))
            assertArrayEquals(plain, plain.toByteArray(), Base32Hex.decode(encoded.uppercase()))
        }
    }

    @Test fun base32DecodeRejectsBadInput() {
        for (bad in listOf("64=", "!", "hello=hello", "6", "64p", "64p36d", "w0", "64 p0")) {
            assertNull(bad, Base32Hex.decode(bad))
        }
    }

    @Test fun encryptSegment() {
        for ((plain, encrypted) in segmentCases) {
            assertEquals(plain, encrypted, standard.encryptFileName(plain))
            assertEquals(plain, encrypted, standard.encryptDirName(plain))
            assertEquals(encrypted, plain, standard.decryptFileName(encrypted))
            assertEquals(encrypted, plain, standard.decryptDirName(encrypted))
            // rclone upper-cases before decoding, so either case decrypts.
            assertEquals(encrypted, plain, standard.decryptFileName(encrypted.uppercase()))
        }
        assertEquals("", standard.encryptDirName(""))
    }

    @Test fun decryptSegmentErrors() {
        val cases = listOf(
            "64=",
            "!",
            "a".repeat(3328), // ErrorTooLongAfterDecode
            Base32Hex.encode("a".toByteArray()), // ErrorNotAMultipleOfBlocksize
            Base32Hex.encode("123456789abcdef".toByteArray()), // ErrorNotAMultipleOfBlocksize
            Base32Hex.encode("123456789abcdef0".toByteArray()), // pkcs7.ErrorPaddingTooLong
        )
        for (bad in cases) {
            assertNull(bad.take(40), standard.decryptFileName(bad))
            assertNull(bad.take(40), standard.decryptDirName(bad))
        }
    }

    @Test fun standardEncryptFileName() {
        // TestStandardEncryptFileNameBase32, directory names encrypted
        val withDirs = listOf(
            "1" to "p0e52nreeaj0a5ea7s64m4j72s",
            "1/12" to "p0e52nreeaj0a5ea7s64m4j72s/l42g6771hnv3an9cgc8cr2n1ng",
            "1/12/123" to "p0e52nreeaj0a5ea7s64m4j72s/l42g6771hnv3an9cgc8cr2n1ng/qgm4avr35m5loi1th53ato71v0",
            "1-v2001-02-03-040506-123" to "p0e52nreeaj0a5ea7s64m4j72s-v2001-02-03-040506-123",
            "1/12-v2001-02-03-040506-123" to "p0e52nreeaj0a5ea7s64m4j72s/l42g6771hnv3an9cgc8cr2n1ng-v2001-02-03-040506-123",
        )
        for ((plain, encrypted) in withDirs) {
            assertEquals(plain, encrypted, standard.encryptPath(plain))
            assertEquals(encrypted, plain, standard.decryptPath(encrypted))
        }
        // directory_name_encryption = false
        val plainDirs = listOf(
            "1" to "p0e52nreeaj0a5ea7s64m4j72s",
            "1/12" to "1/l42g6771hnv3an9cgc8cr2n1ng",
            "1/12/123" to "1/12/qgm4avr35m5loi1th53ato71v0",
            "1-v2001-02-03-040506-123" to "p0e52nreeaj0a5ea7s64m4j72s-v2001-02-03-040506-123",
            "1/12-v2001-02-03-040506-123" to "1/l42g6771hnv3an9cgc8cr2n1ng-v2001-02-03-040506-123",
        )
        for ((plain, encrypted) in plainDirs) {
            assertEquals(plain, encrypted, standardPlainDirs.encryptPath(plain))
            assertEquals(encrypted, plain, standardPlainDirs.decryptPath(encrypted))
        }
    }

    @Test fun standardDecryptFileNameRejectsExtraCharacter() {
        // testStandardDecryptFileName: prefixing encode("1") makes the length not a multiple of the block size.
        val prefix = Base32Hex.encode("1".toByteArray())
        for (encrypted in listOf(
            "p0e52nreeaj0a5ea7s64m4j72s",
            "p0e52nreeaj0a5ea7s64m4j72s/l42g6771hnv3an9cgc8cr2n1ng",
        )) {
            assertNull(standard.decryptPath(prefix + encrypted))
        }
        // From the commented-out table in TestStandardDecryptDirName: a damaged middle segment.
        assertNull(standard.decryptPath("p0e52nreeaj0a5ea7s64m4j72s/l42g6771hnv3an9cgc8cr2n1/qgm4avr35m5loi1th53ato71v0"))
        assertEquals("1/12", standard.decryptPath("p0e52nreeAJ0A5EA7S64M4J72S/L42G6771HNv3an9cgc8cr2n1ng"))
    }

    @Test fun plainDirsLeaveDirectoryNamesAlone() {
        // testStandardDecryptDirName with dirNameEncrypt=false
        assertEquals("p0e52nreeaj0a5ea7s64m4j72s", standardPlainDirs.decryptDirName("p0e52nreeaj0a5ea7s64m4j72s"))
        assertEquals("1", standardPlainDirs.decryptDirName("1"))
        assertEquals("1", standardPlainDirs.encryptDirName("1"))
    }

    @Test fun offMode() {
        // TestNonStandardEncryptFileName / TestNonStandardDecryptFileName / TestNonStandardDecryptDirName
        assertEquals("1/12/123.bin", off.encryptPath("1/12/123"))
        assertEquals("1/12/123", off.decryptPath("1/12/123.bin"))
        assertNull(off.decryptPath("1/12/123.bix"))
        assertNull(off.decryptFileName(".bin"))
        assertEquals("1/12/123-v2001-02-03-040506-123", off.decryptPath("1/12/123-v2001-02-03-040506-123.bin"))
        assertEquals(
            "1/12/123-v1970-01-01-010101-123-v2001-02-03-040506-123",
            off.decryptPath("1/12/123-v1970-01-01-010101-123-v2001-02-03-040506-123.bin"),
        )
        assertEquals(
            "1/12/123-v1970-01-01-010101-123-v2001-02-03-040506-123.txt",
            off.decryptPath("1/12/123-v1970-01-01-010101-123-v2001-02-03-040506-123.txt.bin"),
        )
        // A name that is only a version is not a valid Off-mode name.
        assertNull(off.decryptFileName("-v2001-02-03-040506-123.bin"))
        assertEquals("123.bin", off.decryptDirName("123.bin"))
        assertEquals(".bin", off.decryptDirName(".bin"))
        assertEquals("a b", off.encryptDirName("a b"))
    }

    @Test fun encDecMatches() {
        for (cipher in listOf(standard, standardPlainDirs, off)) {
            assertEquals("1/2/3/4", cipher.decryptPath(cipher.encryptPath("1/2/3/4")))
            assertEquals("a/b/", cipher.decryptPath(cipher.encryptPath("a/b/")))
            assertEquals("a//b", cipher.decryptPath(cipher.encryptPath("a//b")))
        }
    }

    @Test fun versionedDirName() {
        // TestVersionedDirName (standard mode)
        val dir = "dir-v2001-02-03-040506-123"
        val encryptedDir = standard.encryptDirName(dir)
        val encryptedFile = standard.encryptPath("$dir/file.txt")
        assertEquals(encryptedDir, encryptedFile.substringBeforeLast('/'))
        assertEquals(dir, standard.decryptDirName(encryptedDir))
        val encryptedAsFile = standard.encryptFileName(dir)
        assertNotEquals(encryptedDir, encryptedAsFile)
        assertTrue(encryptedAsFile.contains("-v2001-02-03-040506-123"))
        assertEquals(dir, standard.decryptFileName(encryptedAsFile))
        // legacy (pre-1.76) directory names in file form still decrypt
        assertEquals(dir, standard.decryptDirName(encryptedAsFile))
        assertNull(standard.decryptDirName("!!!-v2001-02-03-040506-123"))
    }

    @Test fun invalidVersionTimestampIsEncryptedWhole() {
        // Month 13 fails Go's time.Parse, so rclone encrypts the whole name.
        val name = "x-v2001-13-03-040506-123.jpg"
        val encrypted = standard.encryptFileName(name)
        assertTrue(encrypted.none { it == '-' || it == '.' })
        assertEquals(name, standard.decryptFileName(encrypted))
        // Version before the extension is kept in plain text.
        val versioned = standard.encryptFileName("photo-v2024-02-29-235959-999.jpg")
        assertTrue(versioned.endsWith("-v2024-02-29-235959-999"))
        assertEquals(standard.encryptFileName("photo.jpg"), versioned.removeSuffix("-v2024-02-29-235959-999"))
        assertEquals("photo-v2024-02-29-235959-999.jpg", standard.decryptFileName(versioned))
        // 2023 is not a leap year
        assertTrue(standard.encryptFileName("photo-v2023-02-29-235959-999.jpg").none { it == '-' })
    }

    @Test fun encryptedSize() {
        // TestEncryptedSize
        val cases = listOf(
            0L to 32L,
            1L to 32L + 16 + 1,
            65536L to 32L + 16 + 65536,
            65537L to 32L + 16 + 65536 + 16 + 1,
            (1L shl 20) to 32L + 16 * (16 + 65536),
            (1L shl 20) + 65535 to 32L + 16 * (16 + 65536) + 16 + 65535,
            (1L shl 30) to 32L + 16384L * (16 + 65536),
            (1L shl 40) + 1 to 32L + 16777216L * (16 + 65536) + 16 + 1,
        )
        for ((plain, cipher) in cases) {
            assertEquals("$plain", cipher, ContentCipher.encryptedSize(plain))
            assertEquals("$cipher", plain, ContentCipher.decryptedSize(cipher))
        }
    }

    @Test fun decryptedSizeErrors() {
        // TestDecryptedSize
        for (bad in listOf(0L, 1L, 7L, 32L + 1, 32L + 16, 32L + 16 + 65536 + 1, 32L + 16 + 65536 + 16, -1L)) {
            assertNull("$bad", ContentCipher.decryptedSize(bad))
        }
    }

    @Test fun nonceIncrement() {
        // TestNonceIncrement: n bytes of 0xFF then zeros -> n zeros then 0x01.
        for (n in 0..23) {
            val x = ByteArray(24).also { it.fill(0xFF.toByte(), 0, n) }
            val expected = ByteArray(24).also { if (n < 24) it[n] = 1 }
            Nonces.increment(x)
            assertArrayEquals("$n", expected, x)
        }
        val all = ByteArray(24) { 0xFF.toByte() }
        Nonces.increment(all)
        assertArrayEquals(ByteArray(24), all)
        val zero = ByteArray(24)
        Nonces.increment(zero)
        assertArrayEquals(ByteArray(24).also { it[0] = 1 }, zero)
    }

    @Test fun nonceAdd() {
        // TestNonceAdd
        val x1 = ByteArray(24)
        Nonces.add(x1, 1)
        assertArrayEquals(ByteArray(24).also { it[0] = 1 }, x1)
        for (n in 1..8) {
            val add = if (n == 8) -1L else (1L shl (8 * n)) - 1 // 0xFF.., n bytes
            val x = ByteArray(24).also { it.fill(0xFF.toByte(), 0, n) }
            Nonces.add(x, add)
            val expected = ByteArray(24).also {
                it[0] = 0xFE.toByte(); it.fill(0xFF.toByte(), 1, n); it[n] = 1
            }
            assertArrayEquals("$n", expected, x)
        }
        for (n in 9..24) {
            val x = ByteArray(24).also { it.fill(0xFF.toByte(), 0, n) }
            Nonces.add(x, -1L) // 0xFFFFFFFFFFFFFFFF
            val expected = ByteArray(24).also {
                it[0] = 0xFE.toByte(); it.fill(0xFF.toByte(), 1, 8); if (n < 24) it[n] = 1
            }
            assertArrayEquals("$n", expected, x)
        }
    }

    private val nonce123 = ByteArray(24) { (it + 1).toByte() }
    private val header = bytes(0x52, 0x43, 0x4c, 0x4f, 0x4e, 0x45, 0x00, 0x00) + nonce123
    private val file0 = header
    private val file1 = header + bytes(
        0x09, 0x5b, 0x44, 0x6c, 0xd6, 0x23, 0x7b, 0xbc, 0xb0, 0x8d, 0x09, 0xfb, 0x52, 0x4c, 0xe5, 0x65, 0xAA,
    )
    private val file16 = header + bytes(
        0xb9, 0xc4, 0x55, 0x2a, 0x27, 0x10, 0x06, 0x29, 0x18, 0x96, 0x0a, 0x3e, 0x60, 0x8c, 0x29, 0xb9,
        0xaa, 0x8a, 0x5e, 0x1e, 0x16, 0x5b, 0x6d, 0x07, 0x5d, 0xe4, 0xe9, 0xbb, 0x36, 0x7f, 0xd6, 0xd4,
    )
    private val plain16 = ByteArray(16) { (it + 1).toByte() }

    @Test fun encryptData() {
        // TestEncryptData
        val cases = listOf(ByteArray(0) to file0, bytes(1) to file1, plain16 to file16)
        for ((plain, expected) in cases) {
            val out = ContentCipher.encrypt(zeroKeys(), plain.stream(), nonce123).readAllAndClose()
            assertArrayEquals(expected, out)
            assertArrayEquals(plain, ContentCipher.decrypt(zeroKeys(), out.stream()).readAllAndClose())
        }
        assertArrayEquals(nonce123, ContentCipher.readHeader(file0))
    }

    @Test fun decrypterTruncation() {
        // TestDecrypterRead: truncating file16 at every point.
        for (i in 0 until file16.size - 1) {
            val read = { ContentCipher.decrypt(zeroKeys(), file16.copyOf(i).stream()).readAllAndClose() }
            when {
                i < 32 -> assertCrypto(CryptoException.Kind.BadHeader, "$i") { read() }
                i == 32 -> assertEquals(0, read().size)
                i <= 32 + 16 -> assertCrypto(CryptoException.Kind.Truncated, "$i") { read() }
                else -> assertCrypto(CryptoException.Kind.AuthenticationFailed, "$i") { read() }
            }
        }
    }

    @Test fun decrypterCorruption() {
        // TestDecrypterRead: no byte can be corrupted without an error.
        for (i in file16.indices) {
            val copy = file16.copyOf().also { it[i] = (it[i].toInt() xor 0xFF).toByte() }
            val kind = if (i < 8) CryptoException.Kind.BadHeader else CryptoException.Kind.AuthenticationFailed
            assertCrypto(kind, "$i") { ContentCipher.decrypt(zeroKeys(), copy.stream()).readAllAndClose() }
        }
    }

    @Test fun badMagic() {
        // TestNewDecrypter
        for (i in 0 until 8) {
            val copy = file0.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertCrypto(CryptoException.Kind.BadHeader) { ContentCipher.readHeader(copy) }
            assertCrypto(CryptoException.Kind.BadHeader) { ContentCipher.decrypt(zeroKeys(), copy.stream()).read() }
        }
        for (i in 0 until 32) {
            assertCrypto(CryptoException.Kind.BadHeader) { ContentCipher.readHeader(file0.copyOf(i)) }
        }
    }

    @Test fun keyDerivation() {
        // TestKey
        fun check(password: String, salt: String, data: ByteArray, name: ByteArray, tweak: ByteArray) {
            val keys = VaultKeys.derive(password, salt)
            assertArrayEquals(data, keys.dataKey)
            assertArrayEquals(name, keys.nameKey)
            assertArrayEquals(tweak, keys.nameTweak)
        }
        check(
            "potato", "",
            bytes(0x74, 0x55, 0xC7, 0x1A, 0xB1, 0x7C, 0x86, 0x5B, 0x84, 0x71, 0xF4, 0x7B, 0x79, 0xAC, 0xB0, 0x7E,
                0xB3, 0x1D, 0x56, 0x78, 0xB8, 0x0C, 0x7E, 0x2E, 0xAF, 0x4F, 0xC8, 0x06, 0x6A, 0x9E, 0xE4, 0x68),
            bytes(0x76, 0x5D, 0xA2, 0x7A, 0xB1, 0x5D, 0x77, 0xF9, 0x57, 0x96, 0x71, 0x1F, 0x7B, 0x93, 0xAD, 0x63,
                0xBB, 0xB4, 0x84, 0x07, 0x2E, 0x71, 0x80, 0xA8, 0xD1, 0x7A, 0x9B, 0xBE, 0xC1, 0x42, 0x70, 0xD0),
            bytes(0xC1, 0x8D, 0x59, 0x32, 0xF5, 0x5B, 0x28, 0x28, 0xC5, 0xE1, 0xE8, 0x72, 0x15, 0x52, 0x03, 0x10),
        )
        check(
            "Potato", "",
            bytes(0xAE, 0xEA, 0x6A, 0xD3, 0x47, 0xDF, 0x75, 0xB9, 0x63, 0xCE, 0x12, 0xF5, 0x76, 0x23, 0xE9, 0x46,
                0xD4, 0x2E, 0xD8, 0xBF, 0x3E, 0x92, 0x8B, 0x39, 0x24, 0x37, 0x94, 0x13, 0x3E, 0x5E, 0xF7, 0x5E),
            bytes(0x54, 0xF7, 0x02, 0x6E, 0x8A, 0xFC, 0x56, 0x0A, 0x86, 0x63, 0x6A, 0xAB, 0x2C, 0x9C, 0x51, 0x62,
                0xE5, 0x1A, 0x12, 0x23, 0x51, 0x83, 0x6E, 0xAF, 0x50, 0x42, 0x0F, 0x98, 0x1C, 0x86, 0x0A, 0x19),
            bytes(0xF8, 0xC1, 0xB6, 0x27, 0x2D, 0x52, 0x9B, 0x4A, 0x8F, 0xDA, 0xEB, 0x42, 0x4A, 0x28, 0xDD, 0xF3),
        )
        check(
            "potato", "sausage",
            bytes(0x8e, 0x9b, 0x6b, 0x99, 0xf8, 0x69, 0x4, 0x67, 0xa0, 0x71, 0xf9, 0xcb, 0x92, 0xd0, 0xaa, 0x78,
                0x7f, 0x8f, 0xf1, 0x78, 0xbe, 0xc9, 0x6f, 0x99, 0x9f, 0xd5, 0x20, 0x6e, 0x64, 0x4a, 0x1b, 0x50),
            bytes(0x3e, 0xa9, 0x5e, 0xf6, 0x81, 0x78, 0x2d, 0xc9, 0xd9, 0x95, 0x5d, 0x22, 0x5b, 0xfd, 0x44, 0x2c,
                0x6f, 0x5d, 0x68, 0x97, 0xb0, 0x29, 0x1, 0x5c, 0x6f, 0x46, 0x2e, 0x2a, 0x9d, 0xae, 0x2c, 0xe3),
            bytes(0xf1, 0x7f, 0xd7, 0x14, 0x1d, 0x65, 0x27, 0x4f, 0x36, 0x3f, 0xc2, 0xa0, 0x4d, 0xd2, 0x14, 0x8a),
        )
        check(
            "potato", "Sausage",
            bytes(0xda, 0x81, 0x8c, 0x67, 0xef, 0x11, 0xf, 0xc8, 0xd5, 0xc8, 0x62, 0x4b, 0x7f, 0xe2, 0x9e, 0x35,
                0x35, 0xb0, 0x8d, 0x79, 0x84, 0x89, 0xac, 0xcb, 0xa0, 0xff, 0x2, 0x72, 0x3, 0x1a, 0x5e, 0x64),
            bytes(0x2, 0x81, 0x7e, 0x7b, 0xea, 0x99, 0x81, 0x5a, 0xd0, 0x2d, 0xb9, 0x64, 0x48, 0xb0, 0x28, 0x27,
                0x7c, 0x20, 0xb4, 0xd4, 0xa4, 0x68, 0xad, 0x4e, 0x5c, 0x29, 0xf, 0x79, 0xef, 0xee, 0xdb, 0x3b),
            bytes(0x9a, 0xb5, 0xb, 0x3d, 0xcb, 0x60, 0x59, 0x55, 0xa5, 0x4d, 0xe6, 0xb6, 0x47, 0x3, 0x23, 0xe2),
        )
    }

    @Test fun encryptDecryptLargeWithAnyBufferSize() {
        // testEncryptDecrypt: random source through encrypter and decrypter, various read sizes.
        val size = 3_000_000
        val data = patternBytes(size)
        val nonce = ByteArray(24)
        val cipher = ContentCipher.encrypt(zeroKeys(), data.stream(), nonce).readAllAndClose()
        assertEquals(ContentCipher.encryptedSize(size.toLong()), cipher.size.toLong())
        for (bufSize in listOf(1, 32, 4096, 65536, 65537)) {
            val input = ContentCipher.decrypt(zeroKeys(), cipher.stream())
            val out = java.io.ByteArrayOutputStream(size)
            val buf = ByteArray(bufSize)
            var limit = if (bufSize == 1) 200_000 else Int.MAX_VALUE // single-byte reads are slow; sample a prefix
            while (limit > 0) {
                val n = input.read(buf, 0, minOf(buf.size, limit))
                if (n < 0) break
                out.write(buf, 0, n)
                limit -= n
            }
            input.close()
            val got = out.toByteArray()
            assertArrayEquals("bufSize=$bufSize", data.copyOf(got.size), got)
            if (bufSize != 1) assertEquals(size, got.size)
        }
    }
}
