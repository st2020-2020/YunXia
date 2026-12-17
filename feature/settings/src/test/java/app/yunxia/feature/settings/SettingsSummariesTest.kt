package app.yunxia.feature.settings

import app.yunxia.core.data.BucketSecurity
import app.yunxia.core.data.Location
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.oss.BucketRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class SettingsSummariesTest {
    private val bucket = BucketRef("photos", "oss-cn-hangzhou")
    // 2026-12-16 21:14 UTC
    private val checkedAt = 1_797_455_640_000L

    private fun finding(level: RiskLevel, check: SecurityCheck = SecurityCheck.BucketAcl, inBucket: Boolean = true) =
        SecurityFinding(check, bucket.takeIf { inBucket }, level, "t", "d")

    private fun report(identity: RiskLevel = RiskLevel.Passed, vararg levels: RiskLevel) = SecurityReport(
        accountId = "a", checkedAtMillis = checkedAt,
        identity = finding(identity, SecurityCheck.Identity, inBucket = false),
        buckets = listOf(BucketSecurity(bucket, levels.map { finding(it) })),
    )

    @Test fun neverCheckedAccountsSayso() {
        assertEquals("未体检", securitySubtitle(null))
        assertFalse(hasHighRisk(null))
    }

    @Test fun highRiskShowsCountAndTimeAndRedDot() {
        val r = report(RiskLevel.High, RiskLevel.High, RiskLevel.Low, RiskLevel.Passed)
        assertEquals("2 项高风险 · 12-16 21:14", securitySubtitle(r, ZoneOffset.UTC))
        assertTrue(hasHighRisk(r))
    }

    @Test fun adviceCountsMediumAndLowButNeverInfoOrPassedItems() {
        val r = report(RiskLevel.Passed, RiskLevel.Medium, RiskLevel.Low, RiskLevel.Info, RiskLevel.Passed)
        assertEquals("有 2 条建议", securitySubtitle(r, ZoneOffset.UTC))
        assertFalse(hasHighRisk(r))
    }

    @Test fun infoOnlyMatchesThePageVerdictAndNeverHidesUncheckedItems() {
        // The checkup page says 「没有发现风险」 when only 提示 items (e.g. access logging off) remain.
        assertEquals("一切正常", securitySubtitle(report(RiskLevel.Passed, RiskLevel.Info, RiskLevel.Passed)))
        assertEquals("1 项无法检查", securitySubtitle(report(RiskLevel.Passed, RiskLevel.Info, RiskLevel.Unknown)))
    }

    @Test fun uncheckedItemsAreNotReportedAsNormal() {
        assertEquals("1 项无法检查", securitySubtitle(report(RiskLevel.Passed, RiskLevel.Unknown, RiskLevel.Passed)))
        assertEquals("一切正常", securitySubtitle(report(RiskLevel.Passed, RiskLevel.Passed)))
    }

    @Test fun quickUploadSubtitleIsThePathOrNotSet() {
        assertEquals("未设置", quickUploadSubtitle(QuickUploadSettings()))
        // A location without an account (or the reverse) is not usable yet.
        assertEquals("未设置", quickUploadSubtitle(QuickUploadSettings(location = Location(bucket))))
        assertEquals("photos/shots/", quickUploadSubtitle(QuickUploadSettings("a", Location(bucket, "shots/"))))
        assertEquals("photos/", quickUploadSubtitle(QuickUploadSettings("a", Location(bucket))))
    }
}
