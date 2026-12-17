package app.yunxia.core.data.fake

import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupEstimate
import app.yunxia.core.data.BackupFailure
import app.yunxia.core.data.BackupLayout
import app.yunxia.core.data.BackupRepository
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.MediaAlbum
import app.yunxia.core.data.UiError
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Sample backup data for previews and tests: enabled, running 23 / 120, two failures. */
object FakeBackupData {
    private const val NOW = 1_796_900_000_000L // 2026-12-10, same "now" as FakeData
    private const val MINUTE = 60_000L

    val config = BackupConfig(
        enabled = true,
        accountId = FakeData.account.id,
        location = Location(FakeData.bucket, "相册备份/Pixel 9/"),
        albumIds = setOf("-1739773001", "540528482"),
        includeVideos = true,
        layout = BackupLayout.YearMonth,
        wifiOnly = true,
        chargingOnly = false,
        onlyAfterMillis = NOW - 30L * 24 * 60 * MINUTE,
    )

    val albums = listOf(
        MediaAlbum("-1739773001", "相机", imageCount = 1_184, videoCount = 96, totalBytes = 9_740_000_000, isCamera = true, coverUri = null),
        MediaAlbum("540528482", "截图", imageCount = 312, videoCount = 4, totalBytes = 410_000_000, isCamera = false, coverUri = null),
        MediaAlbum("1028075469", "微信", imageCount = 2_406, videoCount = 188, totalBytes = 6_120_000_000, isCamera = false, coverUri = null),
        MediaAlbum("-1313584517", "下载", imageCount = 41, videoCount = 0, totalBytes = 52_000_000, isCamera = false, coverUri = null),
    )

    val status = BackupStatus(
        state = BackupState.Running,
        backedUpCount = 1_284,
        pendingCount = 97,
        pendingBytes = 1_288_000_000,
        failedCount = 2,
        runDone = 23,
        runTotal = 120,
        currentName = "IMG_20261210_211402.jpg",
        lastCompletedAtMillis = NOW - 52 * MINUTE,
    )

    val failures = listOf(
        BackupFailure(
            mediaId = 1_000_412,
            displayName = "VID_20261208_190233.mp4",
            error = UiError(ErrorKind.Network, "网络连接失败", "无法连接到 OSS，请检查网络后重试。", retryable = true),
            attempts = 2,
            lastAttemptMillis = NOW - 8 * MINUTE,
        ),
        BackupFailure(
            mediaId = 1_000_377,
            displayName = "IMG_20261207_101530.heic",
            error = UiError(ErrorKind.Unknown, "读写文件失败", "无法读取这张照片。请检查手机剩余空间后重试。", retryable = true),
            attempts = 5,
            lastAttemptMillis = NOW - 41 * MINUTE,
        ),
    )
}

/** In-memory backup: pause/resume/retry change the sample status so previews and UI tests can react. */
class FakeBackupRepository(
    config: BackupConfig = FakeBackupData.config,
    status: BackupStatus = FakeBackupData.status,
    private val albums: List<MediaAlbum> = FakeBackupData.albums,
    failures: List<BackupFailure> = FakeBackupData.failures,
) : BackupRepository {
    override val config = MutableStateFlow(config)
    override val status = MutableStateFlow(status)
    override val failures = MutableStateFlow(failures)

    override suspend fun updateConfig(transform: (BackupConfig) -> BackupConfig) {
        val next = transform(config.value)
        config.value = next
        status.update { s ->
            when {
                !next.enabled -> s.copy(state = BackupState.Off, runDone = 0, runTotal = 0, currentName = null)
                s.state == BackupState.Off -> s.copy(state = BackupState.Idle)
                else -> s
            }
        }
    }

    override suspend fun albums(): List<MediaAlbum> = albums

    override suspend fun estimate(config: BackupConfig): BackupEstimate {
        val selected = albums.filter { it.id in config.albumIds }
        val count = selected.sumOf { it.imageCount + if (config.includeVideos) it.videoCount else 0 }
        val bytes = selected.sumOf { it.totalBytes }
        // "Only new photos" leaves roughly the last month's share.
        return if (config.onlyAfterMillis != null) BackupEstimate(count / 12, bytes / 12) else BackupEstimate(count, bytes)
    }

    override fun backupNow() {
        status.update { it.copy(state = BackupState.Running, error = null) }
    }

    override suspend fun pause() {
        status.update { it.copy(state = BackupState.Paused, runDone = 0, runTotal = 0, currentName = null) }
    }

    override suspend fun resume() {
        status.update { it.copy(state = BackupState.Running) }
    }

    override suspend fun retryFailed() {
        val retried = failures.value.size
        failures.value = emptyList()
        status.update { it.copy(failedCount = 0, pendingCount = it.pendingCount + retried) }
    }

    override fun refreshPermissions() {}
}
