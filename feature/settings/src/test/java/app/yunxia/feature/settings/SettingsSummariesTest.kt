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

class BackupSubtitleTest {
    private val zone = java.time.ZoneOffset.UTC
    // 2026-12-16 21:14 UTC
    private val at = 1_797_455_640_000L
    private val now = at + 60_000
    private val on = app.yunxia.core.data.BackupConfig(enabled = true)

    private fun sub(
        state: app.yunxia.core.data.BackupState,
        config: app.yunxia.core.data.BackupConfig = on,
        status: (app.yunxia.core.data.BackupStatus) -> app.yunxia.core.data.BackupStatus = { it },
    ) = backupSubtitle(config, status(app.yunxia.core.data.BackupStatus(state = state)), now, zone)

    @Test
    fun off() {
        assertEquals("未开启", sub(app.yunxia.core.data.BackupState.Off, app.yunxia.core.data.BackupConfig()))
        assertEquals("未开启", sub(app.yunxia.core.data.BackupState.Idle, app.yunxia.core.data.BackupConfig()))
    }

    @Test
    fun turnedOffBecauseTheAccountWasRemoved() {
        val err = app.yunxia.core.data.UiError(app.yunxia.core.data.ErrorKind.NotFound, "备份目标账号已删除", "m")
        assertEquals(
            "已关闭 · 备份目标账号已删除",
            sub(app.yunxia.core.data.BackupState.Off, app.yunxia.core.data.BackupConfig()) { it.copy(error = err) },
        )
    }

    @Test
    fun idleShowsLastTimeAndPending() {
        val s = { it: app.yunxia.core.data.BackupStatus -> it.copy(lastCompletedAtMillis = at, pendingCount = 3) }
        assertEquals("已开启 · 上次 21:14 · 待备份 3", sub(app.yunxia.core.data.BackupState.Idle, status = s))
        assertEquals("已开启", sub(app.yunxia.core.data.BackupState.Idle))
        val old = { it: app.yunxia.core.data.BackupStatus -> it.copy(lastCompletedAtMillis = at - 3 * 86_400_000L) }
        assertEquals("已开启 · 上次 12-13 21:14", sub(app.yunxia.core.data.BackupState.Idle, status = old))
    }

    @Test
    fun runningAndOthers() {
        val run = { it: app.yunxia.core.data.BackupStatus -> it.copy(runDone = 23, runTotal = 120) }
        assertEquals("正在备份 23 / 120", sub(app.yunxia.core.data.BackupState.Running, status = run))
        assertEquals("正在备份", sub(app.yunxia.core.data.BackupState.Running))
        assertEquals("已暂停", sub(app.yunxia.core.data.BackupState.Paused))
        assertEquals("需要处理", sub(app.yunxia.core.data.BackupState.NeedsAttention))
        assertEquals("需要处理", sub(app.yunxia.core.data.BackupState.NeedsPermission))
        assertEquals("等待 Wi-Fi", sub(app.yunxia.core.data.BackupState.WaitingForWifi))
        assertEquals("等待充电", sub(app.yunxia.core.data.BackupState.WaitingForCharging))
        assertEquals("等待网络", sub(app.yunxia.core.data.BackupState.WaitingForNetwork))
    }
}
