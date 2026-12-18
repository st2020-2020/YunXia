package app.yunxia.feature.browser

import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.UiError
import app.yunxia.core.data.Vault
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.StorageClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultLogicTest {
    private val bucket = BucketRef("b", "cn-hangzhou")
    private fun vault(root: String, unlocked: Boolean = true) = Vault(
        id = "v:$root", accountId = "a", root = Location(bucket, root), nameEncryption = NameEncryption.Standard,
        encryptDirectoryNames = true, remembered = true, unlocked = unlocked,
    )
    private fun file(name: String, encrypted: Boolean) =
        FileItem.File(name, bucket, name, 1, 0L, null, StorageClass.Standard, FileKind.Other, encrypted)
    private fun folder(prefix: String, encrypted: Boolean = false) =
        FileItem.Folder(prefix.trimEnd('/'), Location(bucket, prefix), encrypted)

    @Test fun vaultContainingMatchesRootAndDescendantsOnly() {
        val vaults = listOf(vault("private/"))
        assertEquals("v:private/", vaultContaining(vaults, Location(bucket, "private/"))?.id)
        assertEquals("v:private/", vaultContaining(vaults, Location(bucket, "private/a/b/"))?.id)
        assertNull(vaultContaining(vaults, Location(bucket, "private2/")))
        assertNull(vaultContaining(vaults, Location(BucketRef("other", "cn-hangzhou"), "private/")))
    }

    @Test fun linkAvailabilityBlocksAnyEncryptedFile() {
        assertEquals(LinkAvailability.Available, linkAvailability(listOf(file("a", false), folder("d/"))))
        assertEquals(LinkAvailability.NoFiles, linkAvailability(listOf(folder("d/"))))
        assertEquals(LinkAvailability.Encrypted, linkAvailability(listOf(file("a", false), file("b", true))))
    }

    @Test fun linkReasonDiffersForMixedSelection() {
        assertNull(linkBlockedReason(LinkAvailability.Available, mixed = true))
        assertEquals("加密文件不能复制链接", linkBlockedReason(LinkAvailability.Encrypted, mixed = false))
        assertEquals("所选内容含加密文件，不能复制链接", linkBlockedReason(LinkAvailability.Encrypted, mixed = true))
    }

    @Test fun pickingShareHidesEncryptedItems() {
        val items = listOf(file("a", false), file("b", true), folder("v/", true), folder("d/"))
        assertEquals(listOf("a", "d"), visibleWhenPickingShare(items).map { it.name })
    }

    @Test fun vaultConversionOnlyForPlainFoldersWhileBrowsing() {
        val plain = folder("d/")
        assertTrue(canConvertToVault(plain, searching = false, pickingShare = false))
        assertFalse(canConvertToVault(folder("d/", true), searching = false, pickingShare = false))
        assertFalse(canConvertToVault(plain, searching = true, pickingShare = false))
        assertFalse(canConvertToVault(plain, searching = false, pickingShare = true))
    }

    @Test fun newVaultEntryHiddenInsideVaultSearchAndPicking() {
        assertTrue(canCreateVaultHere(inVault = false, searching = false, pickingShare = false))
        assertFalse(canCreateVaultHere(inVault = true, searching = false, pickingShare = false))
        assertFalse(canCreateVaultHere(inVault = false, searching = true, pickingShare = false))
        assertFalse(canCreateVaultHere(inVault = false, searching = false, pickingShare = true))
    }

    @Test fun stripOnlyForUnlockedVault() {
        assertNull(vaultStrip(null))
        assertNull(vaultStrip(vault("p/", unlocked = false)))
        val strip = vaultStrip(vault("p/"))!!
        assertEquals("已加密 · 已解锁", strip.title)
        assertEquals("锁定", strip.actionLabel)
    }

    @Test fun undecryptableNotice() {
        assertNull(undecryptableNotice(0))
        assertEquals("此保险箱中有 3 个未加密的文件（可能由其他工具上传），它们照常可用，但没有加密保护", undecryptableNotice(3))
    }

    @Test fun boundaryCrossingDetected() {
        val vaults = listOf(vault("a/"), vault("b/"))
        val inA = Location(bucket, "a/x/")
        assertFalse(crossesVaultBoundary(vaults, inA, Location(bucket, "a/y/")))
        assertTrue(crossesVaultBoundary(vaults, inA, Location(bucket, "plain/")))
        assertTrue(crossesVaultBoundary(vaults, Location(bucket, "plain/"), inA))
        assertTrue(crossesVaultBoundary(vaults, inA, Location(bucket, "b/")))
        assertFalse(crossesVaultBoundary(vaults, Location(bucket, "p/"), Location(bucket, "q/")))
    }

    @Test fun userMessageExplainsVaultErrorsOnly() {
        assertEquals("不能移动", userMessage(UiError(ErrorKind.Network, "不能移动", "细节")))
        assertEquals("操作不支持：保险箱内外不能移动", userMessage(UiError(ErrorKind.NotSupported, "操作不支持", "保险箱内外不能移动")))
        assertEquals("操作不支持", userMessage(UiError(ErrorKind.NotSupported, "操作不支持", "")))
        assertEquals("保险箱已锁定，请先解锁", userMessage(UiError(ErrorKind.VaultLocked, "x", "y")))
        assertEquals("文件已损坏或被篡改", userMessage(UiError(ErrorKind.Tampered, "x", "y")))
    }

    @Test fun plainEntriesInsideUnlockedVaultGetTheTag() {
        val v = vault("p/")
        assertTrue(isPlainInVault(file("a", false), v))
        assertFalse(isPlainInVault(file("a", true), v))
        assertTrue(isPlainInVault(folder("p/x/", false), v))
        assertFalse(isPlainInVault(file("a", false), null))
        assertFalse(isPlainInVault(file("a", false), vault("p/", unlocked = false)))
    }

    @Test fun plainFilesKeepLinkActionsInsideVaults() {
        assertEquals(LinkAvailability.Available, linkAvailability(listOf(file("a", false))))
    }
}
