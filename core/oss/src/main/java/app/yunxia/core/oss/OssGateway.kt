package app.yunxia.core.oss

import android.content.Context

/**
 * Everything the app needs from OSS, for ONE account. All suspend functions are main-safe
 * (they switch to IO internally), throw [OssException] on failure, and honour coroutine
 * cancellation (cancelling aborts the HTTP call; a cancelled upload keeps its checkpoint).
 *
 * Requests are signed with Signature V4. Each bucket is addressed through its own region's
 * endpoint (oss-<region>.aliyuncs.com, or oss-accelerate.aliyuncs.com in Accelerate mode).
 * If OSS answers RequestTimeTooSkewed, the gateway reads the server Date, stores the offset in
 * [clockOffsetMillis], and retries once with corrected time.
 */
interface OssGateway {
    /** Server time minus device time, learned from responses. 0 until known. */
    val clockOffsetMillis: Long

    suspend fun listBuckets(): List<BucketInfo>

    /** Region id of a bucket the account cannot list (e.g. "cn-beijing"). */
    suspend fun getBucketRegion(bucketName: String): String

    suspend fun getBucketAcl(bucket: BucketRef): Acl

    /** Object ACL. Only an explicit [Acl.Default] inherits the bucket ACL. */
    suspend fun getObjectAcl(bucket: BucketRef, key: String): Acl

    /** Needs oss:GetBucketStat; callers treat AccessDenied as "unknown". */
    suspend fun getBucketStat(bucket: BucketRef): BucketStat

    /** ListObjectsV2. [prefix] "" for the root. delimiter "/" lists one level; null lists recursively. */
    suspend fun listObjects(
        bucket: BucketRef,
        prefix: String,
        delimiter: String? = "/",
        continuationToken: String? = null,
        maxKeys: Int = 200,
    ): ListPage

    suspend fun headObject(bucket: BucketRef, key: String): ObjectMeta

    /** Writes a zero-byte object, used for folder markers ("name/"). */
    suspend fun putEmptyObject(bucket: BucketRef, key: String)

    /** DeleteMultipleObjects; [keys] may be longer than 1000, the gateway batches. */
    suspend fun deleteObjects(bucket: BucketRef, keys: List<String>): DeleteResult

    /** Server-side copy inside one bucket. Objects of 1 GB or more use multipart copy. */
    suspend fun copyObject(
        bucket: BucketRef,
        sourceKey: String,
        targetKey: String,
        forbidOverwrite: Boolean = true,
        onProgress: ProgressListener? = null,
    )

    /** Reads up to [maxBytes] from the start of an object (text preview). */
    suspend fun readBytes(bucket: BucketRef, key: String, maxBytes: Long): ByteArray

    suspend fun upload(request: UploadRequest, onProgress: ProgressListener): UploadResult

    suspend fun download(request: DownloadRequest, onProgress: ProgressListener): DownloadResult

    /**
     * V4 presigned GET URL. [expiresInSeconds] must be 1..604800 (7 days).
     * [process] is an x-oss-process value such as "image/resize,m_lfit,w_256/format,webp".
     * [customDomain] like "img.example.com" signs for a CNAME-bound domain instead.
     */
    fun presignGet(
        bucket: BucketRef,
        key: String,
        expiresInSeconds: Long,
        process: String? = null,
        customDomain: String? = null,
    ): String

    /** Unsigned URL, valid only for public-read buckets. */
    fun publicUrl(bucket: BucketRef, key: String, customDomain: String? = null): String


    // ---------- Security configuration (0.5) ----------
    // Getters throw OssException(kind = AccessDenied) when the RAM user lacks the read permission;
    // callers present that as "cannot check", never as "passed".

    /** STS GetCallerIdentity on sts.aliyuncs.com (RPC signature). Works for any valid credentials. */
    suspend fun getCallerIdentity(): CallerIdentity

    /** oss:PutBucketAcl. Only Private / PublicRead / PublicReadWrite are valid. */
    suspend fun putBucketAcl(bucket: BucketRef, acl: Acl)

    /** oss:GetBucketReferer. A bucket that never configured it returns the default open config. */
    suspend fun getBucketReferer(bucket: BucketRef): RefererConfig

    /** oss:PutBucketReferer. Writes [config] as a whole. */
    suspend fun putBucketReferer(bucket: BucketRef, config: RefererConfig)

    /** oss:GetBucketVersioning. */
    suspend fun getBucketVersioning(bucket: BucketRef): VersioningStatus

    /** oss:PutBucketVersioning with Status=Enabled. */
    suspend fun enableBucketVersioning(bucket: BucketRef)

    /** oss:GetBucketEncryption. Null when no server-side encryption rule exists. */
    suspend fun getBucketEncryption(bucket: BucketRef): String?

    /** oss:PutBucketEncryption with SSEAlgorithm=AES256 (OSS-managed keys). */
    suspend fun enableBucketEncryption(bucket: BucketRef)

    /** oss:GetBucketLogging. True when access logging is enabled. */
    suspend fun isBucketLoggingEnabled(bucket: BucketRef): Boolean

    /** oss:GetBucketLifecycle. No configuration yields ruleCount 0. */
    suspend fun getBucketLifecycle(bucket: BucketRef): LifecycleSummary

    /**
     * Adds an enabled, whole-bucket rule that aborts incomplete multipart uploads after [days] days.
     * Reads the existing configuration and appends to it verbatim (needs oss:GetBucketLifecycle and
     * oss:PutBucketLifecycle); existing rules are never changed or dropped. No-op when such a rule exists.
     */
    suspend fun addAbortIncompleteUploadsRule(bucket: BucketRef, days: Int = 7)

    /** oss:ListMultipartUploads over the whole bucket, scanning at most [scanLimit] uploads. */
    suspend fun countIncompleteUploads(bucket: BucketRef, scanLimit: Int = 1000): IncompleteUploads

    /** Aborts every incomplete multipart upload (oss:ListMultipartUploads + oss:AbortMultipartUpload). Returns how many. */
    suspend fun abortIncompleteUploads(bucket: BucketRef): Int

    fun close()
}

object OssGateways {
    /** Creates the production gateway backed by the official Aliyun OSS Android SDK. */
    fun create(
        context: Context,
        credentials: OssCredentialsProvider,
        options: OssClientOptions = OssClientOptions(),
    ): OssGateway = SdkOssGateway(context.applicationContext, credentials, options)
}
