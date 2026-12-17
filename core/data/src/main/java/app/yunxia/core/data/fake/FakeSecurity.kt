package app.yunxia.core.data.fake

import app.yunxia.core.data.BucketSecurity
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.SecurityRepository
import app.yunxia.core.data.internal.security.BucketProbes
import app.yunxia.core.data.internal.security.SecurityRules
import app.yunxia.core.data.internal.security.replace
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** A realistic checkup of [FakeData.account], built with the production rules so previews show real copy. */
object FakeSecurityData {
    private const val CHECKED_AT = 1_796_896_400_000L // 2026-12-10, an hour before FakeData's "now"
    private const val DAY = 86_400_000L

    private val backupBucket = BucketRef("backup-cold", "cn-beijing")

    private fun denied(action: String) =
        OssException(OssErrorKind.AccessDenied, code = "AccessDenied", httpStatus = 403, requestId = "6756A1B2C3D4E5F601234567", deniedAction = action)

    /** Root-account identity, a public-read bucket without hotlink protection, a mostly passed private bucket, and an unreadable one. */
    val report: SecurityReport
        get() {
            val publicRead = BucketProbes(
                bucket = FakeData.blogBucket,
                acl = Result.success(Acl.PublicRead),
                referer = Result.success(RefererConfig()),
                incompleteUploads = Result.success(IncompleteUploads(12, false, CHECKED_AT - 23 * DAY, 1000)),
                lifecycle = Result.success(LifecycleSummary(ruleCount = 1, abortsIncompleteUploads = false)),
                versioning = Result.success(VersioningStatus.Off),
                encryption = Result.success(null),
                logging = Result.success(false),
            )
            val privateBucket = BucketProbes(
                bucket = FakeData.bucket,
                acl = Result.success(Acl.Private),
                referer = null,
                incompleteUploads = Result.success(IncompleteUploads(0, false, null, 1000)),
                lifecycle = Result.success(LifecycleSummary(ruleCount = 2, abortsIncompleteUploads = true)),
                versioning = Result.success(VersioningStatus.Enabled),
                encryption = Result.success("AES256"),
                logging = Result.success(false),
            )
            val unreadable = BucketProbes(
                bucket = backupBucket,
                acl = Result.success(Acl.Private),
                referer = null,
                incompleteUploads = Result.failure(denied("oss:ListMultipartUploads")),
                lifecycle = Result.failure(denied("oss:GetBucketLifecycle")),
                versioning = Result.success(VersioningStatus.Suspended),
                encryption = Result.failure(denied("oss:GetBucketEncryption")),
                logging = Result.success(true),
            )
            return SecurityReport(
                accountId = FakeData.account.id,
                checkedAtMillis = CHECKED_AT,
                identity = SecurityRules.identity(Result.success(CallerIdentity(IdentityType.RootAccount, "1234567890123456", null))),
                buckets = listOf(publicRead, privateBucket, unreadable).map {
                    BucketSecurity(it.bucket, SecurityRules.bucketFindings(it, CHECKED_AT))
                },
            )
        }
}

/** In-memory checkup: [runCheck] re-stamps the report, [applyFix] marks the finding as passed. */
class FakeSecurityRepository(report: SecurityReport? = FakeSecurityData.report) : SecurityRepository {
    override val report = MutableStateFlow(report)
    override val running = MutableStateFlow(false)
    override val progress = MutableStateFlow(0f)

    override suspend fun runCheck() {
        report.update { (it ?: FakeSecurityData.report).copy(checkedAtMillis = System.currentTimeMillis()) }
    }

    override suspend fun applyFix(finding: SecurityFinding, referer: RefererConfig?): SecurityFinding {
        val fixed = finding.copy(
            level = RiskLevel.Passed,
            title = when (finding.fix) {
                SecurityFix.MakePrivate -> "已设为私有"
                is SecurityFix.EditReferer -> "已设置防盗链"
                else -> "已修复"
            },
            advice = null, fix = null, fixConfirm = null, error = null,
        )
        val bucket = finding.bucket ?: return fixed
        report.update { it?.replace(bucket, listOf(fixed)) }
        return fixed
    }
}
