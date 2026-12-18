package app.yunxia.feature.vault

import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.PasswordStrength
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.UiError
import app.yunxia.core.data.Vault
import app.yunxia.core.oss.BucketRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultLogicTest {
    private val bucket = BucketRef("photos", "cn-hangzhou")

    private fun vault(unlocked: Boolean, remembered: Boolean) = Vault(
        "id", "acc", Location(bucket, "私密/"), NameEncryption.Standard, true, remembered, unlocked,
    )

    @Test fun stepsSkipNameWhenFolderIsGiven() {
        assertEquals(listOf(CreateStep.Name, CreateStep.Password, CreateStep.Recovery), stepsFor(true))
        assertEquals(listOf(CreateStep.Password, CreateStep.Recovery), stepsFor(false))
        assertEquals("第 2 步 / 共 3 步", stepLabel(CreateStep.Password, true))
        assertEquals("第 1 步 / 共 2 步", stepLabel(CreateStep.Password, false))
    }

    @Test fun nameValidation() {
        assertNotNull(validateVaultName("  "))
        assertNotNull(validateVaultName("a/b"))
        assertNotNull(validateVaultName(".."))
        assertNull(validateVaultName(" 私密 "))
    }

    @Test fun rootIsNewFolderBelowParentOrExistingFolder() {
        assertEquals("相册/私密/", vaultRoot(Location(bucket, "相册/"), null, " 私密 ").prefix)
        assertEquals("私密/", vaultRoot(Location(bucket, ""), null, "私密").prefix)
        assertEquals("a/b/", vaultRoot(Location(bucket, "a/"), Location(bucket, "a/b"), "").prefix)
    }

    @Test fun strengthMapping() {
        val weak = strengthUi(PasswordStrength.Weak)
        assertEquals(StrengthTone.High, weak.tone)
        assertFalse(weak.allowed)
        assertEquals(StrengthTone.Medium, strengthUi(PasswordStrength.Fair).tone)
        assertTrue(strengthUi(PasswordStrength.Fair).allowed)
        assertEquals(StrengthTone.Ok, strengthUi(PasswordStrength.Strong).tone)
        assertEquals(1f, strengthUi(PasswordStrength.Strong).fraction, 0f)
        assertTrue(weak.fraction < strengthUi(PasswordStrength.Fair).fraction)
    }

    @Test fun customPasswordRules() {
        assertEquals(WeakPasswordReason, customPasswordIssue("abc", "", PasswordStrength.Weak))
        assertEquals("两次输入的密码不一致", customPasswordIssue("longer-pass-1", "longer", PasswordStrength.Fair))
        assertNull(customPasswordIssue("longer-pass-1", "", PasswordStrength.Fair))
        assertNull(customPasswordIssue("", "", null))
        assertFalse(isCustomPasswordUsable("abc", "abc", PasswordStrength.Weak))
        assertFalse(isCustomPasswordUsable("longer-pass-1", "other", PasswordStrength.Fair))
        assertFalse(isCustomPasswordUsable("", "", null))
        assertTrue(isCustomPasswordUsable("longer-pass-1", "longer-pass-1", PasswordStrength.Fair))
    }

    @Test fun createStateGatesTheCreateButton() {
        val base = CreateUiState(true, "oss://b/", CreateStep.Password, generated = "k7mq-x2fp")
        assertFalse(base.canCreate)
        assertTrue(base.copy(acknowledged = true).canCreate)
        assertFalse(base.copy(acknowledged = true, working = true).canCreate)
        val custom = base.copy(acknowledged = true, useGenerated = false, custom = "abc", confirm = "abc", customStrength = PasswordStrength.Weak)
        assertFalse(custom.canCreate)
        assertTrue(custom.copy(customStrength = PasswordStrength.Fair).canCreate)
    }

    @Test fun dirtyOnlyWhenSomethingWasEntered() {
        val fresh = CreateUiState(true, "oss://b/", CreateStep.Name)
        assertFalse(fresh.dirty)
        assertTrue(fresh.copy(name = "x").dirty)
        assertTrue(fresh.copy(step = CreateStep.Password).dirty)
        val existing = CreateUiState(false, "oss://b/", CreateStep.Password)
        assertFalse(existing.dirty)
        assertTrue(existing.copy(custom = "p").dirty)
    }

    @Test fun errorMessages() {
        fun err(kind: ErrorKind, message: String = "msg") = AppException(UiError(kind, "标题", message))
        assertTrue(vaultErrorMessage(err(ErrorKind.AlreadyExists)).startsWith("这个文件夹不是空的"))
        assertEquals("密码错误", vaultErrorMessage(err(ErrorKind.WrongPassword)))
        assertEquals("密码或盐不正确", vaultErrorMessage(err(ErrorKind.WrongPassword), openingExisting = true))
        assertEquals("该位置已在另一个保险箱内", vaultErrorMessage(err(ErrorKind.NotSupported, "该位置已在另一个保险箱内")))
        assertEquals("标题：msg", vaultErrorMessage(err(ErrorKind.Network)))
        assertEquals("boom", vaultErrorMessage(IllegalStateException("boom")))
    }

    @Test fun recoveryFileNameIsSafe() {
        assertEquals("云匣保险箱恢复信息-私密.txt", recoveryFileName("私密/"))
        assertEquals("云匣保险箱恢复信息-a_b.txt", recoveryFileName("a:b"))
        assertEquals("云匣保险箱恢复信息-保险箱.txt", recoveryFileName("  "))
    }

    @Test fun autoLockOptions() {
        assertEquals(listOf(0, 1, 5, 30, -1), AutoLockOptions.map { it.minutes })
        assertEquals("立即", autoLockLabel(0))
        assertEquals("5 分钟", autoLockLabel(5))
        assertEquals("从不", autoLockLabel(-1))
        assertEquals("10 分钟", autoLockLabel(10))
    }

    @Test fun statusLine() {
        assertEquals("已锁定 · 已在此设备记住", vaultStatusLine(vault(unlocked = false, remembered = true)))
        assertEquals("已解锁", vaultStatusLine(vault(unlocked = true, remembered = false)))
        assertEquals("私密", displayName(vault(false, false)))
        assertEquals("oss://photos/私密/", vaultPath(vault(false, false)))
    }
}
