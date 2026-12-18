package app.yunxia.feature.preview

import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.fake.FakeAccountRepository
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeDataGraph
import app.yunxia.core.data.fake.FakeObjectRepository
import app.yunxia.core.data.fake.FakeVaultRepository
import app.yunxia.core.data.fake.FakeVaults
import app.yunxia.core.oss.BucketRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class PreviewVaultTest {
    @get:Rule val cache = TemporaryFolder()
    private val otherVault = FakeVaults.unlocked.copy(
        id = "other", root = app.yunxia.core.data.Location(FakeData.bucket, "别处/"),
    )
    private val vaults = FakeVaultRepository(listOf(FakeVaults.unlocked, otherVault))
    private val bucket: BucketRef = FakeData.bucket
    private val graph = FakeDataGraph(
        accounts = FakeAccountRepository(listOf(FakeData.account)),
        objects = object : ObjectRepository by FakeObjectRepository() {
            override suspend fun details(bucket: BucketRef, key: String) = FakeObjectRepository().details(bucket, key)
                .let { it.copy(file = it.file.copy(encrypted = true)) }

            override suspend fun readText(bucket: BucketRef, key: String, maxBytes: Long) = "秘密内容"
        },
        vaults = vaults,
    )

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun lockingTheVaultClosesThePreviewAndDropsDecryptedContent() = runBlocking {
        val vm = PreviewViewModel(graph, FakeData.account.id, bucket, "私密/笔记.txt", cache.root)
        withTimeout(5_000) { vm.state.first { it.content is ContentState.Text } }
        vaults.lock(FakeVaults.unlocked.id)
        val state = vm.state.first { it.returnToBrowser }
        assertEquals(ContentState.None, state.content)
        assertNull(state.file)
        assertEquals(ErrorKind.VaultLocked, state.error?.kind)
    }

    @Test fun plainFilesInsideAVaultStayOpenWhenItLocks() = runBlocking {
        val plainGraph = FakeDataGraph(
            accounts = FakeAccountRepository(listOf(FakeData.account)),
            objects = object : ObjectRepository by FakeObjectRepository() {
                override suspend fun readText(bucket: BucketRef, key: String, maxBytes: Long) = "公开内容"
            },
            vaults = vaults,
        )
        val vm = PreviewViewModel(plainGraph, FakeData.account.id, bucket, "私密/普通.txt", cache.root)
        withTimeout(5_000) { vm.state.first { it.content is ContentState.Text } }
        vaults.lock(FakeVaults.unlocked.id)
        assertFalse(vm.state.value.returnToBrowser)
    }

    @Test fun otherVaultsLockingDoesNotCloseThePreview() = runBlocking {
        val vm = PreviewViewModel(graph, FakeData.account.id, bucket, "私密/笔记.txt", cache.root)
        withTimeout(5_000) { vm.state.first { it.content is ContentState.Text } }
        vaults.lock(otherVault.id)
        assertFalse(vm.state.value.returnToBrowser)
    }

    @Test fun staleDecryptedCopiesAreSweptWhenAPreviewOpens() {
        val dir = File(cache.root, VAULT_CACHE_DIR).apply { mkdirs() }
        val old = File(dir, "old.pdf").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 2 * 3_600_000L) }
        val fresh = File(dir, "fresh.pdf").apply { writeText("x") }
        PreviewViewModel(graph, FakeData.account.id, bucket, "私密/笔记.txt", cache.root)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }

    @Test fun aGalleryOpenedOnAPlainImageStillClosesWhenItHoldsEncryptedImages() {
        fun img(name: String, encrypted: Boolean) = app.yunxia.core.data.FileItem.File(
            name, bucket, "私密/$name", 10, null, "e", app.yunxia.core.oss.StorageClass.Standard,
            app.yunxia.core.data.FileKind.Image, encrypted = encrypted,
        )
        val plain = img("a.jpg", false)
        val secret = img("b.jpg", true)
        assertTrue(showsVaultContent(PreviewUiState(file = plain, images = listOf(plain, secret))))
        assertFalse(showsVaultContent(PreviewUiState(file = plain, images = listOf(plain))))
        assertTrue(showsVaultContent(PreviewUiState(file = secret)))
        assertTrue(showsVaultContent(PreviewUiState()))
    }

    @Test fun vaultFailureTextsCoverTamperedAndLocked() {
        assertEquals("文件已损坏或被篡改", vaultFailureText(ErrorKind.Tampered)?.title)
        assertTrue(vaultFailureText(ErrorKind.Tampered)!!.message.contains("版本控制"))
        assertEquals("保险箱已锁定", vaultFailureText(ErrorKind.VaultLocked)?.title)
        assertNull(vaultFailureText(ErrorKind.Network))
        assertNull(vaultFailureText(null))
    }

    @Test fun loopbackStatusesMapToVaultErrors() {
        assertEquals(ErrorKind.Tampered, vaultErrorKindForHttp(422))
        assertEquals(ErrorKind.VaultLocked, vaultErrorKindForHttp(423))
        assertNull(vaultErrorKindForHttp(404))
        assertNull(vaultErrorKindForHttp(200))
    }
}
