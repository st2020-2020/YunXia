package app.yunxia.feature.vault

import app.yunxia.core.data.Location
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeVaultRepository
import app.yunxia.core.data.fake.FakeVaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VaultViewModelsTest {
    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun unlockingResetsThePanelSoTheNextLockPromptsAgain() {
        val vaults = FakeVaultRepository(listOf(FakeVaults.locked.copy(remembered = false)))
        val vm = UnlockViewModel(vaults, vaults.vaults.value.single())
        vm.autoPromptDone = true
        vm.setPassword(FakeVaultRepository.PASSWORD)
        var unlocked = 0
        vm.unlock { unlocked++ }

        assertEquals(1, unlocked)
        assertFalse(vm.autoPromptDone)
        // Unlocked with 「在此设备记住」: the next lock offers biometrics first and holds no password.
        assertTrue(vm.state.value.remembered)
        assertFalse(vm.state.value.passwordForm)
        assertEquals("", vm.state.value.password)
        assertFalse(vm.state.value.working)
    }

    @Test fun forgettingIsReportedAsState() {
        val vaults = FakeVaultRepository(listOf(FakeVaults.locked))
        val vm = UnlockViewModel(vaults, FakeVaults.locked)
        vm.forget()
        assertTrue(vm.state.value.forgotten)
        assertTrue(vaults.vaults.value.isEmpty())
        vm.consumeForgotten()
        assertFalse(vm.state.value.forgotten)
    }

    @Test fun openingExistingFolderReportsTheVaultAsState() {
        val vaults = FakeVaultRepository(emptyList())
        val vm = OpenExistingViewModel(vaults, Location(FakeData.bucket, "rclone"))
        vm.setPassword(FakeVaultRepository.PASSWORD)
        vm.open()

        val opened = vm.state.value.opened
        assertNotNull(opened)
        assertEquals("rclone/", opened!!.root.prefix)
        assertEquals("", vm.state.value.password)
        vm.consumeOpened()
        assertNull(vm.state.value.opened)
    }
}
