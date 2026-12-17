package app.yunxia.core.data.internal.security

import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.CallerIdentity
import app.yunxia.core.oss.IdentityType
import app.yunxia.core.oss.IncompleteUploads
import app.yunxia.core.oss.LifecycleSummary
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.RefererConfig
import app.yunxia.core.oss.VersioningStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException

class SecurityRulesTest {
    private val bucket = BucketRef("photos", "cn-hangzhou")
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun <T> ok(value: T) = Result.success(value)
    private fun denied(action: String? = null) =
        Result.failure<Nothing>(OssException(OssErrorKind.AccessDenied, code = "AccessDenied", deniedAction = action))

    // ---------- identity ----------

    @Test fun rootAccountIsHighRiskWithRamConsole() {
        val f = SecurityRules.identity(ok(CallerIdentity(IdentityType.RootAccount, "1", null)))
        assertEquals(RiskLevel.High, f.level)
        assertEquals(SecurityCheck.Identity, f.check)
        assertNull(f.bucket)
        assertEquals("https://ram.console.aliyun.com/users", f.consoleUrl)
        assertTrue(f.advice!!.contains("子账号"))
    }

    @Test fun ramUserAndRolePass() {
        assertEquals(RiskLevel.Passed, SecurityRules.identity(ok(CallerIdentity(IdentityType.RamUser, "1", "acs:ram::1:user/a"))).level)
        assertEquals(RiskLevel.Passed, SecurityRules.identity(ok(CallerIdentity(IdentityType.AssumedRole, "1", null))).level)
    }

    @Test fun identityFailureIsUnknown() {
        val f = SecurityRules.identity(Result.failure(UnknownHostException("sts.aliyuncs.com")))
        assertEquals(RiskLevel.Unknown, f.level)
        assertEquals(ErrorKind.Network, f.error!!.kind)
    }

    // ---------- ACL ----------

    @Test fun publicReadWriteIsHighAndFixable() {
        val f = SecurityRules.acl(bucket, ok(Acl.PublicReadWrite))
        assertEquals(RiskLevel.High, f.level)
        assertEquals(SecurityFix.MakePrivate, f.fix)
        assertTrue(f.detail.contains("任何人都能上传、覆盖和删除"))
        assertTrue(f.detail.contains("由你承担"))
        assertEquals("改为私有后，已发出的公开地址和外链图片将无法访问，限时链接不受影响。", f.fixConfirm)
    }

    @Test fun publicReadIsMediumAndPrivatePasses() {
        val read = SecurityRules.acl(bucket, ok(Acl.PublicRead))
        assertEquals(RiskLevel.Medium, read.level)
        assertEquals(SecurityFix.MakePrivate, read.fix)
        assertTrue(read.fixConfirm!!.contains("限时链接不受影响"))
        val private = SecurityRules.acl(bucket, ok(Acl.Private))
        assertEquals(RiskLevel.Passed, private.level)
        assertNull(private.fix)
        assertNull(private.advice)
    }

    // ---------- referer ----------

    @Test fun privateBucketNeedsNoReferer() {
        val f = SecurityRules.referer(bucket, ok(Acl.Private), null)
        assertEquals(RiskLevel.Passed, f.level)
        assertEquals("Bucket 是私有的，无需防盗链", f.title)
    }

    @Test fun publicBucketWithOpenRefererIsMediumAndKeepsCurrentConfig() {
        val current = RefererConfig(allowEmptyReferer = true, blacklist = listOf("bad.example.com"))
        val f = SecurityRules.referer(bucket, ok(Acl.PublicRead), ok(current))
        assertEquals(RiskLevel.Medium, f.level)
        assertEquals(SecurityFix.EditReferer(current), f.fix)
        assertNotNull(f.fixConfirm)
    }

    @Test fun publicBucketWithWhitelistPasses() {
        val f = SecurityRules.referer(bucket, ok(Acl.PublicRead), ok(RefererConfig(referers = listOf("*.example.com", "example.com"))))
        assertEquals(RiskLevel.Passed, f.level)
        assertTrue(f.detail.contains("2 个网站"))
    }

