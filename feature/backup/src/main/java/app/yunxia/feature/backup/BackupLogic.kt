package app.yunxia.feature.backup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupLayout
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.Location
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.MediaAlbum
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.format.formatCount
import app.yunxia.core.designsystem.format.formatShortDate
import app.yunxia.core.oss.StorageClass
import java.time.Instant
import java.time.ZoneId

// ---------- Permissions ----------

/** How much of the photo library the app can read. */
internal enum class MediaAccess {
    None,
    /** Android 14 「仅允许部分照片」. */
    Selected,
    /** Photos are readable but videos are not, while videos are included in the backup. */
    NoVideos,
    Full,
}

/** Runtime permissions to request for reading photos and videos, by API level. */
internal fun mediaPermissions(sdk: Int): Array<String> = when {
    sdk >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
    )
    sdk >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

/** The permission that keeps the GPS location in photos (Android 10+), or null when not needed. */
internal fun locationPermission(sdk: Int): String? =
    if (sdk >= 29) Manifest.permission.ACCESS_MEDIA_LOCATION else null

/** Pure mapping from granted permissions to [MediaAccess]. */
internal fun mediaAccessOf(sdk: Int, includeVideos: Boolean, isGranted: (String) -> Boolean): MediaAccess = when {
    sdk < 33 -> if (isGranted(Manifest.permission.READ_EXTERNAL_STORAGE)) MediaAccess.Full else MediaAccess.None
    isGranted(Manifest.permission.READ_MEDIA_IMAGES) ->
        if (includeVideos && !isGranted(Manifest.permission.READ_MEDIA_VIDEO)) MediaAccess.NoVideos else MediaAccess.Full
    sdk >= 34 && isGranted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.Selected
    else -> MediaAccess.None
}

internal fun Context.mediaAccess(includeVideos: Boolean, sdk: Int = Build.VERSION.SDK_INT): MediaAccess =
    mediaAccessOf(sdk, includeVideos) { isGranted(it) }

internal fun Context.locationGranted(sdk: Int = Build.VERSION.SDK_INT): Boolean =
    locationPermission(sdk)?.let { isGranted(it) } ?: true

