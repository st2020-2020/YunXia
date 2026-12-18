package app.yunxia.feature.transfer

import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.TransferTask
import app.yunxia.core.data.UiError
import app.yunxia.core.oss.BucketRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferVaultTest {
    private val bucket = BucketRef("test", "cn-shanghai")
    private fun task(id: Int, encrypted: Boolean) = TransferTask(
        "$id", TransferDirection.Upload, "$id.jpg", bucket, "vault/$id.jpg", null,
        100, 100, 10, null, null, TransferStatus.Completed, null, null, id.toLong(), null,
        batchId = "b", encrypted = encrypted,
    )

    @Test fun groupIsEncryptedWhenAnyTaskIs() {
        assertTrue(groupTransfers(listOf(task(1, false), task(2, true))).single().encrypted)
        assertFalse(groupTransfers(listOf(task(1, false), task(2, false))).single().encrypted)
    }

    @Test fun linksSkipEncryptedFiles() {
        assertEquals(listOf("1"), linkableFiles(listOf(task(1, false), task(2, true))).map { it.id })
        assertTrue(linkableFiles(listOf(task(2, true))).isEmpty())
    }

    @Test fun vaultErrorsExplainThemselves() {
        assertEquals("解锁保险箱后重试", vaultErrorHint(ErrorKind.VaultLocked))
        assertTrue(vaultErrorHint(ErrorKind.Tampered)!!.contains("版本控制"))
        assertNotNull(vaultErrorHint(ErrorKind.WrongPassword))
        assertNull(vaultErrorHint(ErrorKind.Network))
        assertEquals("文件已损坏或被篡改", vaultErrorTitle(UiError(ErrorKind.Tampered, "x", "y")))
        assertEquals("保险箱已锁定", vaultErrorTitle(UiError(ErrorKind.VaultLocked, "x", "y")))
        assertEquals("网络中断", vaultErrorTitle(UiError(ErrorKind.Network, "网络中断", "y")))
    }
}
