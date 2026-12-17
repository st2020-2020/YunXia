package app.yunxia.feature.upload

import android.Manifest
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FilePage
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.Location
import app.yunxia.core.data.NamingRule
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.fake.FakeAccountRepository
import app.yunxia.core.data.fake.FakeBucketRepository
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeObjectRepository
import app.yunxia.core.data.fake.FakeSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneOffset

class QuickUploadLogicTest {
    private val granted = { allowed: Set<String> -> { p: String -> p in allowed } }

    @Test fun photoPermissionsFollowTheApiLevel() {
        assertArrayEquals(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), photoPermissions(32))
        assertArrayEquals(arrayOf(Manifest.permission.READ_MEDIA_IMAGES), photoPermissions(33))
        assertArrayEquals(
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
            photoPermissions(34),
        )
    }

    @Test fun photoAccessDistinguishesPartialFromFull() {
        assertEquals(PhotoAccess.Full, photoAccessOf(32, granted(setOf(Manifest.permission.READ_EXTERNAL_STORAGE))))
        assertEquals(PhotoAccess.None, photoAccessOf(32, granted(emptySet())))
        assertEquals(PhotoAccess.Full, photoAccessOf(34, granted(setOf(Manifest.permission.READ_MEDIA_IMAGES))))
        assertEquals(
            PhotoAccess.Partial, photoAccessOf(34, granted(setOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))),
        )
        // The selected-photos permission does not exist before Android 14.
        assertEquals(
            PhotoAccess.None, photoAccessOf(33, granted(setOf(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))),
        )
        assertEquals(PhotoAccess.None, photoAccessOf(33, granted(setOf(Manifest.permission.READ_EXTERNAL_STORAGE))))
    }

    @Test fun screenshotQueryUsesRelativePathFromAndroid10() {
        val q = screenshotQuery(30)
        assertTrue(q.selection.contains("relative_path LIKE ?"))
        assertFalse(q.selection.contains("_data"))
        assertEquals(q.selection.count { it == '?' }, q.args.size)
        assertEquals("%Screenshots%", q.args.first())
        assertEquals("image/%", q.args.last())
        assertTrue(q.args.contains("Screenshots"))
    }

    @Test fun screenshotQueryFallsBackToFilePathBeforeAndroid10() {
        val q = screenshotQuery(28)
        assertTrue(q.selection.contains("_data LIKE ?"))
        assertFalse(q.selection.contains("relative_path"))
        assertEquals(q.selection.count { it == '?' }, q.args.size)
    }

    @Test fun relativeTimeReadsNaturally() {
        val now = 1_796_900_000_000L
        val utc = ZoneOffset.UTC
        assertEquals("刚刚", formatRelativeTime(now - 20_000, now, utc))
        assertEquals("刚刚", formatRelativeTime(now + 5_000, now, utc))
        assertEquals("1 分钟前", formatRelativeTime(now - 60_000, now, utc))
        assertEquals("2 分钟前", formatRelativeTime(now - 150_000, now, utc))
        assertEquals("59 分钟前", formatRelativeTime(now - 59 * 60_000L - 59_000, now, utc))
        assertEquals("1 小时前", formatRelativeTime(now - 3_600_000, now, utc))
        assertEquals("23 小时前", formatRelativeTime(now - 23 * 3_600_000L, now, utc))
        assertEquals("1 天前", formatRelativeTime(now - 86_400_000, now, utc))
        assertEquals("6 天前", formatRelativeTime(now - 6 * 86_400_000L, now, utc))
        assertEquals("12-02 10:53", formatRelativeTime(now - 8 * 86_400_000L, now, utc))
    }

    @Test fun startedMessageMentionsLinksOnlyWhenTheyAreCopied() {
        assertEquals("已开始上传 3 个文件，完成后自动复制链接", quickUploadStartedMessage(3, true))
        assertEquals("已开始上传 1 个文件", quickUploadStartedMessage(1, false))
    }

    @Test fun targetSubtitleShowsAccountAndPath() {
        val target = Location(FakeData.bucket, "shots/")
        assertEquals("未设置，点这里选择", quickTargetSubtitle(QuickUploadSettings(), null))
        assertEquals("个人博客 · photos-prod/shots/", quickTargetSubtitle(QuickUploadSettings("a", target), "个人博客"))
        assertEquals("photos-prod/", quickTargetLabel(Location(FakeData.bucket)))
    }

    @Test fun photoCopyExplainsPartialAccess() {
        assertTrue(photoStatusText(PhotoPermissionUi(PhotoAccess.Partial, false, 34)).contains("可能找不到最新截图"))
        assertTrue(photoStatusText(PhotoPermissionUi(PhotoAccess.None, false, 34)).contains("仅允许部分照片"))
        assertFalse(photoStatusText(PhotoPermissionUi(PhotoAccess.None, false, 31)).contains("仅允许部分照片"))
        assertNull(photoActionLabel(PhotoPermissionUi(PhotoAccess.Full, false, 34)))
        assertEquals("允许读取照片", photoActionLabel(PhotoPermissionUi(PhotoAccess.None, false, 34)))
        assertEquals("允许全部照片", photoActionLabel(PhotoPermissionUi(PhotoAccess.Partial, false, 34)))
        assertEquals("去系统设置里允许", photoActionLabel(PhotoPermissionUi(PhotoAccess.None, true, 34)))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class QuickUploadViewModelTest {
    private val first = FakeData.account
    private val second = first.copy(id = "second", name = "")
    private val accounts = FakeAccountRepository(listOf(first, second))

    @Before fun setup() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun everyChangeIsPersistedWithoutTouchingOtherSettings() = runTest {
        val settings = FakeSettingsRepository()
        val vm = QuickUploadViewModel(settings, accounts)
        assertEquals(NamingRule.Timestamp, settings.settings.value.quickUpload.naming)
        assertEquals(LinkFormat.Markdown, settings.settings.value.quickUpload.linkFormat)
        val target = Location(FakeData.bucket, "shots/")
        vm.setTarget(first.id, target)
        vm.setNaming(NamingRule.Random)
        vm.setLinkFormat(null)
        vm.setCompress(true)
        val saved = settings.settings.value.quickUpload
        assertEquals(QuickUploadSettings(first.id, target, NamingRule.Random, null, true), saved)
        assertTrue(saved.configured)
        assertEquals(app.yunxia.core.data.AppSettings().copy(quickUpload = saved), settings.settings.value)
    }

    @Test fun removedAccountIsReportedSoTheUserCanPickAgain() {
        val target = Location(FakeData.bucket)
        val ok = quickUploadState(QuickUploadSettings(first.id, target), listOf(first))
        assertEquals(first.label(), ok.accountName)
        assertFalse(ok.accountMissing)
        val gone = quickUploadState(QuickUploadSettings("deleted", target), listOf(first))
        assertNull(gone.accountName)
        assertTrue(gone.accountMissing)
        assertFalse(quickUploadState(QuickUploadSettings(), listOf(first)).accountMissing)
        assertEquals(second.accessKeyIdMasked, second.label())
    }

    private val folderA = FileItem.Folder("a", Location(FakeData.bucket, "a/"))
    private val folderB = FileItem.Folder("b", Location(FakeData.bucket, "a/b/"))
    private val objects = FakeObjectRepository(FilePage(listOf(folderA, folderB), null))

    private fun picker(list: List<app.yunxia.core.data.Account>, id: String? = null, at: Location? = null) =
        TargetPickerViewModel(list, id, at, FakeBucketRepository(), objects)

    @Test fun singleAccountSkipsTheAccountStep() = runTest {
        val vm = picker(listOf(first))
        val s = vm.state.value
        assertEquals(first.id, s.accountId)
        assertNull(s.location)
        assertTrue(s.spaces.isNotEmpty())
        assertFalse(s.canGoUp)
    }

    @Test fun walksAccountToSpaceToFolderAndBack() = runTest {
        val vm = picker(listOf(first, second))
        assertNull(vm.state.value.accountId)
        vm.chooseAccount(second.id)
        assertEquals(second.id, vm.state.value.accountId)
        assertTrue(vm.state.value.canGoUp)
        vm.open(Location(FakeData.bucket))
        assertEquals(listOf(folderA, folderB), vm.state.value.folders)
        vm.open(Location(FakeData.bucket, "a/b/"))
        vm.up()
        assertEquals("a/", vm.state.value.location?.prefix)
        vm.up()
        assertEquals("", vm.state.value.location?.prefix)
        vm.up()
        assertNull(vm.state.value.location)
        assertTrue(vm.state.value.spaces.isNotEmpty())
        vm.up()
        assertNull(vm.state.value.accountId)
    }

    @Test fun reopensAtTheSavedFolderOfTheSavedAccount() = runTest {
        val at = Location(FakeData.bucket, "a/")
        val vm = picker(listOf(first, second), second.id, at)
        assertEquals(second.id, vm.state.value.accountId)
        assertEquals(at, vm.state.value.location)
        assertEquals(2, vm.state.value.folders.size)
        // A saved folder belongs to its account: an unknown account never inherits it.
        val other = picker(listOf(first, second), "deleted", at)
        assertNull(other.state.value.accountId)
    }
}
