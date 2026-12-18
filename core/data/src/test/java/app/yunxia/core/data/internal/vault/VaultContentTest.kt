package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.ContentCipher
import app.yunxia.core.crypto.CryptoException
import app.yunxia.core.crypto.NameCipher
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.internal.error.ErrorMapper
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.ListPage
import app.yunxia.core.oss.ObjectEntry
import app.yunxia.core.oss.OssGateway
import app.yunxia.core.oss.StorageClass
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import kotlin.random.Random

class VaultContentTest {
    @get:Rule val dir = TemporaryFolder()

    private val keys: VaultKeys by lazy { VaultKeys.derive("correct horse battery staple", "salt1234salt1234") }
    private val obj = CipherObject("acc", BUCKET, "v/f.x")

    private fun encrypt(plain: ByteArray, k: VaultKeys = keys) = ContentCipher.encrypt(k, plain.inputStream()).use { it.readBytes() }

    /** Serves ranges of [bytes] like OSS does for a ranged GET. */
    private class ArrayFetcher(var bytes: ByteArray) : CipherFetcher {
        val requests = mutableListOf<LongRange>()
        override fun open(obj: CipherObject, offset: Long, endInclusive: Long): CipherRange {
            requests += offset..endInclusive
            val end = minOf(endInclusive, bytes.size - 1L)
            return CipherRange(ByteArrayInputStream(bytes, offset.toInt(), (end - offset + 1).toInt()), bytes.size.toLong())
        }
    }

    // ---------- marker ----------

    @Test fun markerRoundTripAndCheck() {
        val marker = VaultMarker.create(keys, NameEncryption.Standard, true, "salt1234salt1234")
        val json = marker.encode().decodeToString()
        assertTrue(json.contains("\"format\":\"rclone-crypt\""))
        assertTrue(json.contains("\"nameEncryption\":\"standard\""))
        assertTrue(json.contains("\"filenameEncoding\":\"base32\""))
        assertFalse(json.contains("correct horse"))
        val decoded = VaultMarker.decode(json.encodeToByteArray())
        assertEquals(marker, decoded)
        assertEquals(true, decoded.verify(keys))
        assertEquals(false, decoded.verify(VaultKeys.derive("wrong password here!", "salt1234salt1234")))
        assertNull(decoded.copy(check = null).verify(keys))
    }

    @Test fun markerCheckBindsNameSettings() {
        val marker = VaultMarker.create(keys, NameEncryption.Standard, true, "salt1234salt1234")
        // Someone with write access edits the plaintext JSON to weaken name encryption but keeps the check.
        assertEquals(false, marker.copy(nameEncryption = NameEncryption.Off, encryptDirectoryNames = false).verify(keys))
        assertEquals(false, marker.copy(encryptDirectoryNames = false).verify(keys))
        val off = VaultMarker.create(keys, NameEncryption.Off, true, "salt1234salt1234")
        assertFalse(off.encryptDirectoryNames)
        assertEquals(true, off.verify(keys))
        assertEquals(false, off.copy(nameEncryption = NameEncryption.Standard, encryptDirectoryNames = true).verify(keys))
        // Legacy checks without settings only count for the strongest settings.
        val legacy = ContentCipher.encrypt(keys, VaultMarker.CHECK_TEXT.encodeToByteArray().inputStream()).use { it.readBytes() }
        assertEquals(true, VaultMarker(NameEncryption.Standard, true, "s", legacy).verify(keys))
        assertEquals(false, VaultMarker(NameEncryption.Off, false, "s", legacy).verify(keys))
        assertEquals(false, VaultMarker(NameEncryption.Standard, false, "s", legacy).verify(keys))
        // A record recognises its own marker regardless of how "dirs" is spelled for Off.
        val rec = newVaultRecord("acc", Location(BUCKET, "v/"), NameEncryption.Off, true, "salt1234salt1234", false)
        assertTrue(rec.sameSettings(VaultMarker(NameEncryption.Off, true, "salt1234salt1234", null)))
        assertFalse(rec.sameSettings(VaultMarker(NameEncryption.Standard, true, "salt1234salt1234", null)))
    }