private fun Context.isGranted(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** What the page knows about the permissions; [asked] means the system dialog was already shown on this page. */
internal data class PermissionUi(
    val media: MediaAccess = MediaAccess.Full,
    val locationGranted: Boolean = true,
    val mediaAsked: Boolean = false,
    val locationAsked: Boolean = false,
)

// ---------- Turning backup on ----------

/** Steps of the guided 「开启备份」 flow, in order. */
internal enum class EnableStep { MediaPermission, LocationPermission, Target, Albums, Scope }

/**
 * The next step still needed to turn backup on, given what is already granted and configured.
 * Partial photo access does not block (the problem card explains it); a denied location permission is asked only once.
 */
internal fun nextEnableStep(
    permission: PermissionUi,
    config: BackupConfig,
    sdk: Int,
    after: EnableStep? = null,
): EnableStep {
    val order = EnableStep.entries
    val from = if (after == null) 0 else order.indexOf(after) + 1
    for (step in order.drop(from)) {
        val needed = when (step) {
            EnableStep.MediaPermission -> permission.media == MediaAccess.None
            EnableStep.LocationPermission ->
                locationPermission(sdk) != null && !permission.locationGranted && !permission.locationAsked
            EnableStep.Target -> config.accountId == null || config.location == null
            EnableStep.Albums -> config.albumIds.isEmpty()
            EnableStep.Scope -> true
        }
        if (needed) return step
    }
    return EnableStep.Scope
}

// ---------- Copy ----------

internal enum class BackupButton(val label: String) {
    BackupNow("立即备份"), Pause("暂停"), Resume("继续"),
}

/** The one button under the state line, or null when nothing can be done from there. */
internal fun primaryButton(state: BackupState): BackupButton? = when (state) {
    BackupState.Idle, BackupState.NeedsAttention -> BackupButton.BackupNow
    BackupState.Scanning, BackupState.Running, BackupState.WaitingForWifi,
    BackupState.WaitingForCharging, BackupState.WaitingForNetwork -> BackupButton.Pause
    BackupState.Paused -> BackupButton.Resume
    BackupState.Off, BackupState.NeedsPermission -> null
}

/** The status the page shows: a disabled backup is 「未开启」 whatever the engine last reported. */
internal fun effectiveState(config: BackupConfig, status: BackupStatus): BackupState =
    if (!config.enabled) BackupState.Off else status.state

/** Big state line: 「已备份 1,284 项」 / 「正在备份 23 / 120」 / 「等待 Wi-Fi」 … */
internal fun statusHeadline(state: BackupState, status: BackupStatus): String = when (state) {
    BackupState.Off -> "备份未开启"
    BackupState.Idle -> "已备份 ${formatCount(status.backedUpCount.toLong())} 项"
    BackupState.Scanning -> "正在检查新照片"
    BackupState.Running ->
        if (status.runTotal > 0) "正在备份 ${status.runDone} / ${status.runTotal}" else "正在备份"
    BackupState.WaitingForWifi -> "等待 Wi-Fi"
    BackupState.WaitingForCharging -> "等待充电"
    BackupState.WaitingForNetwork -> "等待网络"
    BackupState.Paused -> "已暂停"
    BackupState.NeedsPermission -> "需要照片权限"
    BackupState.NeedsAttention -> status.error?.title ?: "备份已停止"
}

/** Line under the state: the current file, or why it waits. Null when there is nothing to add. */
internal fun statusDetail(state: BackupState, status: BackupStatus, config: BackupConfig): String? {
    val pending = status.pendingCount
    return when (state) {
        BackupState.Off -> "打开下面的开关，新拍的照片和视频会自动备份到你的 OSS。"
        BackupState.Idle -> if (pending > 0) "还有 $pending 项等待备份" else null
        BackupState.Scanning -> "正在对比手机和云端，已有的文件不会重复上传"
        BackupState.Running -> status.currentName
        BackupState.WaitingForWifi ->
            "连上 Wi-Fi 后自动继续" + pendingSuffix(pending) + if (config.wifiOnly) "。想用流量备份，请关闭下面的「只在 Wi-Fi 下备份」" else ""
        BackupState.WaitingForCharging ->
            "接上充电器后自动继续" + pendingSuffix(pending) + "。想随时备份，请关闭下面的「只在充电时备份」"
        BackupState.WaitingForNetwork -> "网络恢复后自动继续" + pendingSuffix(pending)
        BackupState.Paused -> "点「继续」恢复备份" + pendingSuffix(pending)
        BackupState.NeedsPermission -> "允许读取照片和视频后才能继续备份"
        BackupState.NeedsAttention -> "备份已停止。处理下面的问题后，点「立即备份」继续"
    }
}

private fun pendingSuffix(pending: Int) = if (pending > 0) "，还有 $pending 项等待备份" else ""

/** 「上次完成 今天 21:14」, null when it never completed. */
internal fun lastCompletedLine(status: BackupStatus, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String? =
    status.lastCompletedAtMillis?.let { "上次完成 " + formatShortDate(it, nowMillis, zone) }

/** 「当前待备份约 1.2 GB（共 320 项）」. */
internal fun pendingFooter(status: BackupStatus): String =
    if (status.pendingCount <= 0) "当前没有待备份的照片和视频"
    else "当前待备份约 ${formatBytes(status.pendingBytes)}（共 ${formatCount(status.pendingCount.toLong())} 项）"

// ---------- Target ----------

/** 「相册备份/Pixel 8/」; characters that cannot sit in a folder name become 「-」. */
internal fun defaultBackupFolder(deviceModel: String?): String {
    val clean = (deviceModel ?: "").map { if (it == '/' || it == '\\' || it.isISOControl()) '-' else it }
        .joinToString("").trim().trim('.', '-').ifEmpty { "手机" }
    return "相册备份/$clean/"
}

/** Example path of one photo, e.g. 「相册备份/Pixel 8/2026/12/IMG_0412.jpg」. */
internal fun layoutExample(
    layout: BackupLayout,
    folderPrefix: String,
    nowMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val base = folderPrefix.ifEmpty { "" }
    return when (layout) {
        BackupLayout.Flat -> "${base}IMG_0412.jpg"
        BackupLayout.YearMonth -> {
            val d = Instant.ofEpochMilli(nowMillis).atZone(zone)
            "$base${d.year}/${"%02d".format(d.monthValue)}/IMG_0412.jpg"
        }
    }
}

internal val LayoutChoices = listOf(BackupLayout.YearMonth to "按年月", BackupLayout.Flat to "不分文件夹")

internal val StorageChoices = listOf(StorageClass.Standard to "标准", StorageClass.IA to "低频访问")

internal fun storageHint(storageClass: StorageClass): String = when (storageClass) {
    StorageClass.IA -> "低频访问单价更低，但文件最短保存 30 天，读取时还要另付取回费用。适合很少翻看的照片。"
    else -> "标准存储随时可读，没有最短保存期，适合经常查看的照片。"
}

// ---------- Albums ----------

/** Camera first, then the biggest albums. */
internal fun sortAlbums(albums: List<MediaAlbum>): List<MediaAlbum> =
    albums.sortedWith(compareByDescending<MediaAlbum> { it.isCamera }.thenByDescending { it.imageCount + it.videoCount })

/** Albums ticked when the user has not chosen any yet: the camera. */
internal fun defaultAlbumIds(albums: List<MediaAlbum>): Set<String> =
    albums.filter { it.isCamera }.map { it.id }.toSet()

internal fun MediaAlbum.itemCount(includeVideos: Boolean) = imageCount + if (includeVideos) videoCount else 0

/** 「1,284 张照片 · 36 个视频 · 5.2 GB」. */
internal fun albumSubtitle(album: MediaAlbum, includeVideos: Boolean): String = buildList {
    add("${formatCount(album.imageCount.toLong())} 张照片")
    if (includeVideos && album.videoCount > 0) add("${formatCount(album.videoCount.toLong())} 个视频")
    add(formatBytes(album.totalBytes))
}.joinToString(" · ")

/** Subtitle of the 相册 row: 「相机、截图」 / 「相机、截图等 3 个相册」 / 「未选择」. */
internal fun albumsSummary(albums: List<MediaAlbum>, selected: Set<String>): String {
    if (selected.isEmpty()) return "未选择，点这里选择"
    val names = sortAlbums(albums).filter { it.id in selected }.map { it.name }
    if (names.isEmpty()) return "已选 ${selected.size} 个相册"
    return if (names.size <= 2) names.joinToString("、") else names.take(2).joinToString("、") + "等 ${names.size} 个相册"
}

// ---------- Backup scope ----------

/** Label of the choice that also backs up what is already on the phone. */
internal fun existingScopeLabel(count: Int, bytes: Long): String =
    "同时备份已有的 ${formatCount(count.toLong())} 张（${formatBytes(bytes)}）"

internal const val NewOnlyLabel = "只备份之后的新照片"

// ---------- Encrypted vaults (0.7) ----------

internal const val BACKUP_VAULT_REASON = "相册备份暂不支持保险箱，后续版本支持"

/** True when [location] of [accountId] lies in a known vault (vaults are known for the active account only). */
internal fun locationInVault(
    vaults: List<app.yunxia.core.data.Vault>, activeAccountId: String?, accountId: String?, location: Location?,
): Boolean = location != null && accountId != null && accountId == activeAccountId &&
    vaults.any { it.root.bucket == location.bucket && location.prefix.startsWith(it.root.prefix) }