    @Test fun refererDeniedIsUnknownWithExactPolicy() {
        val f = SecurityRules.referer(bucket, ok(Acl.PublicRead), denied())
        assertEquals(RiskLevel.Unknown, f.level)
        assertEquals(ErrorKind.AccessDenied, f.error!!.kind)
        assertTrue(f.error!!.message.contains("oss:GetBucketReferer"))
        assertTrue(f.error!!.suggestedPolicy!!.contains("\"oss:GetBucketReferer\""))
        assertTrue(f.error!!.suggestedPolicy!!.contains("\"acs:oss:*:*:photos\""))
    }

    @Test fun openRefererWithUnreadableAclIsUnknownNotPassed() {
        val f = SecurityRules.referer(bucket, denied("oss:GetBucketAcl"), ok(RefererConfig()))
        assertEquals(RiskLevel.Unknown, f.level)
        assertTrue(f.error!!.message.contains("oss:GetBucketAcl"))
    }

    // ---------- incomplete uploads ----------

    @Test fun incompleteUploadsShowCountAgeAndWarnAboutPausedUploads() {
        val f = SecurityRules.incompleteUploads(bucket, ok(IncompleteUploads(3, false, now - 12 * day, 1000)), now)
        assertEquals(RiskLevel.Low, f.level)
        assertEquals("有 3 个未完成的上传碎片", f.title)
        assertTrue(f.detail.contains("12 天"))
        assertEquals(SecurityFix.AbortIncompleteUploads, f.fix)
        assertTrue(f.fixConfirm!!.contains("已暂停"))
        assertTrue(f.fixConfirm!!.contains("云匣"))
        assertTrue(f.fixConfirm!!.contains("从头开始"))
    }

    @Test fun truncatedUploadCountSaysMoreThan() {
        val f = SecurityRules.incompleteUploads(bucket, ok(IncompleteUploads(1000, true, now - 2 * 3_600_000, 1000)), now)
        assertEquals("有超过 1000 个未完成的上传碎片", f.title)
        assertTrue(f.detail.contains("超过 1000 个"))
        assertTrue(f.detail.contains("2 小时"))
    }

    @Test fun noIncompleteUploadsPasses() {
        val f = SecurityRules.incompleteUploads(bucket, ok(IncompleteUploads(0, false, null, 1000)), now)
        assertEquals(RiskLevel.Passed, f.level)
        assertNull(f.fix)
    }

    // ---------- lifecycle / versioning / encryption / logging ----------

    @Test fun missingAbortRuleIsLowAndMentionsExistingRules() {
        val f = SecurityRules.abortUploadsRule(bucket, ok(LifecycleSummary(2, false)))
        assertEquals(RiskLevel.Low, f.level)
        assertEquals(SecurityFix.AddAbortUploadsRule, f.fix)
        assertTrue(f.detail.contains("2 条"))
        assertTrue(f.fixConfirm!!.contains("已有的规则不会改变"))
        assertEquals(RiskLevel.Passed, SecurityRules.abortUploadsRule(bucket, ok(LifecycleSummary(1, true))).level)
    }

    @Test fun versioningOffIsFixableSuspendedIsManual() {
        val off = SecurityRules.versioning(bucket, ok(VersioningStatus.Off))
        assertEquals(RiskLevel.Low, off.level)
        assertEquals(SecurityFix.EnableVersioning, off.fix)
        assertEquals("开启后只能暂停、不能关闭；被覆盖和删除的旧版本会继续占用存储并计费。", off.fixConfirm)
        val suspended = SecurityRules.versioning(bucket, ok(VersioningStatus.Suspended))
        assertEquals(RiskLevel.Low, suspended.level)
        assertNull(suspended.fix)
        assertNotNull(suspended.advice)
        assertNotNull(suspended.consoleUrl)
        assertEquals(RiskLevel.Passed, SecurityRules.versioning(bucket, ok(VersioningStatus.Enabled)).level)
    }

    @Test fun encryptionMissingIsLowAndOnlyAffectsNewFiles() {
        val f = SecurityRules.encryption(bucket, ok(null))
        assertEquals(RiskLevel.Low, f.level)
        assertEquals(SecurityFix.EnableEncryption, f.fix)
        assertTrue(f.fixConfirm!!.contains("只对之后上传的文件生效"))
        assertEquals(RiskLevel.Passed, SecurityRules.encryption(bucket, ok("AES256")).level)
    }

