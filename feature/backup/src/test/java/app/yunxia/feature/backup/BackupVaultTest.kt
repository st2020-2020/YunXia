package app.yunxia.feature.backup

import app.yunxia.core.data.Location
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeVaults
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupVaultTest {
    private val vaults = listOf(FakeVaults.locked)

    @Test fun backupTargetsInsideVaultsAreRejectedForTheActiveAccountOnly() {
        val inside = Location(FakeData.bucket, "私密/相册/")
        assertTrue(locationInVault(vaults, "a", "a", inside))
        assertTrue(locationInVault(vaults, "a", "a", FakeVaults.locked.root))
        assertFalse(locationInVault(vaults, "a", "a", Location(FakeData.bucket, "私密2/")))
        assertFalse(locationInVault(vaults, "a", "b", inside))
        assertFalse(locationInVault(vaults, "a", "a", null))
    }

    @Test fun reasonMatchesTheSpec() {
        assertTrue(BACKUP_VAULT_REASON == "相册备份暂不支持保险箱，后续版本支持")
    }
}
