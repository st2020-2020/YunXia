package app.yunxia.core.data.internal.transfer

import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.internal.error.VaultErrors
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class UploadVaultDecisionTest {
    @Test fun engineDecision() {
        assertEquals(UploadVaultDecision.Plain, uploadVaultDecision(vaultFound = false, quick = false))
        assertEquals(UploadVaultDecision.Plain, uploadVaultDecision(vaultFound = false, quick = true))
        assertEquals(UploadVaultDecision.Encrypt, uploadVaultDecision(vaultFound = true, quick = false))
        assertEquals(UploadVaultDecision.RefuseQuick, uploadVaultDecision(vaultFound = true, quick = true))
        assertEquals(ErrorKind.NotSupported, QUICK_UPLOAD_VAULT.kind)
    }

    @Test fun enqueueLookupIsBestEffort() = runBlocking {
        // Offline (or any OSS failure): still queue; the engine checks again before uploading.
        assertNull(vaultAtEnqueue { throw OssException(OssErrorKind.Network, message = "offline") })
        assertNull(vaultAtEnqueue { throw java.io.IOException("reset") })
        assertNull(vaultAtEnqueue { null })
        // A decided answer (e.g. a marker from a newer version) still stops the enqueue.
        val e = assertThrows(AppException::class.java) {
            runBlocking { vaultAtEnqueue { throw AppException(VaultErrors.notSupported("t", "m")) } }
        }
        assertEquals(ErrorKind.NotSupported, e.error.kind)
        assertThrows(CancellationException::class.java) {
            runBlocking { vaultAtEnqueue { throw CancellationException("stop") } }
        }
        Unit
    }
}
