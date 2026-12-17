package app.yunxia.core.oss.internal

import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import com.alibaba.sdk.android.oss.ServiceException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RestartIfUploadVanishedTest {
    @get:Rule val temp = TemporaryFolder()

    private fun checkpoint(): File = temp.newFolder("checkpoint").apply { File(this, "record").writeText("stale-upload-id") }

    private fun noSuchUpload(): OssException = OssErrors.fromService(
        ServiceException(404, "The specified upload does not exist.", "NoSuchUpload", "req", "host", "<Error/>"),
        OssActions.PUT_OBJECT,
    )

    @Test fun abortedUploadStartsOverWithoutItsCheckpoint() = runBlocking {
        val dir = checkpoint()
        var attempts = 0
        val result = restartIfUploadVanished(dir) {
            attempts++
            if (attempts == 1) throw noSuchUpload()
            // The second attempt must not find the stale record of the aborted upload.
            assertFalse(File(dir, "record").exists())
            assertTrue(dir.isDirectory)
            "done"
        }
        assertEquals("done", result)
        assertEquals(2, attempts)
    }

    @Test fun otherFailuresKeepTheCheckpointForResuming() {
        val dir = checkpoint()
        var attempts = 0
        val error = assertThrows(OssException::class.java) {
            runBlocking {
                restartIfUploadVanished(dir) {
                    attempts++
                    throw OssException(OssErrorKind.Network, message = "reset")
                }
            }
        }
        assertEquals(OssErrorKind.Network, error.kind)
        assertEquals(1, attempts)
        assertTrue(File(dir, "record").exists())
    }

    @Test fun restartsOnlyOnce() {
        val dir = checkpoint()
        var attempts = 0
        val error = assertThrows(OssException::class.java) {
            runBlocking { restartIfUploadVanished(dir) { attempts++; throw noSuchUpload() } }
        }
        assertEquals("NoSuchUpload", error.code)
        assertEquals(2, attempts)
    }
}
