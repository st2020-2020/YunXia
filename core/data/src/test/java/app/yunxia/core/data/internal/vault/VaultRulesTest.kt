package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.CryptoException
import app.yunxia.core.data.AppException
import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.HistoryRepository
import app.yunxia.core.data.Location
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.UploadOptions
import app.yunxia.core.data.internal.error.ErrorMapper
import app.yunxia.core.data.internal.objects.requireSameVault
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.SettingsDto
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.data.internal.transfer.CopyPayload
import app.yunxia.core.data.internal.transfer.CopySpecDto
import app.yunxia.core.data.internal.transfer.DeletePayload
import app.yunxia.core.data.internal.transfer.DownloadPayload
import app.yunxia.core.data.internal.transfer.QUICK_UPLOAD_VAULT
import app.yunxia.core.data.internal.transfer.UploadPayload
import app.yunxia.core.data.internal.transfer.db.TransferEntity
import app.yunxia.core.data.internal.transfer.toTask
import app.yunxia.core.data.internal.transfer.vaultId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class VaultRulesTest {
    @get:Rule val dir = TemporaryFolder()

    // ---------- cross-boundary refusal ----------

    @Test fun moveAndCopyStayInsideOneVault() {
        val a = record(rootPrefix = "a/")
        val b = record(rootPrefix = "b/")
        val m = manager(dir.root, a, b)
        val inA = Location(BUCKET, "a/x/")
        assertEquals(a, requireSameVault(m, "acc", BUCKET, listOf("a/1.jpg", "a/y/"), inA))
        assertNull(requireSameVault(m, "acc", BUCKET, listOf("plain/1.jpg"), Location(BUCKET, "other/")))
        // The vault folder itself is a plaintext item of its parent.
        assertNull(requireSameVault(m, "acc", BUCKET, listOf("a/"), Location(BUCKET, "archive/")))
        for ((items, target) in listOf(
            listOf("a/1.jpg") to Location(BUCKET, "plain/"),       // out of a vault
            listOf("plain/1.jpg") to inA,                         // into a vault
            listOf("plain/1.jpg") to Location(BUCKET, "a/"),      // into a vault root
            listOf("a/1.jpg") to Location(BUCKET, "b/"),          // vault to vault
            listOf("a/1.jpg", "plain/2.jpg") to inA,              // mixed
        )) {
            val e = assertThrows(AppException::class.java) { requireSameVault(m, "acc", BUCKET, items, target) }
            assertEquals(ErrorKind.NotSupported, e.error.kind)
        }
    }

    // ---------- transfer payloads ----------

    private fun entity(direction: TransferDirection, payload: String?, key: String = "a/1.jpg") = TransferEntity(
        id = "t", accountId = "acc", batchId = null, direction = direction.name, displayName = "1.jpg",
        bucketName = BUCKET.name, bucketRegion = BUCKET.region, key = key, localUri = null, mimeType = "image/jpeg",
        totalBytes = 10, doneBytes = 0, bytesPerSecond = 0, partsDone = null, partsTotal = null, status = "Queued",
        errorJson = null, copiedLink = null, payloadJson = payload, wifiOnly = false, createdAtMillis = 0, finishedAtMillis = null,
    )

    @Test fun vaultTasksAreMarkedEncryptedAndShowPlaintext() {
        val upload = entity(
            TransferDirection.Upload,
            AppJson.encodeToString(UploadPayload.serializer(), UploadPayload("a/", "1.jpg", UploadOptions().toDto(), vaultId = "v1")),
        )
        assertEquals("v1", upload.vaultId())
        assertTrue(upload.toTask().encrypted)
        assertEquals("a/1.jpg", upload.toTask().key)

        val download = entity(TransferDirection.Download, AppJson.encodeToString(DownloadPayload.serializer(), DownloadPayload("v1", "a/f.xyz")))
        assertTrue(download.toTask().encrypted)
        assertFalse(entity(TransferDirection.Download, null).toTask().encrypted)

        val delete = entity(TransferDirection.Delete, AppJson.encodeToString(DeletePayload.serializer(), DeletePayload(listOf("a/f.x"), emptyList(), "v1", listOf("a/1.jpg"))))
        assertTrue(delete.toTask().encrypted)

        val rename = entity(
            TransferDirection.Rename,
            AppJson.encodeToString(
                CopyPayload.serializer(),
                CopyPayload(listOf(CopySpecDto("a/f.x", "a/f.y")), true, vaultId = "v1", plainSpecs = listOf(CopySpecDto("a/1.jpg", "a/2.jpg"))),
            ),
            key = "a/2.jpg",
        )
        assertEquals(listOf("a/1.jpg"), rename.toTask().sourceKeys)
        assertEquals(TransferDirection.Rename, rename.toTask().direction)
        assertTrue(rename.toTask().encrypted)
    }

    @Test fun olderPayloadsStillDecode() {
        val delete = entity(TransferDirection.Delete, """{"keys":["x"],"prefixes":[]}""")
        assertNull(delete.vaultId())
        assertFalse(delete.toTask().encrypted)
        val copy = entity(TransferDirection.Copy, """{"specs":[{"sourceKey":"x","targetKey":"y/x"}],"deleteSource":false}""")
        assertEquals(listOf("x"), copy.toTask().sourceKeys)
        assertFalse(copy.toTask().encrypted)
    }

    @Test fun quickUploadRefusesVaults() {
        assertEquals(ErrorKind.NotSupported, QUICK_UPLOAD_VAULT.kind)
    }

    // ---------- errors ----------

    @Test fun cryptoFailuresAreTamperedAndNeverRetried() {
        for (kind in listOf(CryptoException.Kind.AuthenticationFailed, CryptoException.Kind.Truncated, CryptoException.Kind.BadHeader)) {
            val error = ErrorMapper.map(CryptoException(kind, "x"))
            assertEquals(ErrorKind.Tampered, error.kind)
            assertFalse(error.retryable)
        }
        assertEquals(ErrorKind.Tampered, ErrorMapper.map(IOException("wrapped", CryptoException(CryptoException.Kind.AuthenticationFailed, "x"))).kind)
        assertEquals(ErrorKind.NotSupported, ErrorMapper.map(CryptoException(CryptoException.Kind.BadName, "x")).kind)
    }

    // ---------- history and settings ----------

    @Test fun historyNeverRecordsVaultPaths() {
        val history = HistoryRepository()
        val m = manager(dir.root, record(rootPrefix = "私密/"))
        history.isPrivate = { accountId, bucket, key -> m.forLocation(accountId, bucket, key) != null }
        history.openDirectory("acc", Location(BUCKET, "私密/相册/"))
        history.openDirectory("acc", Location(BUCKET, "私密/"))
        history.openFile("acc", BUCKET, "私密/相册/a.jpg")
        history.rememberUpload("acc", Location(BUCKET, "私密/相册/"))
        val visible = history.observe("acc").value
        assertTrue(visible.directories.isEmpty())
        assertTrue(visible.files.isEmpty())
        assertNull(visible.lastUpload)
        assertEquals(BUCKET, visible.selectedSpace)
        history.openDirectory("acc", Location(BUCKET, "公开/"))
        history.openFile("acc", BUCKET, "公开/b.jpg")
        assertEquals(1, history.observe("acc").value.directories.size)
        assertEquals(1, history.observe("acc").value.files.size)
    }

    @Test fun vaultSettingsPersist() {
        val settings = AppSettings(vaultAutoLockMinutes = -1, vaultClearThumbnailsOnLock = false)
        val json = AppJson.encodeToString(SettingsDto.serializer(), settings.toDto())
        assertEquals(settings, AppJson.decodeFromString(SettingsDto.serializer(), json).toModel())
        val old = AppJson.decodeFromString(SettingsDto.serializer(), """{"biometricLock":true}""").toModel()
        assertEquals(5, old.vaultAutoLockMinutes)
        assertTrue(old.vaultClearThumbnailsOnLock)
    }
}
