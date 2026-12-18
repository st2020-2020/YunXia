package app.yunxia.feature.settings

import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.data.Location
import app.yunxia.core.data.Vault
import app.yunxia.core.oss.BucketRef
import org.junit.Assert.assertEquals
import org.junit.Test

class VaultSubtitleTest {
    private fun vault(id: String, unlocked: Boolean) = Vault(
        id, "acc", Location(BucketRef("b", "cn-hangzhou"), "$id/"), NameEncryption.Standard, true, true, unlocked,
    )

    @Test
    fun subtitleSummarisesCountAndLockState() {
        assertEquals("未创建", vaultsSubtitle(emptyList()))
        assertEquals("1 个 · 全部已锁定", vaultsSubtitle(listOf(vault("a", false))))
        assertEquals("2 个 · 全部已锁定", vaultsSubtitle(listOf(vault("a", false), vault("b", false))))
        assertEquals("2 个 · 1 个已解锁", vaultsSubtitle(listOf(vault("a", true), vault("b", false))))
        assertEquals("1 个 · 1 个已解锁", vaultsSubtitle(listOf(vault("a", true))))
    }
}
