package app.yunxia.feature.browser

import app.yunxia.core.data.FilePage
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.fake.FakeBucketRepository
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeObjectRepository
import app.yunxia.core.data.fake.FakeSettingsRepository
import app.yunxia.core.data.fake.FakeTransferRepository
import app.yunxia.core.data.fake.FakeVaultRepository
import app.yunxia.core.data.fake.FakeVaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserVaultLockTest {
    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private class CountingObjects : ObjectRepository by FakeObjectRepository() {
        var listings = 0
        override suspend fun listPage(location: Location, token: String?, pageSize: Int): FilePage {
            listings++
            return FakeData.page
        }
    }

    private fun browser(location: Location, objects: ObjectRepository, vaults: FakeVaultRepository) = BrowserViewModel(
        location, objects, FakeTransferRepository(emptyList()), FakeSettingsRepository(), FakeBucketRepository(),
        vaults = vaults,
    )

    @Test fun forgettingAVaultLeavesOrdinaryFoldersAlone() = runTest(UnconfinedTestDispatcher()) {
        val vaults = FakeVaultRepository(listOf(FakeVaults.unlocked))
        val objects = CountingObjects()
        val vm = browser(Location(FakeData.bucket, "公开/"), objects, vaults)
        vm.uiState.launchIn(backgroundScope)
        val listed = objects.listings
        val rows = vm.uiState.value.items
        assertTrue(rows.isNotEmpty())

        vaults.forget(FakeVaults.unlocked.id)

        assertEquals(listed, objects.listings)
        assertEquals(rows, vm.uiState.value.items)
    }

    @Test fun forgettingTheVaultBeingBrowsedDropsItsRows() = runTest(UnconfinedTestDispatcher()) {
        val vaults = FakeVaultRepository(listOf(FakeVaults.unlocked))
        val objects = CountingObjects()
        val vm = browser(FakeVaults.unlocked.root, objects, vaults)
        vm.uiState.launchIn(backgroundScope)
        val listed = objects.listings

        vaults.forget(FakeVaults.unlocked.id)

        // Dropped and listed again (the data layer would find the marker and report the vault locked).
        assertEquals(listed + 1, objects.listings)
    }
}