    @Test fun markerRejectsForeignAndNewerFormats() {
        assertThrows(VaultMarker.Invalid::class.java) { VaultMarker.decode("hello".encodeToByteArray()) }
        assertThrows(VaultMarker.Invalid::class.java) { VaultMarker.decode("""{"format":"other","version":1}""".encodeToByteArray()) }
        val newer = assertThrows(VaultMarker.Invalid::class.java) {
            VaultMarker.decode("""{"format":"rclone-crypt","version":2,"salt":"s"}""".encodeToByteArray())
        }
        assertTrue(newer.newerVersion)
        val obfuscate = assertThrows(VaultMarker.Invalid::class.java) {
            VaultMarker.decode("""{"format":"rclone-crypt","version":1,"nameEncryption":"obfuscate","salt":"s"}""".encodeToByteArray())
        }
        assertTrue(obfuscate.newerVersion)
        val off = VaultMarker.decode("""{"format":"rclone-crypt","version":1,"nameEncryption":"off","directoryNameEncryption":true,"salt":"s","extra":1}""".encodeToByteArray())
        assertEquals(NameEncryption.Off, off.nameEncryption)
        assertFalse(off.encryptDirectoryNames)
    }

    // ---------- listing ----------

    private fun entry(key: String, size: Long) = ObjectEntry(key, size, 1000, "etag-$key", StorageClass.Standard)

    @Test fun mixedListingShowsPlainObjectsAsPlainItems() {
        val paths = VaultPaths("v/", FakeNames)
        val location = Location(BUCKET, "v/相册/")
        val objectPrefix = paths.objectKey(location.prefix)
        val page = ListPage(
            folders = listOf(objectPrefix + "d.6202/", objectPrefix + "plainfolder/"),
            objects = listOf(
                entry(objectPrefix, 0), // folder marker
                entry(objectPrefix + "f.gpj.a", ContentCipher.encryptedSize(1000)),
                entry(objectPrefix + "readme.txt", 50), // put there by the OSS console
                entry(objectPrefix + "f.nib.b", 33), // decryptable name, impossible size: plain
            ),
            nextContinuationToken = "next",
        )
        val result = VaultListing.page(location, objectPrefix, paths, page)
        assertEquals(3, result.undecryptableCount)
        assertTrue(result.hasFolderMarker)
        assertEquals("next", result.nextToken)
        val byName = result.items.associateBy { it.name }
        assertEquals(setOf("2026", "plainfolder", "a.jpg", "readme.txt", "f.nib.b"), byName.keys)

        val folder = byName.getValue("2026") as FileItem.Folder
        assertEquals(Location(BUCKET, "v/相册/2026/"), folder.location)
        assertTrue(folder.encrypted)
        val plainFolder = byName.getValue("plainfolder") as FileItem.Folder
        assertFalse(plainFolder.encrypted)
        assertEquals(Location(BUCKET, "v/相册/plainfolder/"), plainFolder.location)

        val file = byName.getValue("a.jpg") as FileItem.File
        assertEquals("v/相册/a.jpg", file.key)
        assertEquals(1000L, file.size)
        assertEquals(FileKind.Image, file.kind)
        assertTrue(file.encrypted)
        val plain = byName.getValue("readme.txt") as FileItem.File
        assertFalse(plain.encrypted)
        assertEquals(50L, plain.size)
        assertEquals(FileKind.Text, plain.kind)

        // What the listing learned resolves plain items to their own objects; new names stay encrypted.
        assertEquals(objectPrefix + "readme.txt", paths.objectKey("v/相册/readme.txt"))
        assertFalse(paths.isEncrypted("v/相册/readme.txt"))
        assertEquals(objectPrefix + "plainfolder/f.txt.x", paths.objectKey("v/相册/plainfolder/x.txt"))
        assertEquals(objectPrefix + "f.nib.b", paths.objectKey("v/相册/f.nib.b"))
        assertTrue(paths.isEncrypted("v/相册/a.jpg"))
        assertEquals(objectPrefix + "f.txt.wen", paths.objectKey("v/相册/new.txt"))
        assertEquals(objectPrefix + "readme.txt", paths.objectKey("v/相册/readme.txt", rawLast = true))
        assertEquals(objectPrefix + "f.txt.emdaer", paths.objectKey("v/相册/readme.txt", rawLast = false))
    }

    @Test fun encryptedWinsOnNameCollision() {
        val paths = VaultPaths("v/", FakeNames)
        paths.raw.add("v/a.jpg") // learned earlier, before an encrypted a.jpg was uploaded
        val page = ListPage(
            folders = listOf("v/d.x/", "v/x/"),
            objects = listOf(entry("v/a.jpg", 10), entry("v/f.gpj.a", ContentCipher.encryptedSize(5))),
            nextContinuationToken = null,
        )
        val result = VaultListing.page(Location(BUCKET, "v/"), "v/", paths, page)
        assertEquals(listOf("x", "a.jpg"), result.items.map { it.name })
        assertTrue(result.items.all { (it as? FileItem.File)?.encrypted ?: (it as FileItem.Folder).encrypted })
        assertEquals(0, result.undecryptableCount)
        assertEquals("v/f.gpj.a", paths.objectKey("v/a.jpg"))
        assertEquals("v/d.x/", paths.objectKey("v/x/"))
    }

