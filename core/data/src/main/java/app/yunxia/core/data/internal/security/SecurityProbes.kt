package app.yunxia.core.data.internal.security

import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.CallerIdentity
import app.yunxia.core.oss.IncompleteUploads
import app.yunxia.core.oss.LifecycleSummary
import app.yunxia.core.oss.OssGateway
import app.yunxia.core.oss.RefererConfig
import app.yunxia.core.oss.VersioningStatus
import kotlinx.coroutines.CancellationException

/**
 * Raw, read-only answers about one bucket. Each probe holds the value OSS returned or the exception it
 * threw; [SecurityRules] turns them into findings without touching the network.
 */
internal data class BucketProbes(
    val bucket: BucketRef,
    val acl: Result<Acl>,
    /** Null when the bucket is private, so hotlink protection does not matter and was not read. */
    val referer: Result<RefererConfig>?,
    val incompleteUploads: Result<IncompleteUploads>,
    val lifecycle: Result<LifecycleSummary>,
    val versioning: Result<VersioningStatus>,
    /** Success(null) means no server-side encryption rule. */
    val encryption: Result<String?>,
    val logging: Result<Boolean>,
) {
    /** Every probe failed: nothing about this bucket is known. */
    val allFailed: Boolean
        get() = listOfNotNull(acl, referer, incompleteUploads, lifecycle, versioning, encryption, logging).all { it.isFailure }
}

/** The RAM action each read-only check needs, for "cannot check" errors and their suggested policies. */
internal val SecurityCheck.readAction: String
    get() = when (this) {
        SecurityCheck.Identity -> "sts:GetCallerIdentity"
        SecurityCheck.BucketAcl -> "oss:GetBucketAcl"
        SecurityCheck.Referer -> "oss:GetBucketReferer"
        SecurityCheck.IncompleteUploads -> "oss:ListMultipartUploads"
        SecurityCheck.AbortUploadsRule -> "oss:GetBucketLifecycle"
        SecurityCheck.Versioning -> "oss:GetBucketVersioning"
        SecurityCheck.Encryption -> "oss:GetBucketEncryption"
        SecurityCheck.Logging -> "oss:GetBucketLogging"
    }

/** Like [runCatching], but never swallows coroutine cancellation. */
internal suspend inline fun <T> probe(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Result.failure(t)
}

/** Reads every bucket check in sequence (the repository runs several buckets in parallel). */
internal object SecurityProber {

    suspend fun identity(gw: OssGateway): Result<CallerIdentity> = probe { gw.getCallerIdentity() }

    suspend fun bucket(gw: OssGateway, bucket: BucketRef): BucketProbes {
        val acl = probe { gw.getBucketAcl(bucket) }
        return BucketProbes(
            bucket = bucket,
            acl = acl,
            referer = referer(gw, bucket, acl),
            incompleteUploads = probe { gw.countIncompleteUploads(bucket) },
            lifecycle = probe { gw.getBucketLifecycle(bucket) },
            versioning = probe { gw.getBucketVersioning(bucket) },
            encryption = probe { gw.getBucketEncryption(bucket) },
            logging = probe { gw.isBucketLoggingEnabled(bucket) },
        )
    }

    /** Only public (or unverifiable) buckets need their hotlink whitelist read. */
    suspend fun referer(gw: OssGateway, bucket: BucketRef, acl: Result<Acl>): Result<RefererConfig>? =
        if (acl.getOrNull() == Acl.Private) null else probe { gw.getBucketReferer(bucket) }
}
