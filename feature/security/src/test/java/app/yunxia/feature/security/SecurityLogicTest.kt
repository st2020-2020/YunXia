package app.yunxia.feature.security

import app.yunxia.core.data.BucketSecurity
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.RefererConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

internal val TestBucket = BucketRef("b1", "cn-hangzhou")

internal fun f(
    level: RiskLevel,
    check: SecurityCheck = SecurityCheck.BucketAcl,
    bucket: BucketRef? = TestBucket,
    fix: SecurityFix? = null,
    confirm: String? = null,
) = SecurityFinding(check, bucket, level, "t-${check.name}-${level.name}", "d", fix = fix, fixConfirm = confirm)

internal fun report(identity: RiskLevel, vararg buckets: Pair<BucketRef, List<SecurityFinding>>) = SecurityReport(
    "acc", 1L, f(identity, SecurityCheck.Identity, null), buckets.map { BucketSecurity(it.first, it.second) },
)

class SecurityLogicTest {
    @Test fun highRisksWinTheVerdict() {
        val v = verdictOf(report(RiskLevel.High, TestBucket to listOf(f(RiskLevel.High), f(RiskLevel.Medium))))
        assertEquals(Verdict(VerdictKind.Risky, 2), v)
        assertEquals("发现 2 项高风险", v.headline)
    }

    @Test fun mediumAndLowAreSuggestions() {
        val v = verdictOf(report(RiskLevel.Passed, TestBucket to listOf(f(RiskLevel.Medium), f(RiskLevel.Low, SecurityCheck.Versioning), f(RiskLevel.Info))))
        assertEquals(Verdict(VerdictKind.Advice, 2), v)
        assertEquals("有 2 条建议", v.headline)
    }

    @Test fun unknownIsNeverClean() {
        val v = verdictOf(report(RiskLevel.Passed, TestBucket to listOf(f(RiskLevel.Unknown), f(RiskLevel.Info, SecurityCheck.Logging))))
        assertEquals(VerdictKind.Incomplete, v.kind)
        assertEquals("有 1 项无法检查", v.headline)
    }

    @Test fun onlyPassedOrInfoIsClean() {
        val v = verdictOf(report(RiskLevel.Passed, TestBucket to listOf(f(RiskLevel.Passed), f(RiskLevel.Info, SecurityCheck.Logging))))
        assertEquals(Verdict(VerdictKind.Clean, 0), v)
        assertEquals("没有发现风险", v.headline)
    }

    @Test fun countsSkipZeroAndKeepSeverityOrder() {
        val r = report(RiskLevel.High, TestBucket to listOf(f(RiskLevel.Passed), f(RiskLevel.Low, SecurityCheck.Versioning), f(RiskLevel.Passed, SecurityCheck.Encryption)))
        assertEquals(
            listOf(LevelCount(RiskLevel.High, 1), LevelCount(RiskLevel.Low, 1), LevelCount(RiskLevel.Passed, 2)),
            countsOf(r),
        )
    }

    @Test fun levelLabels() {
        assertEquals(
            listOf("高风险", "中风险", "建议", "提示", "无法检查", "正常"),
            RiskLevel.entries.map { it.label() },
        )
    }

    @Test fun groupsStartWithAccountThenBucketsWithRegionNames() {
        val b2 = BucketRef("b2", "cn-shanghai")
        val groups = groupReport(report(RiskLevel.High, TestBucket to listOf(f(RiskLevel.Low)), b2 to emptyList())) { "R-$it" }
        assertEquals(listOf("account", "bucket:b1", "bucket:b2"), groups.map { it.key })
        assertTrue(groups[0].isAccount)
        assertEquals("账号", groups[0].title)
        assertEquals("R-cn-hangzhou", groups[1].subtitle)
        assertEquals("b2", groups[2].title)
    }

    @Test fun risksAreSortedAndPassedAreSeparated() {
        val findings = listOf(
            f(RiskLevel.Passed, SecurityCheck.Encryption),
            f(RiskLevel.Info, SecurityCheck.Logging),
            f(RiskLevel.Low, SecurityCheck.Versioning),
            f(RiskLevel.Unknown, SecurityCheck.Referer),
            f(RiskLevel.High, SecurityCheck.BucketAcl),
            f(RiskLevel.Medium, SecurityCheck.IncompleteUploads),
            f(RiskLevel.Low, SecurityCheck.AbortUploadsRule),
        )
        val g = groupReport(report(RiskLevel.Passed, TestBucket to findings)) { it }[1]
        assertEquals(
            listOf(RiskLevel.High, RiskLevel.Medium, RiskLevel.Low, RiskLevel.Low, RiskLevel.Info, RiskLevel.Unknown),
            g.risks.map { it.level },
        )
        // Equal levels keep the checkup order.
        assertEquals(listOf(SecurityCheck.Versioning, SecurityCheck.AbortUploadsRule), g.risks.filter { it.level == RiskLevel.Low }.map { it.check })
        assertEquals(listOf(SecurityCheck.Encryption), g.passed.map { it.check })
    }

    @Test fun passedIdentityStaysInAccountGroupPassedList() {
        val g = groupReport(report(RiskLevel.Passed)) { it }[0]
        assertTrue(g.risks.isEmpty())
        assertEquals(1, g.passed.size)
    }

    @Test fun findingKeysDifferByCheckAndBucket() {
        val a = f(RiskLevel.High, SecurityCheck.BucketAcl, TestBucket)
        assertEquals(a.key(), f(RiskLevel.Passed, SecurityCheck.BucketAcl, TestBucket).key())
        assertFalse(a.key() == f(RiskLevel.High, SecurityCheck.BucketAcl, BucketRef("b2", "x")).key())
        assertFalse(a.key() == f(RiskLevel.High, SecurityCheck.Versioning, TestBucket).key())
    }

    @Test fun progressTextIsClampedPercent() {
        assertEquals("正在检查，已完成 37%", progressText(0.37f))
        assertEquals("正在检查，已完成 0%", progressText(-1f))
        assertEquals("正在检查，已完成 100%", progressText(3f))
    }

    @Test fun destructiveFixesAreMarked() {
        assertTrue(SecurityFix.MakePrivate.presentation().destructive)
        assertTrue(SecurityFix.AbortIncompleteUploads.presentation().destructive)
        assertFalse(SecurityFix.EnableVersioning.presentation().destructive)
        assertEquals("设置白名单", SecurityFix.EditReferer(RefererConfig()).presentation().buttonLabel)
    }

    @Test fun confirmMessagePrefersDataLayerText() {
        assertEquals("自定义", f(RiskLevel.High, fix = SecurityFix.MakePrivate, confirm = "自定义").confirmMessage())
        assertEquals(SecurityFix.MakePrivate.presentation().fallbackMessage, f(RiskLevel.High, fix = SecurityFix.MakePrivate, confirm = " ").confirmMessage())
    }

    @Test fun passedFindingsAreNotFixable() {
        assertFalse(f(RiskLevel.Passed, fix = SecurityFix.MakePrivate).isFixable)
        assertTrue(f(RiskLevel.High, fix = SecurityFix.MakePrivate).isFixable)
        assertFalse(f(RiskLevel.High).isFixable)
    }
}