    @Test fun plainFoldersUnderEncryptedOnesAndBack() {
        val paths = VaultPaths("v/", FakeNames)
        // Learn from a search (recursive listing) of mixed objects.
        val entries = listOf(
            entry("v/d.cod/notes/todo.md", 7),
            entry("v/d.cod/notes/f.txt.a", ContentCipher.encryptedSize(3)),
            entry("v/plain.bin", 5),
        )
        val items = VaultListing.search(Location(BUCKET, "v/"), "", paths, entries)
        val keys = items.map { (it as FileItem.File).key to it.encrypted }.toMap()
        assertEquals(mapOf("v/doc/notes/todo.md" to false, "v/doc/notes/a.txt" to true, "v/plain.bin" to false), keys)
        assertEquals("v/d.cod/notes/todo.md", paths.objectKey("v/doc/notes/todo.md"))
        assertEquals("v/d.cod/notes/f.txt.a", paths.objectKey("v/doc/notes/a.txt"))
        // Uploads into the plain folder still encrypt the file name.
        assertEquals("v/d.cod/notes/f.gpj.wen", paths.objectKey("v/doc/notes/") + paths.encryptedFileName("new.jpg"))
        assertEquals("v/d.cod/notes/", paths.objectKey("v/doc/notes/"))
        // A brand-new folder name is encrypted even next to plain ones.
        assertEquals("v/d.cod/d.wen/", paths.objectKey("v/doc/new/"))
    }

    @Test fun lockForgetsWhatWasLearned() {
        val vault = record(rootPrefix = "v/")
        val session = VaultSession { _, _ -> FakeNames }
        session.unlock(vault, testKeys())
        session.paths(vault)!!.raw.add("v/readme.txt")
        assertEquals("v/readme.txt", session.paths(vault)!!.objectKey("v/readme.txt"))
        session.lock(vault.id)
        session.unlock(vault, testKeys())
        assertEquals("v/f.txt.emdaer", session.paths(vault)!!.objectKey("v/readme.txt"))
    }

    @Test fun serverSourceFallsBackToPlainObjectAndChecksMagic() {
        val plainBytes = "hello from the OSS console".encodeToByteArray()
        val cipher = encrypt(Random(2).nextBytes(100))
        val objects = mapOf("v/f.txt.a" to cipher, "v/a.txt" to plainBytes, "v/f.txt.fake" to plainBytes)
        val fetcher = CipherFetcher { o, offset, end ->
            val bytes = objects[o.key] ?: throw app.yunxia.core.oss.OssException(app.yunxia.core.oss.OssErrorKind.NoSuchKey)
            val last = minOf(end, bytes.size - 1L)
            CipherRange(ByteArrayInputStream(bytes, offset.toInt(), (last - offset + 1).toInt()), bytes.size.toLong())
        }
        val vault = record(rootPrefix = "v/")
        val m = manager(dir.root, vault)
        m.session.unlock(vault, VaultKeys.fromBytes(keys.toBytes()))
        val source = VaultPlainSource(m, PlainRangeReader(fetcher), fetcher)

        val encrypted = ServedObject("acc", BUCKET, "v/f.txt.a", vault.id, "a.txt", rawKey = "v/a.txt")
        val stat = source.stat(encrypted)
        assertEquals(100L, stat.size)
        assertEquals(100, source.open(encrypted, stat, 0, 99).use { it.readBytes() }.size)

        val missing = ServedObject("acc", BUCKET, "v/f.txt.b", vault.id, "b.txt", rawKey = "v/a.txt")
        val plainStat = source.stat(missing)
        assertTrue(plainStat is PassthroughStat)
        assertArrayEquals(plainBytes, source.open(missing, plainStat, 0, plainStat.size - 1).use { it.readBytes() })
        assertEquals("v/a.txt", m.paths(vault)!!.objectKey("v/a.txt")) // learned

        // Supposed to be encrypted but isn't: never served as garbage.
        val fake = ServedObject("acc", BUCKET, "v/f.txt.fake", vault.id, "fake.txt", rawKey = "v/fake.txt")
        assertEquals(CryptoException.Kind.BadHeader, assertThrows(CryptoException::class.java) { source.stat(fake) }.kind)
        // No fallback configured: the miss is reported.
        assertThrows(app.yunxia.core.oss.OssException::class.java) { source.stat(missing.copy(rawKey = null)) }
    }

