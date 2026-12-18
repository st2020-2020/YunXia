package app.yunxia.feature.settings

import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.Vault
import app.yunxia.core.designsystem.format.formatShortDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val CheckedAt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

/**
 * Subtitle of 存储安全体检: 「2 项高风险 · 12-16 21:14」 / 「有 3 条建议」 / 「一切正常」 / 「未体检」.
 * Same precedence as the checkup page's verdict: Info findings (提示, e.g. access logging) are not advice, and
 * checks that could not run are mentioned so they are never mistaken for a pass.
 */
internal fun securitySubtitle(report: SecurityReport?, zone: ZoneId = ZoneId.systemDefault()): String {
    if (report == null) return "未体检"
    val high = report.count(RiskLevel.High)
    val advice = report.count(RiskLevel.Medium) + report.count(RiskLevel.Low)
    val unknown = report.count(RiskLevel.Unknown)
    return when {
        high > 0 -> "$high 项高风险 · " + CheckedAt.format(Instant.ofEpochMilli(report.checkedAtMillis).atZone(zone))
        advice > 0 -> "有 $advice 条建议"
        unknown > 0 -> "$unknown 项无法检查"
        else -> "一切正常"
    }
}

/** Red dot on the 存储安全体检 row. */
internal fun hasHighRisk(report: SecurityReport?): Boolean = report != null && report.count(RiskLevel.High) > 0

/** Subtitle of 快速上传: the target as `bucket/folder/`, or 「未设置」. */
internal fun quickUploadSubtitle(q: QuickUploadSettings): String {
    val location = q.location
    return if (!q.configured || location == null) "未设置" else location.bucket.name + "/" + location.prefix
}

/**
 * Subtitle of 相册备份: 「已开启 · 上次 21:14 · 待备份 3」 / 「正在备份 23 / 120」 / 「已暂停」 /
 * 「需要处理」 / 「未开启」 / 「已关闭 · 备份目标账号已删除」. Today's time is shown as HH:mm, older ones as a short date.
 */
internal fun backupSubtitle(
    config: BackupConfig,
    status: BackupStatus,
    nowMillis: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    if (!config.enabled || status.state == BackupState.Off) {
        // The app turned it off itself (its target account was removed): say why, as the spec asks.
        return status.error?.let { "已关闭 · ${it.title}" } ?: "未开启"
    }
    return when (status.state) {
        BackupState.Off -> "未开启"
        BackupState.NeedsAttention, BackupState.NeedsPermission -> "需要处理"
        BackupState.Paused -> "已暂停"
        BackupState.Scanning -> "正在检查新照片"
        BackupState.Running ->
            if (status.runTotal > 0) "正在备份 ${status.runDone} / ${status.runTotal}" else "正在备份"
        BackupState.WaitingForWifi -> "等待 Wi-Fi"
        BackupState.WaitingForCharging -> "等待充电"
        BackupState.WaitingForNetwork -> "等待网络"
        BackupState.Idle -> buildList {
            add("已开启")
            status.lastCompletedAtMillis?.let { add("上次 " + lastTimeLabel(it, nowMillis, zone)) }
            if (status.pendingCount > 0) add("待备份 ${status.pendingCount}")
        }.joinToString(" · ")
    }
}

private val TimeOnly = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

private fun lastTimeLabel(thenMillis: Long, nowMillis: Long, zone: ZoneId): String {
    val then = Instant.ofEpochMilli(thenMillis).atZone(zone)
    val today = then.toLocalDate() == Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    return if (today) TimeOnly.format(then) else formatShortDate(thenMillis, nowMillis, zone)
}

/** Subtitle of 加密保险箱: 「未创建」 / 「2 个 · 全部已锁定」 / 「2 个 · 1 个已解锁」. */
internal fun vaultsSubtitle(vaults: List<Vault>): String {
    if (vaults.isEmpty()) return "未创建"
    val unlocked = vaults.count { it.unlocked }
    return "${vaults.size} 个 · " + if (unlocked == 0) "全部已锁定" else "$unlocked 个已解锁"
}