    @Test fun loggingOffIsInfoWithoutFix() {
        val f = SecurityRules.logging(bucket, ok(false))
        assertEquals(RiskLevel.Info, f.level)
        assertNull(f.fix)
        assertEquals("https://oss.console.aliyun.com/bucket/oss-cn-hangzhou/photos", f.consoleUrl)
        assertEquals(RiskLevel.Passed, SecurityRules.logging(bucket, ok(true)).level)
    }

    // ---------- unknown & ordering ----------

    @Test fun networkFailureIsRetryableUnknownNeverPassed() {
        val f = SecurityRules.versioning(bucket, Result.failure(OssException(OssErrorKind.Timeout)))
        assertEquals(RiskLevel.Unknown, f.level)
        assertTrue(f.error!!.retryable)
        assertEquals(ErrorKind.Network, f.error!!.kind)
        assertEquals("无法检查版本控制", f.title)
    }

    @Test fun eachReadUsesItsOwnActionInThePolicy() {
        val probes = BucketProbes(
            bucket, denied(), denied(), denied(), denied(), denied(), denied(), denied(),
        )
        val findings = SecurityRules.bucketFindings(probes, now)
        assertEquals(7, findings.size)
        assertTrue(findings.all { it.level == RiskLevel.Unknown })
        val expected = mapOf(
            SecurityCheck.BucketAcl to "oss:GetBucketAcl",
            SecurityCheck.Referer to "oss:GetBucketReferer",
            SecurityCheck.IncompleteUploads to "oss:ListMultipartUploads",
            SecurityCheck.AbortUploadsRule to "oss:GetBucketLifecycle",
            SecurityCheck.Versioning to "oss:GetBucketVersioning",
            SecurityCheck.Encryption to "oss:GetBucketEncryption",
            SecurityCheck.Logging to "oss:GetBucketLogging",
        )
        for (f in findings) {
            val action = expected.getValue(f.check)
            assertTrue("${f.check}", f.error!!.suggestedPolicy!!.contains("\"$action\""))
            assertFalse(f.error!!.retryable)
        }
    }

    @Test fun findingsAreSortedMostSevereFirst() {
        val probes = BucketProbes(
            bucket = bucket,
            acl = ok(Acl.PublicReadWrite),
            referer = ok(RefererConfig()),
            incompleteUploads = ok(IncompleteUploads(0, false, null, 1000)),
            lifecycle = ok(LifecycleSummary(0, false)),
            versioning = denied(),
            encryption = ok("AES256"),
            logging = ok(false),
        )
        val levels = SecurityRules.bucketFindings(probes, now).map { it.level }
        assertEquals(
            listOf(RiskLevel.High, RiskLevel.Medium, RiskLevel.Low, RiskLevel.Info, RiskLevel.Unknown, RiskLevel.Passed, RiskLevel.Passed),
            levels,
        )
    }

    @Test fun fixActionsBuildPoliciesForWrites() {
        val e = app.yunxia.core.data.internal.error.ErrorMapper.map(
            OssException(OssErrorKind.AccessDenied, code = "AccessDenied"),
            app.yunxia.core.data.internal.error.ErrorContext(bucket = "photos", action = SecurityFix.MakePrivate.writeAction),
        )
        assertEquals("没有修改 Bucket 设置的权限", e.title)
        assertTrue(e.suggestedPolicy!!.contains("\"oss:PutBucketAcl\""))
        assertTrue(e.suggestedPolicy!!.contains("\"acs:oss:*:*:photos\""))
        val abort = app.yunxia.core.data.internal.error.ErrorMapper.map(
            OssException(OssErrorKind.AccessDenied, code = "AccessDenied"),
            app.yunxia.core.data.internal.error.ErrorContext(bucket = "photos", action = SecurityFix.AbortIncompleteUploads.writeAction),
        )
        assertEquals("没有清理上传碎片的权限", abort.title)
        assertTrue(abort.suggestedPolicy!!.contains("\"acs:oss:*:*:photos/*\""))
    }
}
