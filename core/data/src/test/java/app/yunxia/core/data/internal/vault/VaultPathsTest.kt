package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.NameCipher
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.VaultKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultPathsTest {
    private val paths = VaultPaths("a/私密/", FakeNames)

    @Test fun rootMapsToItself() {
        assertEquals("a/私密/", paths.objectKey("a/私密/"))
        assertEquals("a/私密/", paths.plainKey("a/私密/"))
        assertEquals("a/私密/.yunxia-vault", paths.markerKey)
    }

    @Test fun filesAndNestedFolders() {
        assertEquals("a/私密/f.gpj.x", paths.objectKey("a/私密/x.jpg"))
        assertEquals("a/私密/d.册相/d.6202/f.gpj.x", paths.objectKey("a/私密/相册/2026/x.jpg"))
        assertEquals("a/私密/d.册相/d.6202/", paths.objectKey("a/私密/相册/2026/"))
        for (plain in listOf("a/私密/x.jpg", "a/私密/相册/2026/x.jpg", "a/私密/相册/2026/", "a/私密/相册/")) {
            assertEquals(plain, paths.plainKey(paths.objectKey(plain)))
        }
    }

    @Test fun repeatedSlashesKeepEmptySegments() {
        assertEquals("a/私密//d.b//f.c", paths.objectKey("a/私密//b//c"))
        assertEquals("a/私密//b//c", paths.plainKey("a/私密//d.b//f.c"))
        assertEquals("a/私密/d.b//", paths.objectKey("a/私密/b//"))
    }

    @Test fun boundaries() {
        assertTrue(paths.contains("a/私密/"))
        assertTrue(paths.contains("a/私密/x"))
        assertFalse(paths.contains("a/私密"))
        assertFalse(paths.contains("a/私密2/x"))
        assertThrows(IllegalArgumentException::class.java) { paths.objectKey("a/other/x") }
        assertNull(paths.plainKey("a/other/f.x"))
        assertThrows(IllegalArgumentException::class.java) { VaultPaths("no-slash", FakeNames) }
    }

    @Test fun undecryptableNamesMapToNull() {
        assertNull(paths.plainKey("a/私密/plain.txt"))
        assertNull(paths.plainKey("a/私密/d.ok/plain.txt"))
        assertNull(paths.plainKey("a/私密/notadir/f.x"))
        assertNull(paths.plainName("plain.txt", folder = false))
        assertEquals("x", paths.plainName("d.x", folder = true))
    }

    @Test fun bookkeepingObjects() {
        assertTrue(paths.isBookkeeping("a/私密/.yunxia-vault"))
        assertTrue(paths.isBookkeeping("a/私密/d.x/"))
        assertFalse(paths.isBookkeeping("a/私密/f.x"))
    }

    @Test fun realNameCipherRoundTrip() {
        val keys = VaultKeys.derive("correct horse battery staple", "salt1234salt1234")
        for (mode in NameEncryption.entries) {
            val real = VaultPaths("v/", CipherNames(NameCipher(keys, mode, encryptDirectoryNames = mode == NameEncryption.Standard)))
            for (plain in listOf("v/照片 01.jpg", "v/相册/2026/a.jpg", "v/相册/", "v//x", "v/")) {
                val key = real.objectKey(plain)
                assertEquals(plain, real.plainKey(key))
                if (mode == NameEncryption.Standard && plain != "v/") assertFalse(key.contains("相册") || key.contains("照片"))
            }
            // Deterministic, and independent of the folder: what makes server-side moves inside a vault work.
            assertEquals(real.objectKey("v/a/x.jpg").substringAfterLast('/'), real.objectKey("v/b/x.jpg").substringAfterLast('/'))
            assertNull(real.plainKey("v/.yunxia-vault"))
        }
    }
}
