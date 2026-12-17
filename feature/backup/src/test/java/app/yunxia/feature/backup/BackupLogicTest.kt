package app.yunxia.feature.backup

import android.Manifest
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupLayout
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.MediaAlbum
import app.yunxia.core.data.UiError
import app.yunxia.core.oss.BucketRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class BackupLogicTest {
    private val configured = BackupConfig(
        accountId = "a", location = Location(BucketRef("b", "oss-cn-hangzhou"), "相册备份/Pixel 8/"), albumIds = setOf("1"),
    )

    @Test
    fun permissionsFollowTheApiLevel() {
        assertEquals(
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
            mediaPermissions(34).toList(),
        )
        assertEquals(
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO),
            mediaPermissions(33).toList(),
        )
        assertEquals(listOf(Manifest.permission.READ_EXTERNAL_STORAGE), mediaPermissions(32).toList())
        assertEquals(Manifest.permission.ACCESS_MEDIA_LOCATION, locationPermission(29))
        assertNull(locationPermission(28))
    }

    @Test
    fun mediaAccessMapping() {
        val all = setOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        assertEquals(MediaAccess.Full, mediaAccessOf(34, true) { it in all })
        assertEquals(MediaAccess.NoVideos, mediaAccessOf(34, true) { it == Manifest.permission.READ_MEDIA_IMAGES })
        assertEquals(MediaAccess.Full, mediaAccessOf(34, false) { it == Manifest.permission.READ_MEDIA_IMAGES })
        assertEquals(MediaAccess.Selected, mediaAccessOf(34, true) { it == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED })
        assertEquals(MediaAccess.None, mediaAccessOf(33, true) { it == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED })
        assertEquals(MediaAccess.Full, mediaAccessOf(30, true) { it == Manifest.permission.READ_EXTERNAL_STORAGE })
        assertEquals(MediaAccess.None, mediaAccessOf(30, true) { false })
    }

    @Test
    fun enableFlowAsksForPermissionsThenTargetThenAlbumsThenScope() {
        val none = PermissionUi(media = MediaAccess.None, locationGranted = false)
        val empty = BackupConfig()
        assertEquals(EnableStep.MediaPermission, nextEnableStep(none, empty, 34))
        assertEquals(EnableStep.LocationPermission, nextEnableStep(none, empty, 34, EnableStep.MediaPermission))
        assertEquals(EnableStep.Target, nextEnableStep(none, empty, 34, EnableStep.LocationPermission))
        assertEquals(EnableStep.Albums, nextEnableStep(none, empty.copy(accountId = "a", location = configured.location), 34, EnableStep.Target))
        assertEquals(EnableStep.Scope, nextEnableStep(none, configured, 34, EnableStep.Albums))
    }

    @Test
    fun enableFlowSkipsWhatIsAlreadyDone() {
        val ok = PermissionUi()
        assertEquals(EnableStep.Scope, nextEnableStep(ok, configured, 34))
        // Partial access and a refused location permission do not block, and location is not asked twice.
        val partial = PermissionUi(media = MediaAccess.Selected, locationGranted = false, locationAsked = true)
        assertEquals(EnableStep.Scope, nextEnableStep(partial, configured, 34))
        // No location permission exists before Android 10.
        assertEquals(EnableStep.Scope, nextEnableStep(PermissionUi(locationGranted = false), configured, 28))
        assertEquals(EnableStep.Albums, nextEnableStep(ok, configured.copy(albumIds = emptySet()), 34))
    }

    @Test
    fun headlines() {
        val s = BackupStatus(backedUpCount = 1284, runDone = 23, runTotal = 120)
        assertEquals("已备份 1,284 项", statusHeadline(BackupState.Idle, s))
        assertEquals("正在备份 23 / 120", statusHeadline(BackupState.Running, s))
        assertEquals("正在备份", statusHeadline(BackupState.Running, BackupStatus()))
        assertEquals("等待 Wi-Fi", statusHeadline(BackupState.WaitingForWifi, s))
        assertEquals("需要照片权限", statusHeadline(BackupState.NeedsPermission, s))
        assertEquals("备份已停止", statusHeadline(BackupState.NeedsAttention, s))
        val err = UiError(ErrorKind.AccessDenied, "没有写入权限", "m")
        assertEquals("没有写入权限", statusHeadline(BackupState.NeedsAttention, s.copy(error = err)))
        assertEquals("备份未开启", statusHeadline(BackupState.Off, s))
    }

    @Test
    fun disabledConfigAlwaysShowsOff() {
        val running = BackupStatus(BackupState.Running)
        assertEquals(BackupState.Off, effectiveState(BackupConfig(enabled = false), running))
        assertEquals(BackupState.Running, effectiveState(BackupConfig(enabled = true), running))
    }

    @Test
    fun buttonsFollowTheState() {
        assertEquals(BackupButton.BackupNow, primaryButton(BackupState.Idle))
        assertEquals(BackupButton.Pause, primaryButton(BackupState.Running))
        assertEquals(BackupButton.Pause, primaryButton(BackupState.WaitingForWifi))
        assertEquals(BackupButton.Resume, primaryButton(BackupState.Paused))
        assertNull(primaryButton(BackupState.Off))
        assertNull(primaryButton(BackupState.NeedsPermission))
    }

    @Test
    fun detailLines() {
        val s = BackupStatus(pendingCount = 97, currentName = "IMG_1.jpg")
        assertEquals("IMG_1.jpg", statusDetail(BackupState.Running, s, configured))
        assertEquals("还有 97 项等待备份", statusDetail(BackupState.Idle, s, configured))
        assertNull(statusDetail(BackupState.Idle, BackupStatus(), configured))
        assertTrue(statusDetail(BackupState.WaitingForWifi, s, configured.copy(wifiOnly = true))!!.startsWith("连上 Wi-Fi 后自动继续，还有 97 项"))
    }

    @Test
    fun footerShowsSizeAndCount() {
        assertEquals("当前没有待备份的照片和视频", pendingFooter(BackupStatus()))
        assertEquals("当前待备份约 1.2 GB（共 320 项）", pendingFooter(BackupStatus(pendingCount = 320, pendingBytes = 1_288_490_189)))
    }

    @Test
    fun defaultFolderUsesTheModel() {
        assertEquals("相册备份/Pixel 8/", defaultBackupFolder("Pixel 8"))
        assertEquals("相册备份/SM-S9-1/", defaultBackupFolder(" SM-S9/1 "))
        assertEquals("相册备份/手机/", defaultBackupFolder(null))
        assertEquals("相册备份/手机/", defaultBackupFolder("  / "))
    }

    @Test
    fun layoutExamples() {
        val at = 1_797_455_640_000L // 2026-12-16 21:14 UTC
        assertEquals("相册备份/Pixel 8/2026/12/IMG_0412.jpg", layoutExample(BackupLayout.YearMonth, "相册备份/Pixel 8/", at, ZoneOffset.UTC))
        assertEquals("相册备份/Pixel 8/IMG_0412.jpg", layoutExample(BackupLayout.Flat, "相册备份/Pixel 8/", at, ZoneOffset.UTC))
    }

    private fun album(id: String, name: String, images: Int, videos: Int = 0, camera: Boolean = false) =
        MediaAlbum(id, name, images, videos, images * 3_000_000L, camera, null)

    @Test
    fun albumsSortCameraFirstThenBySize() {
        val list = listOf(album("2", "微信", 50), album("3", "截图", 400), album("1", "相机", 10, camera = true))
        assertEquals(listOf("1", "3", "2"), sortAlbums(list).map { it.id })
        assertEquals(setOf("1"), defaultAlbumIds(list))
    }

    @Test
    fun albumTexts() {
        val a = album("1", "相机", 1204, 36, true)
        assertEquals("1,204 张照片 · 36 个视频 · 3.4 GB", albumSubtitle(a, true))
        assertEquals("1,204 张照片 · 3.4 GB", albumSubtitle(a, false))
        assertEquals(1240, a.itemCount(true))
        assertEquals(1204, a.itemCount(false))

        val list = listOf(a, album("2", "截图", 400), album("3", "微信", 50))
        assertEquals("未选择，点这里选择", albumsSummary(list, emptySet()))
        assertEquals("相机", albumsSummary(list, setOf("1")))
        assertEquals("相机、截图", albumsSummary(list, setOf("1", "2")))
        assertEquals("相机、截图等 3 个相册", albumsSummary(list, setOf("1", "2", "3")))
        assertEquals("已选 2 个相册", albumsSummary(emptyList(), setOf("1", "2")))
    }

    @Test
    fun scopeLabelShowsCountAndSize() {
        assertEquals("同时备份已有的 1,284 张（5.2 GB）", existingScopeLabel(1284, 5_583_457_485))
    }

    @Test
    fun storageHintMentionsMinimumDays() {
        assertTrue(storageHint(app.yunxia.core.oss.StorageClass.IA).contains("30 天"))
        assertFalse(storageHint(app.yunxia.core.oss.StorageClass.Standard).contains("30 天"))
    }

    // ---------- Problems ----------

    private fun ui(status: BackupStatus = BackupStatus(BackupState.Idle), config: BackupConfig = configured.copy(enabled = true)) =
        BackupUiState(config = config, status = status)

    @Test
    fun noProblemsWhenEverythingWorks() {
        assertTrue(problemsOf(ui(), PermissionUi(), BackupState.Idle, 34).isEmpty())
    }

    @Test
    fun noProblemsBeforeTheUserStarted() {
        assertTrue(problemsOf(BackupUiState(), PermissionUi(media = MediaAccess.None), BackupState.Off, 34).isEmpty())
    }

    @Test
    fun permissionProblems() {
        val partial = problemsOf(ui(), PermissionUi(media = MediaAccess.Selected), BackupState.Idle, 34)
        assertEquals(listOf(Problem.Media(MediaAccess.Selected, false)), partial)
        val engineSaysPartial = problemsOf(ui(BackupStatus(partialMediaAccess = true)), PermissionUi(), BackupState.Idle, 34)
        assertEquals(listOf(Problem.Media(MediaAccess.Selected, false)), engineSaysPartial)
        val needs = problemsOf(ui(BackupStatus(BackupState.NeedsPermission)), PermissionUi(), BackupState.NeedsPermission, 34)
        assertEquals(listOf(Problem.Media(MediaAccess.None, false)), needs)
        val asked = problemsOf(ui(), PermissionUi(media = MediaAccess.None, mediaAsked = true), BackupState.Idle, 34)
        assertEquals(listOf(Problem.Media(MediaAccess.None, true)), asked)
    }

    @Test
    fun locationAndFailureProblems() {
        val p = problemsOf(ui(BackupStatus(failedCount = 3, locationRedacted = true)), PermissionUi(), BackupState.Idle, 34)
        assertEquals(listOf(Problem.Location, Problem.Failures(3)), p)
        assertTrue(problemsOf(ui(BackupStatus(locationRedacted = true)), PermissionUi(), BackupState.Idle, 28).isEmpty())
        assertEquals(listOf(Problem.Location), problemsOf(ui(), PermissionUi(locationGranted = false), BackupState.Idle, 34))
    }

    @Test
    fun attentionShowsTheError() {
        val err = UiError(ErrorKind.AccessDenied, "没有写入权限", "m", code = "AccessDenied", suggestedPolicy = "{}")
        val p = problemsOf(ui(BackupStatus(BackupState.NeedsAttention, error = err)), PermissionUi(), BackupState.NeedsAttention, 34)
        assertEquals(listOf(Problem.Attention(err)), p)
    }

    @Test
    fun backupTurnedOffBecauseItsAccountWasRemovedSaysWhy() {
        // The data layer clears the target and turns backup off, keeping the reason in status.error.
        val err = UiError(ErrorKind.NotFound, "备份目标账号已删除", "请重新选择备份到的账号和文件夹。")
        val state = BackupUiState(config = BackupConfig(albumIds = setOf("1")), status = BackupStatus(BackupState.Off, error = err))
        assertEquals(listOf(Problem.Attention(err)), problemsOf(state, PermissionUi(), BackupState.Off, 34))
        // Off without a reason (turned off by hand) shows nothing.
        assertTrue(problemsOf(BackupUiState(status = BackupStatus(BackupState.Off)), PermissionUi(), BackupState.Off, 34).isEmpty())
    }

    @Test
    fun missingAccountComesFirst() {
        val state = BackupUiState(config = configured, accountMissing = true)
        assertEquals(Problem.AccountMissing, problemsOf(state, PermissionUi(), BackupState.Off, 34).first())
    }

    @Test
    fun mediaActionLabels() {
        assertEquals("允许读取照片", mediaActionLabel(MediaAccess.None, false))
        assertEquals("允许全部照片", mediaActionLabel(MediaAccess.Selected, false))
        assertEquals("允许读取视频", mediaActionLabel(MediaAccess.NoVideos, false))
        assertEquals("去系统设置里允许", mediaActionLabel(MediaAccess.None, true))
    }

    @Test
    fun targetSubtitle() {
        assertEquals("未设置，点这里选择", targetSubtitle(BackupConfig(), null))
        assertEquals("个人博客 · b/相册备份/Pixel 8/", targetSubtitle(configured, "个人博客"))
    }
}
