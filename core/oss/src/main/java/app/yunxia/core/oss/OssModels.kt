package app.yunxia.core.oss

import android.net.Uri
import java.io.File

/** A bucket plus the region it lives in, e.g. ("photos-prod", "cn-hangzhou"). */
data class BucketRef(val name: String, val region: String)

/** Long-lived AccessKey, or STS temporary credentials when [securityToken] is set. */
data class OssCredentials(
    val accessKeyId: String,
    val accessKeySecret: String,
    val securityToken: String? = null,
    /** Epoch millis when STS credentials expire; null for AccessKey. */
    val expiresAtMillis: Long? = null,
)

/** Called on every request, so the data layer can decrypt from the Keystore lazily. */
fun interface OssCredentialsProvider {
    fun current(): OssCredentials
}

enum class EndpointMode { Public, Accelerate }

data class OssClientOptions(
    val endpointMode: EndpointMode = EndpointMode.Public,
    /** Region used for account-level calls such as ListBuckets. */
    val defaultRegion: String = "cn-hangzhou",
    val connectTimeoutMs: Int = 15_000,
    val socketTimeoutMs: Int = 30_000,
    val maxRetries: Int = 2,
    val userAgentSuffix: String = "Yunxia/0.1",
)

enum class StorageClass { Standard, IA, Archive, ColdArchive, DeepColdArchive, Unknown }

enum class Acl { Private, PublicRead, PublicReadWrite, Default, Unknown }

data class BucketInfo(
    val name: String,
    /** Region id without the "oss-" prefix, e.g. "cn-hangzhou". */
    val region: String,
    val storageClass: StorageClass,
    val creationDateMillis: Long?,
) {
    val ref: BucketRef get() = BucketRef(name, region)
}

data class BucketStat(val storageBytes: Long, val objectCount: Long)

data class ObjectEntry(
    val key: String,
    val size: Long,
    val lastModifiedMillis: Long?,
    val eTag: String?,
    val storageClass: StorageClass,
)

/** One page of ListObjectsV2. [folders] are full prefixes ending with "/". */
data class ListPage(
    val folders: List<String>,
    val objects: List<ObjectEntry>,
    val nextContinuationToken: String?,
)

data class ObjectMeta(
    val key: String,
    val size: Long,
    val contentType: String?,
    val lastModifiedMillis: Long?,
    val eTag: String?,
    val crc64: String?,
    val storageClass: StorageClass,
    /** x-oss-meta-* headers without the prefix. */
    val userMeta: Map<String, String>,
    /** Archive objects: true once a restore has finished and the object is readable. */
    val restored: Boolean?,
)

data class DeleteResult(val deleted: List<String>, val failed: Map<String, String>)

sealed interface UploadSource {
    val size: Long
    data class ContentUri(val uri: Uri, override val size: Long) : UploadSource
    data class LocalFile(val file: File) : UploadSource {
        override val size: Long get() = file.length()
    }
}

data class UploadRequest(
    val bucket: BucketRef,
    val key: String,
    val source: UploadSource,
    val contentType: String?,
    val storageClass: StorageClass? = null,
    /** Sends x-oss-forbid-overwrite: true; a clash fails with [OssErrorKind.ObjectAlreadyExists]. */
    val forbidOverwrite: Boolean = true,
    /** Directory for multipart checkpoint records. Same dir + same request resumes where it stopped. */
    val checkpointDir: File,
    /** Null lets the gateway choose (simple upload under 5 MB, multipart above). */
    val partSizeBytes: Long? = null,
)

data class UploadResult(val key: String, val eTag: String?, val crc64: String?)

data class DownloadRequest(
    val bucket: BucketRef,
    val key: String,
    /** Bytes already in [destination] are kept and the download continues with a Range request. */
    val destination: File,
)

data class DownloadResult(val totalBytes: Long, val eTag: String?)

/** progress(done, total). Called from a background thread, at most ~10 times a second. */
typealias ProgressListener = (done: Long, total: Long) -> Unit

// ---------- Security configuration (0.5 security checkup) ----------

/** Who the credentials belong to, from STS GetCallerIdentity (needs no permission). */
enum class IdentityType { RootAccount, RamUser, AssumedRole, Unknown }

data class CallerIdentity(
    val type: IdentityType,
    /** Aliyun account (UID) that owns the identity. */
    val accountId: String,
    /** e.g. "acs:ram::123456:user/alice"; null when not returned. */
    val arn: String?,
)

/**
 * Hotlink protection (GetBucketReferer / PutBucketReferer). Every field is round-tripped so that
 * writing it back never drops settings the app does not edit (blacklist, truncation flags).
 */
data class RefererConfig(
    val allowEmptyReferer: Boolean = true,
    val allowTruncateQueryString: Boolean? = null,
    val truncatePath: Boolean? = null,
    val referers: List<String> = emptyList(),
    val blacklist: List<String> = emptyList(),
) {
    /** True when any website may embed or hotlink objects. */
    val isOpen: Boolean get() = referers.isEmpty()
}

enum class VersioningStatus { Off, Enabled, Suspended }

data class LifecycleSummary(
    val ruleCount: Int,
    /** An enabled rule that aborts incomplete multipart uploads (AbortMultipartUpload) exists. */
    val abortsIncompleteUploads: Boolean,
)

data class IncompleteUploads(
    /** Number of incomplete multipart uploads found (capped at [scanLimit]). */
    val count: Int,
    /** True when more uploads exist than were scanned. */
    val truncated: Boolean,
    val oldestInitiatedMillis: Long?,
    val scanLimit: Int,
)