    @Test fun rootListingSkipsMarker() {
        val paths = VaultPaths("v/", FakeNames)
        val page = ListPage(emptyList(), listOf(entry("v/.yunxia-vault", 300), entry("v/f.txt.a", 32)), null)
        val result = VaultListing.page(Location(BUCKET, "v/"), "v/", paths, page)
        assertEquals(0, result.undecryptableCount)
        assertEquals(listOf("a.txt"), result.items.map { it.name })
        assertEquals(0L, (result.items[0] as FileItem.File).size) // 32 bytes: an empty file
    }

    @Test fun searchMatchesPlaintextRelativePaths() {
        val paths = VaultPaths("v/", FakeNames)
        val entries = listOf(
            entry("v/.yunxia-vault", 300),
            entry(paths.objectKey("v/相册/"), 0),
            entry(paths.objectKey("v/相册/2026/a.jpg"), 58),
            entry(paths.objectKey("v/相片.png"), 58),
            entry(paths.objectKey("v/docs/相册.md"), 58),
            entry("v/garbage", 58),
        )
        val root = Location(BUCKET, "v/")
        val names = VaultListing.search(root, "相", paths, entries).map { (it as? FileItem.File)?.key ?: (it as FileItem.Folder).location.prefix }
        assertEquals(listOf("v/相册/", "v/相册/2026/a.jpg", "v/相片.png"), names)
        val sub = VaultListing.search(Location(BUCKET, "v/相册/"), "2026/", paths, entries)
        assertEquals(listOf("v/相册/2026/a.jpg"), sub.map { (it as FileItem.File).key })
    }

    // ---------- random access ----------

    @Test fun rangesAcrossBlocksDecryptAndFetchOnlyNeededBlocks() {
        val plain = Random(7).nextBytes(200_000)
        val fetcher = ArrayFetcher(encrypt(plain))
        val reader = PlainRangeReader(fetcher)
        val stat = reader.stat(obj)
        assertEquals(plain.size.toLong(), stat.size)
        for ((start, end) in listOf(0L to 9L, 65_530L to 65_545L, 131_072L to 199_999L, 199_999L to 199_999L, 0L to 199_999L)) {
            fetcher.requests.clear()
            val got = reader.open(keys, obj, stat, start, end).use { it.readBytes() }
            assertArrayEquals("range $start-$end", plain.copyOfRange(start.toInt(), end.toInt() + 1), got)
            val first = ContentCipher.blockIndexOf(start)
            assertEquals(ContentCipher.cipherOffsetOfBlock(first), fetcher.requests.single().first)
        }
    }

    @Test fun tamperedBlockFailsInsteadOfReturningBytes() {
        val plain = Random(8).nextBytes(150_000)
        val cipher = encrypt(plain)
        cipher[ContentCipher.cipherOffsetOfBlock(1).toInt() + 100] = (cipher[ContentCipher.cipherOffsetOfBlock(1).toInt() + 100].toInt() xor 1).toByte()
        val reader = PlainRangeReader(ArrayFetcher(cipher))
        val stat = reader.stat(obj)
        // Block 0 is fine…
        assertArrayEquals(plain.copyOfRange(0, 10), reader.open(keys, obj, stat, 0, 9).use { it.readBytes() })
        // …block 1 is not, and nothing of it comes out.
        val e = assertThrows(CryptoException::class.java) { reader.open(keys, obj, stat, 70_000, 70_010).use { it.readBytes() } }
        assertEquals(ErrorKind.Tampered, ErrorMapper.map(e).kind)
        assertFalse(ErrorMapper.map(e).retryable)
    }

    @Test fun notACryptFile() {
        val reader = PlainRangeReader(ArrayFetcher("just some plain text, definitely not encrypted".encodeToByteArray()))
        assertThrows(CryptoException::class.java) { reader.stat(obj) }
    }

    // ---------- verifying a password against content ----------

