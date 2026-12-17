package app.yunxia.feature.backup

import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupEstimate
import app.yunxia.core.data.BackupFailure
import app.yunxia.core.data.BackupLayout
import app.yunxia.core.data.BackupRepository
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.MediaAlbum
import app.yunxia.core.data.fake.FakeAccountRepository
import app.yunxia.core.data.fake.FakeBucketRepository
import app.yunxia.core.data.fake.FakeData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class RecordingBackup : BackupRepository {
    override val config = MutableStateFlow(BackupConfig())
    override val status = MutableStateFlow(BackupStatus())
    override val failures = MutableStateFlow<List<BackupFailure>>(emptyList())
    var albumList = emptyList<MediaAlbum>()
    var estimates = mutableListOf<BackupConfig>()
    var calls = mutableListOf<String>()
    override suspend fun updateConfig(transform: (BackupConfig) -> BackupConfig) { config.value = transform(config.value) }
    override suspend fun albums() = albumList
    override suspend fun estimate(config: BackupConfig): BackupEstimate { estimates += config; return BackupEstimate(12, 3_000) }
    override fun backupNow() { calls += "now" }
    override suspend fun pause() { calls += "pause" }
    override suspend fun resume() { calls += "resume" }
    override suspend fun retryFailed() { calls += "retry" }
    override fun refreshPermissions() { calls += "refresh" }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun vm(repo: RecordingBackup) = BackupViewModel(repo, FakeAccountRepository(), FakeBucketRepository())

    @Test
    fun settingsAreWrittenToTheConfig() = runTest {
        val repo = RecordingBackup()
        val vm = vm(repo)
        vm.setWifiOnly(false)
        vm.setChargingOnly(true)
        vm.setIncludeVideos(false)
        vm.setLayout(BackupLayout.Flat)
        vm.setAlbums(setOf("1", "2"))
        val c = repo.config.value
        assertEquals(false, c.wifiOnly)
        assertEquals(true, c.chargingOnly)
        assertEquals(false, c.includeVideos)
        assertEquals(BackupLayout.Flat, c.layout)
        assertEquals(setOf("1", "2"), c.albumIds)
    }

    @Test
    fun enableAndDisable() = runTest {
        val repo = RecordingBackup()
        val vm = vm(repo)
        vm.enable(onlyAfterMillis = 42L)
        assertTrue(repo.config.value.enabled)
        assertEquals(42L, repo.config.value.onlyAfterMillis)
        vm.enable(onlyAfterMillis = null)
        assertNull(repo.config.value.onlyAfterMillis)
        vm.disable()
        assertEquals(false, repo.config.value.enabled)
    }

    @Test
    fun estimateIgnoresTheScopeAlreadySaved() = runTest {
        val repo = RecordingBackup()
        val vm = vm(repo)
        vm.loadEstimate(BackupConfig(onlyAfterMillis = 99L))
        assertNull(repo.estimates.single().onlyAfterMillis)
        assertEquals(ScopeEstimate.Ready(12, 3_000), vm.estimate.value)
    }

    @Test
    fun buttonsReachTheRepository() = runTest {
        val repo = RecordingBackup()
        val vm = vm(repo)
        vm.backupNow(); vm.pause(); vm.resume(); vm.retryFailed(); vm.refreshPermissions()
        assertEquals(listOf("now", "pause", "resume", "retry", "refresh"), repo.calls)
    }

    @Test
    fun defaultTargetIsTheFirstSpaceOfTheCurrentAccount() = runTest {
        val vm = vm(RecordingBackup())
        val (accountId, location) = vm.defaultTarget("相册备份/Pixel 8/")!!
        assertEquals(FakeData.account.id, accountId)
        assertEquals("相册备份/Pixel 8/", location.prefix)
        assertEquals(FakeData.buckets.first().ref, location.bucket)
    }

    @Test
    fun deletedAccountIsReported() {
        val config = BackupConfig(accountId = "gone")
        val s = backupUiState(config, BackupStatus(), listOf(FakeData.account), emptyList(), emptyList())
        assertTrue(s.accountMissing)
        assertNull(s.accountName)
        val ok = backupUiState(config.copy(accountId = FakeData.account.id), BackupStatus(), listOf(FakeData.account), emptyList(), emptyList())
        assertEquals(false, ok.accountMissing)
        assertNotNull(ok.accountName)
    }
}
