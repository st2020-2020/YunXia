package app.yunxia.core.data.internal.security

import app.yunxia.core.data.AppException
import app.yunxia.core.data.BucketSecurity
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.error.appError
import app.yunxia.core.data.internal.error.mapErrors
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.OssGateway
import app.yunxia.core.oss.RefererConfig
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

/** Runs the checkup and the fixes against one account's gateway. Stateless apart from the clock. */
internal class SecurityScanner(private val clock: () -> Long = System::currentTimeMillis) {

    /**
     * Checks the identity and every bucket ([manual] buckets only, when the account has them), at most
     * [CONCURRENCY] buckets at a time. [onProgress] receives 0..1. Throws [AppException] when the bucket list
     * cannot be read or when no single probe succeeded (offline, invalid or expired credentials).
     */
    suspend fun scan(
        accountId: String, manual: List<BucketRef>?, gw: OssGateway, onProgress: (Float) -> Unit = {},
    ): SecurityReport = coroutineScope {
        val identity = async { SecurityProber.identity(gw) }
        val refs = (manual ?: mapErrors(ErrorContext(action = "oss:ListBuckets")) { gw.listBuckets().map { it.ref } })
            .sortedWith(compareBy({ it.region }, { it.name }))
        val total = refs.size + 1
        val done = AtomicInteger(1)
        onProgress(done.get().toFloat() / total)
        val gate = Semaphore(CONCURRENCY)
        val probes = refs.map { ref ->
            async {
                gate.withPermit { SecurityProber.bucket(gw, ref) }
                    .also { onProgress(done.incrementAndGet().toFloat() / total) }
            }
        }.awaitAll()
        val id = identity.await()
        if (id.isFailure && probes.all { it.allFailed }) {
            // Prefer an OSS answer (clearer for credentials) over the STS one.
            val (cause, error) = probes.firstOrNull()?.let { p ->
                val t = p.acl.exceptionOrNull()!!
                t to SecurityRules.error(SecurityCheck.BucketAcl, p.bucket, t)
            } ?: id.exceptionOrNull()!!.let { it to SecurityRules.error(SecurityCheck.Identity, null, it) }
            throw AppException(error, cause)
        }
        val now = clock()
        SecurityReport(
            accountId = accountId,
            checkedAtMillis = now,
            identity = SecurityRules.identity(id),
            buckets = probes.map { BucketSecurity(it.bucket, SecurityRules.bucketFindings(it, now)) },
        )
    }

    /**
     * Applies [fix] to [bucket] and re-reads the affected checks. Write failures throw [AppException] (with the
     * policy for the exact write action on AccessDenied); a failed re-read becomes an Unknown finding.
     */
    suspend fun fix(
        gw: OssGateway, bucket: BucketRef, check: SecurityCheck, fix: SecurityFix, referer: RefererConfig?,
    ): List<SecurityFinding> {
        mapErrors(ErrorContext(bucket = bucket.name, action = fix.writeAction)) {
            when (fix) {
                SecurityFix.MakePrivate -> gw.putBucketAcl(bucket, Acl.Private)
                is SecurityFix.EditReferer -> {
                    val edited = referer
                        ?: throw appError(ErrorKind.Unknown, "没有填写防盗链设置", "请填写允许引用文件的域名后再保存。")
                    // The report (and the config the editor started from) can be days old. Re-read the live
                    // config so a blacklist or flags changed in the console since then are not overwritten.
                    gw.putBucketReferer(bucket, mergeEditedReferer(gw.getBucketReferer(bucket), edited))
                }
                SecurityFix.AbortIncompleteUploads -> gw.abortIncompleteUploads(bucket)
                SecurityFix.AddAbortUploadsRule -> gw.addAbortIncompleteUploadsRule(bucket, SecurityRules.ABORT_RULE_DAYS)
                SecurityFix.EnableVersioning -> gw.enableBucketVersioning(bucket)
                SecurityFix.EnableEncryption -> gw.enableBucketEncryption(bucket)
            }
        }
        return recheck(gw, bucket, check)
    }

    /** Re-reads [check]; an ACL change also re-evaluates the referer finding that depends on it. */
    suspend fun recheck(gw: OssGateway, bucket: BucketRef, check: SecurityCheck): List<SecurityFinding> {
        val now = clock()
        return when (check) {
            SecurityCheck.BucketAcl, SecurityCheck.Referer -> {
                val acl = probe { gw.getBucketAcl(bucket) }
                val referer = SecurityProber.referer(gw, bucket, acl)
                listOf(SecurityRules.acl(bucket, acl), SecurityRules.referer(bucket, acl, referer))
            }
            SecurityCheck.IncompleteUploads ->
                listOf(SecurityRules.incompleteUploads(bucket, probe { gw.countIncompleteUploads(bucket) }, now))
            SecurityCheck.AbortUploadsRule -> listOf(SecurityRules.abortUploadsRule(bucket, probe { gw.getBucketLifecycle(bucket) }))
            SecurityCheck.Versioning -> listOf(SecurityRules.versioning(bucket, probe { gw.getBucketVersioning(bucket) }))
            SecurityCheck.Encryption -> listOf(SecurityRules.encryption(bucket, probe { gw.getBucketEncryption(bucket) }))
            SecurityCheck.Logging -> listOf(SecurityRules.logging(bucket, probe { gw.isBucketLoggingEnabled(bucket) }))
            SecurityCheck.Identity -> emptyList()
        }
    }

    companion object {
        const val CONCURRENCY = 4
    }
}

/** The editor owns the whitelist and the empty-Referer switch; every other field comes from [live]. */
internal fun mergeEditedReferer(live: RefererConfig, edited: RefererConfig): RefererConfig =
    live.copy(referers = edited.referers, allowEmptyReferer = edited.allowEmptyReferer)

/** RAM action a fix needs; AccessDenied on it yields a policy for exactly this action. */
internal val SecurityFix.writeAction: String
    get() = when (this) {
        SecurityFix.MakePrivate -> "oss:PutBucketAcl"
        is SecurityFix.EditReferer -> "oss:PutBucketReferer"
        SecurityFix.AbortIncompleteUploads -> "oss:AbortMultipartUpload"
        SecurityFix.AddAbortUploadsRule -> "oss:PutBucketLifecycle"
        SecurityFix.EnableVersioning -> "oss:PutBucketVersioning"
        SecurityFix.EnableEncryption -> "oss:PutBucketEncryption"
    }

/** Replaces the findings of [bucket] that share a check with [fresh], keeping the severity order. */
internal fun SecurityReport.replace(bucket: BucketRef, fresh: List<SecurityFinding>): SecurityReport {
    val checks = fresh.map { it.check }.toSet()
    return copy(
        buckets = buckets.map { b ->
            if (b.bucket != bucket) b
            else b.copy(findings = SecurityRules.sorted(b.findings.filterNot { it.check in checks } + fresh))
        },
    )
}
