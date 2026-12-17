package app.yunxia.feature.settings

import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityReport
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
