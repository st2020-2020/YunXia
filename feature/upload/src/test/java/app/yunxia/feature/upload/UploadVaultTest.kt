package app.yunxia.feature.upload

import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.Location
import app.yunxia.core.data.TransferRepository
import app.yunxia.core.data.UploadItem
import app.yunxia.core.data.UploadOptions
import app.yunxia.core.data.fake.FakeAccountRepository
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeObjectRepository
import app.yunxia.core.data.fake.FakeSettingsRepository
import app.yunxia.core.data.fake.FakeTransferRepository
import app.yunxia.core.data.fake.FakeVaultRepository
import app.yunxia.core.data.fake.FakeVaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UploadVaultTest {
    private val account = FakeData.account
    private val accounts = FakeAccountRepository(listOf(account))
    private val vaults = listOf(FakeVaults.locked)
    private val inVault = UploadDestination(account.id, FakeVaults.locked.root.child("子文件夹"))
    private val outside = UploadDestination(account.id, FakeData.root)
    private val file = UploadItem("content://test/a", "a.jpg", 10, "image/jpeg")
    private val options = mutableListOf<UploadOptions>()
    private val transfers = object : TransferRepository by FakeTransferRepository(emptyList()) {
        override suspend fun enqueueUploads(
            items: List<UploadItem>, target: Location, options: UploadOptions, expectedAccountId: String?,
        ): List<String> {
            this@UploadVaultTest.options += options
            return items.map { it.uri }
        }
    }

    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun model(target: UploadDestination) = UploadViewModel(
        FakeObjectRepository(), transfers, FakeSettingsRepository(), accounts, target, listOf(file),
        FakeVaultRepository(vaults),
    )

    @Test fun vaultTargetsAreRecognisedOnlyForTheActiveAccount() {
        assertEquals(FakeVaults.locked.id, vaultFor(vaults, account.id, inVault)?.id)
        assertNull(vaultFor(vaults, account.id, outside))
        assertNull(vaultFor(vaults, "someone-else", inVault))
        assertNull(vaultFor(vaults, null, inVault))
    }

    @Test fun linkCopyIsSwitchedOffOnlyForVaults() {
        val on = UploadOptions(copyLinkFormat = LinkFormat.Url)
        assertNull(optionsForTarget(on, encryptedTarget = true).copyLinkFormat)
        assertEquals(LinkFormat.Url, optionsForTarget(on, encryptedTarget = false).copyLinkFormat)
        assertEquals(on.copy(copyLinkFormat = null), optionsForTarget(on, true))
    }

    @Test fun submittingToAVaultDropsLinkCopying() = runTest {
        val vm = model(inVault)
        vm.setCopyLinkFormat(LinkFormat.Markdown)
        vm.submit(inVault)
        assertTrue(vm.events.first() is UploadEvent.Started)
        assertNull(options.single().copyLinkFormat)
    }

    @Test fun submittingElsewhereKeepsLinkCopying() = runTest {
        val vm = model(outside)
        vm.setCopyLinkFormat(LinkFormat.Markdown)
        vm.submit(outside)
        assertTrue(vm.events.first() is UploadEvent.Started)
        assertEquals(LinkFormat.Markdown, options.single().copyLinkFormat)
    }

    @Test fun quickUploadTargetInsideAVaultIsDetected() {
        assertTrue(locationInVault(vaults, account.id, account.id, inVault.location))
        assertFalse(locationInVault(vaults, account.id, account.id, outside.location))
        assertFalse(locationInVault(vaults, account.id, "other", inVault.location))
        assertFalse(locationInVault(vaults, account.id, account.id, null))
    }
}
