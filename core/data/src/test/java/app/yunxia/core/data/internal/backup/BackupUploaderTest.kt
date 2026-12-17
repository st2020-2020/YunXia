package app.yunxia.core.data.internal.backup

import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupUploaderTest {

    /** Cloud folder as a map of key → size; [raceOn] makes the first PUT of a key lose to another writer. */
    private class FakeRemote(
        val objects: MutableMap<String, Long> = mutableMapOf(),
        private val headAllowed: Boolean = true,
        private val raceOn: Map<String, Long> = emptyMap(),
        private val failWith: OssException? = null,
    ) : RemoteTarget {
        val heads = mutableListOf<String>()
        val uploads = mutableListOf<String>()
        private val raced = mutableSetOf<String>()

        override suspend fun head(key: String): HeadResult {
            heads += key
            if (!headAllowed) return HeadResult.Unknown
            return objects[key]?.let { HeadResult.Exists(it) } ?: HeadResult.Missing
        }

        override suspend fun upload(key: String) {
            uploads += key
            failWith?.let { throw it }
            raceOn[key]?.let { size ->
                if (raced.add(key)) {
                    objects[key] = size
                    throw OssException(OssErrorKind.ObjectAlreadyExists, code = "FileAlreadyExists")
                }
            }
            if (key in objects) throw OssException(OssErrorKind.ObjectAlreadyExists, code = "FileAlreadyExists")
            objects[key] = SIZE
        }
    }

    private val keyFor: (Int) -> String = { n -> "p/2026/12/" + BackupKeys.candidateName("IMG_1.jpg", n) }

    @Test fun missingKeyIsUploadedUnderTheOriginalName() = runTest {
        val remote = FakeRemote()
        val result = BackupUploader.backUp(keyFor, SIZE, remote)
        assertEquals(BackupResult("p/2026/12/IMG_1.jpg", uploaded = true), result)
    }

    @Test fun sameNameSameSizeCountsAsBackedUpWithoutUploading() = runTest {
        val remote = FakeRemote(mutableMapOf("p/2026/12/IMG_1.jpg" to SIZE))
        val result = BackupUploader.backUp(keyFor, SIZE, remote)
        assertEquals(BackupResult("p/2026/12/IMG_1.jpg", uploaded = false), result)
        assertTrue(remote.uploads.isEmpty())
    }

    @Test fun sameNameDifferentSizeMovesToTheNextName() = runTest {
        val remote = FakeRemote(mutableMapOf("p/2026/12/IMG_1.jpg" to 99))
        val result = BackupUploader.backUp(keyFor, SIZE, remote)
        assertEquals("p/2026/12/IMG_1 (2).jpg", result.key)
        assertTrue(result.uploaded)
        assertEquals(listOf("p/2026/12/IMG_1.jpg", "p/2026/12/IMG_1 (2).jpg"), remote.heads)
    }

    @Test fun earlierConflictCopyIsRecognisedAfterReinstall() = runTest {
        val remote = FakeRemote(mutableMapOf("p/2026/12/IMG_1.jpg" to 99, "p/2026/12/IMG_1 (2).jpg" to SIZE))
        val result = BackupUploader.backUp(keyFor, SIZE, remote)
        assertEquals(BackupResult("p/2026/12/IMG_1 (2).jpg", uploaded = false), result)
        assertTrue(remote.uploads.isEmpty())
    }

    @Test fun lostRaceRechecksTheSameName() = runTest {
        // Another device uploads the same photo between our HEAD and PUT: it is ours, not a conflict.
        val remote = FakeRemote(raceOn = mapOf("p/2026/12/IMG_1.jpg" to SIZE))
        val result = BackupUploader.backUp(keyFor, SIZE, remote)
        assertEquals(BackupResult("p/2026/12/IMG_1.jpg", uploaded = false), result)
        assertEquals(listOf("p/2026/12/IMG_1.jpg", "p/2026/12/IMG_1.jpg"), remote.heads)
    }

    @Test fun lostRaceWithOtherContentTakesTheNextName() = runTest {
        val remote = FakeRemote(raceOn = mapOf("p/2026/12/IMG_1.jpg" to 7))
        val result = BackupUploader.backUp(keyFor, SIZE, remote)
        assertEquals(BackupResult("p/2026/12/IMG_1 (2).jpg", uploaded = true), result)
    }

    @Test fun withoutHeadPermissionForbidOverwriteKeepsBothFiles() = runTest {
        val remote = FakeRemote(mutableMapOf("p/2026/12/IMG_1.jpg" to SIZE), headAllowed = false)
        val result = BackupUploader.backUp(keyFor, SIZE, remote)
        assertEquals(BackupResult("p/2026/12/IMG_1 (2).jpg", uploaded = true), result)
        assertEquals(SIZE, remote.objects["p/2026/12/IMG_1.jpg"])
    }

    @Test fun otherErrorsPropagate() = runTest {
        val remote = FakeRemote(failWith = OssException(OssErrorKind.Network))
        val e = runCatching { BackupUploader.backUp(keyFor, SIZE, remote) }.exceptionOrNull()
        assertEquals(OssErrorKind.Network, (e as OssException).kind)
        assertFalse(remote.objects.containsKey("p/2026/12/IMG_1.jpg"))
    }

    private companion object {
        const val SIZE = 4_096L
    }
}