    @Test fun verifyContentAcceptsRightKeysAndRejectsWrongOnes() {
        val names = CipherNames(NameCipher(keys, NameEncryption.Standard, true))
        val paths = VaultPaths("v/", names)
        val cipher = encrypt(Random(1).nextBytes(1000))
        val objects = listOf(
            "v/.yunxia-vault" to 300L,
            paths.objectKey("v/a.jpg") to cipher.size.toLong(),
            paths.objectKey("v/empty.txt") to 32L,
        )
        val read: (String, Long) -> Unit = { _, _ ->
            val r = PlainRangeReader(ArrayFetcher(cipher))
            r.open(keys, obj, r.stat(obj), 0, 999).use { it.readBytes() }
        }
        assertEquals(true, verifyVaultContent(paths, NameEncryption.Standard, objects, read))
        assertNull(verifyVaultContent(paths, NameEncryption.Standard, listOf("v/.yunxia-vault" to 300L, "v/" to 0L), read))

        val wrongKeys = VaultKeys.derive("another password 123", "salt1234salt1234")
        val wrongPaths = VaultPaths("v/", CipherNames(NameCipher(wrongKeys, NameEncryption.Standard, true)))
        assertEquals(false, verifyVaultContent(wrongPaths, NameEncryption.Standard, objects, read))
        // Off mode: names say nothing, content decides.
        val offPaths = VaultPaths("v/", CipherNames(NameCipher(wrongKeys, NameEncryption.Off, false)))
        val wrongRead: (String, Long) -> Unit = { _, _ ->
            val r = PlainRangeReader(ArrayFetcher(cipher))
            r.open(wrongKeys, obj, r.stat(obj), 0, 999).use { it.readBytes() }
        }
        assertEquals(false, verifyVaultContent(offPaths, NameEncryption.Off, listOf("v/a.jpg.bin" to cipher.size.toLong()), wrongRead))
        assertEquals(true, verifyVaultContent(offPaths, NameEncryption.Off, listOf("v/a.jpg.bin" to cipher.size.toLong()), read))
        // A marker claiming "off" over standard-encrypted names: no name fits Off, so it is not this vault.
        assertEquals(false, verifyVaultContent(offPaths, NameEncryption.Off, objects, read))
        // Nothing that could be rclone crypt at all.
        assertEquals(false, verifyVaultContent(paths, NameEncryption.Standard, listOf("v/notes.txt" to 10L), read))
    }

    // ---------- creating ----------

    @Test fun rootRules() {
        assertEquals(Location(BUCKET, "a/b/"), normalizeRoot(Location(BUCKET, "a/b")))
        assertEquals(ErrorKind.NotSupported, assertThrows(AppException::class.java) { normalizeRoot(Location(BUCKET, "")) }.error.kind)
        val m = manager(dir.root, record(rootPrefix = "a/v/"))
        requireFreeRoot(m, "acc", Location(BUCKET, "a/w/"))
        requireFreeRoot(m, "other", Location(BUCKET, "a/v/x/"))
        assertThrows(AppException::class.java) { requireFreeRoot(m, "acc", Location(BUCKET, "a/v/x/")) }
        assertThrows(AppException::class.java) { requireFreeRoot(m, "acc", Location(BUCKET, "a/")) }
        assertThrows(AppException::class.java) { requireFreeRoot(m, "acc", Location(BUCKET, "a/v/")) }
        requireFreeRoot(m, "acc", Location(BUCKET, "a/v/"), allowSameRoot = true)
    }

    @Test fun onlyEmptyFoldersBecomeVaults() = runBlocking {
        fun gateway(vararg keys: String): OssGateway = object : OssGateway by unsupportedGateway() {
            override suspend fun listObjects(bucket: BucketRef, prefix: String, delimiter: String?, continuationToken: String?, maxKeys: Int) =
                ListPage(emptyList(), keys.map { ObjectEntry(it, 0, null, null, StorageClass.Standard) }.take(maxKeys), null)
        }
        val root = Location(BUCKET, "v/")
        requireEmptyFolder(gateway(), root)
        requireEmptyFolder(gateway("v/"), root)
        val e = assertThrows(AppException::class.java) { runBlocking { requireEmptyFolder(gateway("v/", "v/a.jpg"), root) } }
        assertEquals(ErrorKind.AlreadyExists, e.error.kind)
    }

    @Test fun recoveryCardHasEverythingRcloneNeeds() {
        val card = recoveryCard(record(rootPrefix = "backup/私密/"), "k7mq-x2fp-9tzr-hw4c-n8ve-3bja")
        for (expected in listOf(
            "oss://photos/backup/私密/", "oss-cn-hangzhou.aliyuncs.com", "k7mq-x2fp-9tzr-hw4c-n8ve-3bja", "salt1234salt1234",
            "provider 选 Alibaba", "remote = oss:photos/backup/私密", "filename_encryption = standard",
            "directory_name_encryption = true", "password2", ".yunxia-vault",
        )) assertTrue(expected, card.contains(expected))
        assertFalse(card.contains("remote = oss:photos/backup/私密/"))
    }
}
