package app.yunxia.core.oss

import android.content.Context
import app.yunxia.core.oss.internal.BucketSecurityOperations
import app.yunxia.core.oss.internal.ClockSkew
import app.yunxia.core.oss.internal.LiveCredentialProvider
import app.yunxia.core.oss.internal.OssActions
import app.yunxia.core.oss.internal.OssEndpoints
import app.yunxia.core.oss.internal.OssErrors
import app.yunxia.core.oss.internal.OssHttpClient
import app.yunxia.core.oss.internal.OssMappers
import app.yunxia.core.oss.internal.OssPresigner
import app.yunxia.core.oss.internal.RestOperations
import app.yunxia.core.oss.internal.SdkFailure
import app.yunxia.core.oss.internal.StsClient
import app.yunxia.core.oss.internal.ThrottledProgress
import app.yunxia.core.oss.internal.awaitSdk
import app.yunxia.core.oss.internal.mapSdkFailure
import app.yunxia.core.oss.internal.restartIfUploadVanished
import app.yunxia.core.oss.internal.skewServerTime
import app.yunxia.core.oss.internal.toSigning
import com.alibaba.sdk.android.oss.ClientConfiguration
import com.alibaba.sdk.android.oss.OSSClient
import com.alibaba.sdk.android.oss.ServiceException
import com.alibaba.sdk.android.oss.callback.OSSCompletedCallback
import com.alibaba.sdk.android.oss.callback.OSSProgressCallback
import com.alibaba.sdk.android.oss.common.OSSLog
import com.alibaba.sdk.android.oss.common.utils.DateUtil
import com.alibaba.sdk.android.oss.internal.OSSAsyncTask
import com.alibaba.sdk.android.oss.model.DeleteMultipleObjectRequest
import com.alibaba.sdk.android.oss.model.DeleteMultipleObjectResult
import com.alibaba.sdk.android.oss.model.GetBucketACLRequest
import com.alibaba.sdk.android.oss.model.GetBucketACLResult
import com.alibaba.sdk.android.oss.model.GetBucketInfoRequest
import com.alibaba.sdk.android.oss.model.GetBucketInfoResult
import com.alibaba.sdk.android.oss.model.GetObjectACLRequest
import com.alibaba.sdk.android.oss.model.GetObjectACLResult
import com.alibaba.sdk.android.oss.model.GetObjectRequest
import com.alibaba.sdk.android.oss.model.GetObjectResult
import com.alibaba.sdk.android.oss.model.HeadObjectRequest
import com.alibaba.sdk.android.oss.model.HeadObjectResult
import com.alibaba.sdk.android.oss.model.ListBucketsRequest
import com.alibaba.sdk.android.oss.model.ListBucketsResult
import com.alibaba.sdk.android.oss.model.ListObjectsRequest
import com.alibaba.sdk.android.oss.model.ListObjectsResult
import com.alibaba.sdk.android.oss.model.OSSRequest
import com.alibaba.sdk.android.oss.model.OSSResult
import com.alibaba.sdk.android.oss.model.ObjectMetadata
import com.alibaba.sdk.android.oss.model.PutObjectRequest
import com.alibaba.sdk.android.oss.model.PutObjectResult
import com.alibaba.sdk.android.oss.model.Range
import com.alibaba.sdk.android.oss.model.ResumableUploadRequest
import com.alibaba.sdk.android.oss.model.ResumableUploadResult
import com.alibaba.sdk.android.oss.signer.SignVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Production [OssGateway] on the official Aliyun OSS Android SDK (Signature V4, one SDK client per
 * region), plus a small V4-signed OkHttp client for what the SDK lacks: GetBucketStat,
 * GetBucketLocation, CopyObject with x-oss-forbid-overwrite, UploadPartCopy, presigned URLs and the
 * bucket security sub-resources; and an RPC-signed STS client for GetCallerIdentity.
 */
internal class SdkOssGateway(
    private val context: Context,
    private val credentials: OssCredentialsProvider,
    private val options: OssClientOptions,
) : OssGateway {

    init {
        // SDK logging would print canonical requests (and file-log them); keep it off.
        OSSLog.disableLog()
    }

    private val clock = ClockSkew(
        sdkHook = { DateUtil.setCurrentServerTime(it) },
        sdkOffset = { DateUtil.getFixedSkewedTimeMillis() - System.currentTimeMillis() },
    )

    override val clockOffsetMillis: Long
        get() = clock.offsetMillis

    private val threadIndex = AtomicInteger()

    /** SDK task executor. Unbounded (idle threads die after 30 s) so long uploads never starve listing. */
    private val executor: ExecutorService = ThreadPoolExecutor(
        0, Int.MAX_VALUE, 30, TimeUnit.SECONDS, SynchronousQueue(),
    ) { r -> Thread(r, "yunxia-oss-${threadIndex.incrementAndGet()}").apply { isDaemon = true } }

    private val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(options.connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(options.socketTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(options.socketTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        // The SDK and OssHttpClient retry themselves.
        .retryOnConnectionFailure(false)
        .build()

    private val http = OssHttpClient(
        okHttp = okHttp,
        credentials = { credentials.current().toSigning() },
        clock = clock,
        maxRetries = options.maxRetries,
        userAgent = "aliyun-sdk-android ${options.userAgentSuffix}",
    )

    private val rest = RestOperations(http, options.endpointMode, options.defaultRegion)

    private val security = BucketSecurityOperations(http)

    private val sts = StsClient(
        okHttp = okHttp,
        credentials = { credentials.current().toSigning() },
        clock = clock,
        maxRetries = options.maxRetries,
        userAgent = "aliyun-sdk-android ${options.userAgentSuffix}",
    )

    private val sdkCredentials = LiveCredentialProvider(credentials)
    private val clients = ConcurrentHashMap<String, OSSClient>()
    private val closed = AtomicBoolean(false)

    // ---------------------------------------------------------------- clients

    private fun clientFor(region: String, mode: EndpointMode = options.endpointMode): OSSClient {
        check(!closed.get()) { "OssGateway is closed" }
        val r = OssEndpoints.normalizeRegion(region)
        val host = OssEndpoints.endpointHost(r, mode)
        return clients.getOrPut("$r|$host") {
            val conf = ClientConfiguration().apply {
                setSignVersion(SignVersion.V4)
                setConnectionTimeout(options.connectTimeoutMs)
                setSocketTimeout(options.socketTimeoutMs)
                setMaxErrorRetry(options.maxRetries)
                setUserAgentMark(options.userAgentSuffix)
                setCheckCRC64(true)
                setOkHttpClient(okHttp)
                setExecutorService(executor)
            }
            OSSClient(context, "https://$host", sdkCredentials, conf).also { it.setRegion(r) }
        }
    }

    /** Account-level calls go to the default region's public endpoint. */
    private fun accountClient() = clientFor(options.defaultRegion, EndpointMode.Public)

    /**
     * Runs an SDK call on IO, maps failures, and retries once after correcting the clock when OSS
     * answers RequestTimeTooSkewed (the SDK normally fixes skew itself; this covers maxRetries = 0).
     */
    private suspend fun <Req : OSSRequest, Res : OSSResult> sdk(
        action: String,
        hasKey: Boolean = true,
        start: (OSSCompletedCallback<Req, Res>) -> OSSAsyncTask<Res>,
    ): Res = withContext(Dispatchers.IO) {
        var skewRetried = false
        var result: Res? = null
        while (result == null) {
            try {
                result = awaitSdk(start)
                clock.syncFromSdk()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                clock.syncFromSdk()
                val serverTime = skewServerTime(e)
                if (serverTime == null || skewRetried) throw mapSdkFailure(e, action, hasKey)
                clock.updateFromServerTime(serverTime)
                skewRetried = true
            }
        }
        result
    }

    private suspend fun <T> io(block: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.IO, block)

    // ---------------------------------------------------------------- buckets

    override suspend fun listBuckets(): List<BucketInfo> {
        val client = accountClient()
        val out = ArrayList<BucketInfo>()
        var marker: String? = null
        do {
            val req = ListBucketsRequest(null, marker, 1000)
            val res = sdk<ListBucketsRequest, ListBucketsResult>(OssActions.LIST_BUCKETS, hasKey = false) { cb ->
                client.asyncListBuckets(req, cb)
            }
            res.buckets.orEmpty().forEach { b ->
                out += BucketInfo(
                    name = b.name,
                    region = OssEndpoints.normalizeRegion(b.location ?: options.defaultRegion),
                    storageClass = OssMappers.storageClass(b.storageClass),
                    creationDateMillis = b.createDate?.time,
                )
            }
            val next = res.nextMarker
            marker = if (res.truncated && !next.isNullOrEmpty() && next != marker) next else null
        } while (marker != null)
        return out
    }

    override suspend fun getBucketRegion(bucketName: String): String = io {
        try {
            rest.getBucketLocation(bucketName)
        } catch (e: OssException) {
            if (e.kind != OssErrorKind.AccessDenied) throw e
            // No oss:GetBucketLocation? GetBucketInfo also reveals the region (or the endpoint hint).
            val client = accountClient()
            val fromInfo = try {
                val info = awaitSdk<GetBucketInfoRequest, GetBucketInfoResult> { cb ->
                    client.asyncGetBucketInfo(GetBucketInfoRequest(bucketName), cb)
                }
                info.bucket?.location?.let { OssEndpoints.normalizeRegion(it) }
            } catch (c: CancellationException) {
                throw c
            } catch (other: Throwable) {
                val raw = ((other as? SdkFailure)?.error as? ServiceException)?.rawMessage
                OssErrors.endpointRegionHint(raw)
            }
            if (fromInfo != null) return@io fromInfo
            // Still denied without an endpoint hint? Probe ListObjects on the default region:
            // succeeds if the bucket lives there, or yields an <Endpoint> hint if it lives elsewhere.
            val fallbackRegion = OssEndpoints.normalizeRegion(options.defaultRegion)
            try {
                listObjects(BucketRef(bucketName, fallbackRegion), "", "/", null, 1)
                fallbackRegion
            } catch (c: CancellationException) {
                throw c
            } catch (other: OssException) {
                other.endpointRegionHint ?: throw e
            } catch (_: Throwable) {
                throw e
            }
        }
    }

    override suspend fun getBucketAcl(bucket: BucketRef): Acl {
        val client = clientFor(bucket.region)
        val res = sdk<GetBucketACLRequest, GetBucketACLResult>(OssActions.GET_BUCKET_ACL, hasKey = false) { cb ->
            client.asyncGetBucketACL(GetBucketACLRequest(bucket.name), cb)
        }
        return OssMappers.acl(res.bucketACL)
    }

    override suspend fun getObjectAcl(bucket: BucketRef, key: String): Acl {
        val client = clientFor(bucket.region)
        val res = sdk<GetObjectACLRequest, GetObjectACLResult>(OssActions.GET_OBJECT_ACL, hasKey = true) { cb ->
            client.asyncGetObjectACL(GetObjectACLRequest(bucket.name, key), cb)
        }
        return OssMappers.acl(res.objectACL)
    }

    override suspend fun getBucketStat(bucket: BucketRef): BucketStat = io { rest.getBucketStat(bucket) }

    // ---------------------------------------------------------------- objects

    override suspend fun listObjects(
        bucket: BucketRef,
        prefix: String,
        delimiter: String?,
        continuationToken: String?,
        maxKeys: Int,
    ): ListPage {
        val client = clientFor(bucket.region)
        // The SDK has no ListObjectsV2; V1 with the marker as continuation token is equivalent here.
        val req = ListObjectsRequest(
            bucket.name,
            prefix.ifEmpty { null },
            continuationToken?.ifEmpty { null },
            delimiter?.ifEmpty { null },
            maxKeys.coerceIn(1, 1000),
        )
        val res = sdk<ListObjectsRequest, ListObjectsResult>(OssActions.LIST_OBJECTS, hasKey = false) { cb ->
            client.asyncListObjects(req, cb)
        }
        return OssMappers.listPage(
            prefix = prefix,
            commonPrefixes = res.commonPrefixes.orEmpty(),
            objects = res.objectSummaries.orEmpty().map {
                OssMappers.RawObject(it.key, it.size, it.lastModified?.time, it.eTag, it.storageClass)
            },
            truncated = res.isTruncated,
            nextMarker = res.nextMarker,
        )
    }

    private suspend fun headRaw(bucket: BucketRef, key: String): Map<String, String> {
        val client = clientFor(bucket.region)
        val res = sdk<HeadObjectRequest, HeadObjectResult>(OssActions.GET_OBJECT) { cb ->
            client.asyncHeadObject(HeadObjectRequest(bucket.name, key), cb)
        }
        return res.responseHeader.orEmpty()
    }

    override suspend fun headObject(bucket: BucketRef, key: String): ObjectMeta =
        OssMappers.objectMeta(key, headRaw(bucket, key))

    override suspend fun putEmptyObject(bucket: BucketRef, key: String) {
        val client = clientFor(bucket.region)
        val req = PutObjectRequest(bucket.name, key, ByteArray(0), ObjectMetadata().apply {
            contentType = "application/octet-stream"
        })
        sdk<PutObjectRequest, PutObjectResult>(OssActions.PUT_OBJECT) { cb -> client.asyncPutObject(req, cb) }
    }

    override suspend fun deleteObjects(bucket: BucketRef, keys: List<String>): DeleteResult {
        if (keys.isEmpty()) return DeleteResult(emptyList(), emptyMap())
        val client = clientFor(bucket.region)
        val deleted = ArrayList<String>()
        val failed = LinkedHashMap<String, String>()
        var firstError: OssException? = null
        val batches = keys.distinct().chunked(DELETE_BATCH)
        for ((index, batch) in batches.withIndex()) {
            try {
                // Quiet mode: OSS reports nothing for successful keys, so a batch that returns is all deleted.
                sdk<DeleteMultipleObjectRequest, DeleteMultipleObjectResult>(OssActions.DELETE_OBJECT, hasKey = false) { cb ->
                    client.asyncDeleteMultipleObject(DeleteMultipleObjectRequest(bucket.name, batch, true), cb)
                }
                deleted += batch
            } catch (e: OssException) {
                if (firstError == null) firstError = e
                val reason = e.code ?: e.kind.name
                batch.forEach { failed[it] = reason }
                // Credentials or permissions will not get better for the next batch.
                if (!e.retryable) {
                    batches.drop(index + 1).flatten().forEach { failed[it] = reason }
                    break
                }
            }
        }
        if (deleted.isEmpty() && firstError != null) throw firstError
        return DeleteResult(deleted, failed)
    }

    override suspend fun copyObject(
        bucket: BucketRef,
        sourceKey: String,
        targetKey: String,
        forbidOverwrite: Boolean,
        onProgress: ProgressListener?,
    ) {
        val headers = headRaw(bucket, sourceKey)
        val size = OssMappers.objectMeta(sourceKey, headers).size
        io {
            if (size < MULTIPART_COPY_THRESHOLD) {
                onProgress?.invoke(0, size)
                rest.copyObjectSimple(bucket, sourceKey, targetKey, forbidOverwrite)
                onProgress?.invoke(size, size)
            } else {
                rest.copyObjectMultipart(bucket, sourceKey, targetKey, size, headers, forbidOverwrite, onProgress)
            }
        }
    }

    override suspend fun readBytes(bucket: BucketRef, key: String, maxBytes: Long): ByteArray {
        if (maxBytes <= 0) return ByteArray(0)
        val client = clientFor(bucket.region)
        val req = GetObjectRequest(bucket.name, key).apply { range = Range(0, maxBytes - 1) }
        var task: OSSAsyncTask<*>? = null
        val res = try {
            sdk<GetObjectRequest, GetObjectResult>(OssActions.GET_OBJECT) { cb ->
                client.asyncGetObject(req, cb).also { task = it }
            }
        } catch (e: OssException) {
            if (e.httpStatus == 416) return ByteArray(0) // empty object
            throw e
        }
        val stream = res.objectContent ?: return ByteArray(0)
        return readWithCancellation(stream, { task }, OssActions.GET_OBJECT) {
            stream.use { input ->
                // OSS ignores an out-of-range Range and returns the whole object; never read past maxBytes.
                val cap = maxBytes.coerceAtMost(Int.MAX_VALUE - 8L).toInt()
                val out = java.io.ByteArrayOutputStream(minOf(cap, 64 * 1024))
                val buf = ByteArray(BUFFER)
                var total = 0
                while (total < cap) {
                    ensureActive()
                    val n = input.read(buf, 0, minOf(buf.size, cap - total))
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                out.toByteArray()
            }
        }
    }

    // ---------------------------------------------------------------- transfers

    override suspend fun upload(request: UploadRequest, onProgress: ProgressListener): UploadResult {
        val bucket = request.bucket
        val client = clientFor(bucket.region)
        val size = request.source.size
        val metadata = ObjectMetadata().apply {
            request.contentType?.takeIf { it.isNotBlank() }?.let { contentType = it }
            if (request.forbidOverwrite) setHeader(RestOperations.FORBID_OVERWRITE, "true")
            OssMappers.storageClassHeader(request.storageClass)?.let { setHeader(STORAGE_CLASS_HEADER, it) }
        }
        val progress = ThrottledProgress(onProgress)

        if ((size < SIMPLE_UPLOAD_LIMIT && request.partSizeBytes == null) || size == 0L) {
            val put = when (val src = request.source) {
                is UploadSource.LocalFile -> if (size == 0L) {
                    PutObjectRequest(bucket.name, request.key, ByteArray(0), metadata)
                } else {
                    PutObjectRequest(bucket.name, request.key, src.file.absolutePath, metadata)
                }
                is UploadSource.ContentUri -> if (size == 0L) {
                    PutObjectRequest(bucket.name, request.key, ByteArray(0), metadata)
                } else {
                    PutObjectRequest(bucket.name, request.key, src.uri, metadata)
                }
            }
            put.setCRC64(OSSRequest.CRC64Config.YES)
            put.progressCallback = OSSProgressCallback<PutObjectRequest> { _, current, total -> progress.report(current, total) }
            val res = sdk<PutObjectRequest, PutObjectResult>(OssActions.PUT_OBJECT) { cb -> client.asyncPutObject(put, cb) }
            progress.finish(size, size)
            return UploadResult(request.key, res.eTag?.trim('"'), OssMappers.crc64(res.responseHeader))
        }

        io { request.checkpointDir.mkdirs() }
        val dir = request.checkpointDir.absolutePath
        var partProgress = progress
        val res = restartIfUploadVanished(request.checkpointDir) {
            // A restart counts from zero again, which one throttle would drop as going backwards.
            val attemptProgress = ThrottledProgress(onProgress).also { partProgress = it }
            val resumable = when (val src = request.source) {
                is UploadSource.LocalFile -> ResumableUploadRequest(bucket.name, request.key, src.file.absolutePath, metadata, dir)
                is UploadSource.ContentUri -> ResumableUploadRequest(bucket.name, request.key, src.uri, metadata, dir)
            }
            // Same size + same request => same part size => the SDK finds the same checkpoint record.
            resumable.partSize = OssMappers.partSize(size, request.partSizeBytes)
            resumable.setDeleteUploadOnCancelling(false)
            resumable.setCRC64(OSSRequest.CRC64Config.YES)
            resumable.setProgressCallback(OSSProgressCallback<ResumableUploadRequest> { _, current, total -> attemptProgress.report(current, total) })
            sdk<ResumableUploadRequest, ResumableUploadResult>(OssActions.PUT_OBJECT) { cb ->
                client.asyncResumableUpload(resumable, cb)
            }
        }
        partProgress.finish(size, size)
        return UploadResult(request.key, res.eTag?.trim('"'), OssMappers.crc64(res.responseHeader))
    }

    override suspend fun download(request: DownloadRequest, onProgress: ProgressListener): DownloadResult =
        download(request, onProgress, allowRestart = true)

    private suspend fun download(request: DownloadRequest, onProgress: ProgressListener, allowRestart: Boolean): DownloadResult {
        val bucket = request.bucket
        val dest = request.destination
        val existing = io {
            dest.parentFile?.mkdirs()
            if (dest.exists()) dest.length() else 0L
        }
        val client = clientFor(bucket.region)
        val req = GetObjectRequest(bucket.name, request.key).apply {
            if (existing > 0) range = Range(existing, Range.INFINITE)
        }
        var task: OSSAsyncTask<*>? = null
        val res = try {
            sdk<GetObjectRequest, GetObjectResult>(OssActions.GET_OBJECT) { cb ->
                client.asyncGetObject(req, cb).also { task = it }
            }
        } catch (e: OssException) {
            if (existing > 0 && e.httpStatus == 416 && allowRestart) {
                val meta = headObject(bucket, request.key)
                if (meta.size == existing) {
                    onProgress(existing, existing)
                    return DownloadResult(existing, meta.eTag)
                }
                io { RandomAccessFile(dest, "rw").use { it.setLength(0) } }
                return download(request, onProgress, allowRestart = false)
            }
            throw e
        }
        val headers = res.responseHeader.orEmpty()
        // 206: the Range was honoured, append. 200: OSS sent the whole object (e.g. Range past the end).
        val append = existing > 0 && res.statusCode == 206
        val start = if (append) existing else 0L
        val total = parseContentRangeTotal(OssMappers.header(headers, "Content-Range"))
            ?: (start + res.contentLength.coerceAtLeast(0))
        val eTag = OssMappers.header(headers, "ETag")?.trim()?.trim('"')
        val stream = res.objectContent ?: throw OssException(OssErrorKind.Unknown, message = "Empty response body")
        val progress = ThrottledProgress(onProgress)
        progress.report(start, total)
        val written = try {
            readWithCancellation(stream, { task }, OssActions.GET_OBJECT) {
                var done = start
                stream.use { input ->
                    FileOutputStream(dest, append).use { out ->
                        val buf = ByteArray(BUFFER)
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            progress.report(done, total)
                        }
                    }
                }
                done
            }
        } catch (e: OssException) {
            // A CRC mismatch means the file is damaged; resuming from it would keep the damage.
            if (e.code == "InconsistentCRC") io { dest.delete() }
            throw e
        }
        if (total > 0 && written < total) {
            // The connection ended early without an error; keep the bytes so the next attempt resumes.
            throw OssException(OssErrorKind.Network, message = "Connection closed after $written of $total bytes")
        }
        progress.finish(written, written)
        return DownloadResult(written, eTag)
    }

    /**
     * Reads an SDK response stream on IO. Cancelling the coroutine cancels the SDK task and closes the
     * stream so a blocked read returns at once.
     */
    private suspend fun <T> readWithCancellation(
        stream: InputStream,
        task: () -> OSSAsyncTask<*>?,
        action: String,
        block: suspend CoroutineScope.() -> T,
    ): T {
        val finished = AtomicBoolean(false)
        try {
            return coroutineScope {
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finished.get()) {
                            try { task()?.cancel() } catch (_: Exception) { }
                            try { stream.close() } catch (_: Exception) { }
                        }
                    }
                }
                try {
                    withContext(Dispatchers.IO, block)
                } finally {
                    finished.set(true)
                    watcher.cancel()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            try { stream.close() } catch (_: Exception) { }
            throw OssErrors.from(e, action)
        }
    }

    // ---------------------------------------------------------------- URLs

    override fun presignGet(
        bucket: BucketRef,
        key: String,
        expiresInSeconds: Long,
        process: String?,
        customDomain: String?,
    ): String = OssPresigner.presignGet(
        bucket = bucket,
        key = key,
        expiresInSeconds = expiresInSeconds,
        process = process,
        customDomain = customDomain,
        credentials = credentials.current().toSigning(),
        nowMillis = clock.now(),
        mode = options.endpointMode,
    )

    override fun publicUrl(bucket: BucketRef, key: String, customDomain: String?): String =
        OssPresigner.publicUrl(bucket, key, customDomain, options.endpointMode)

    // ---------------------------------------------------------------- security configuration

    override suspend fun getCallerIdentity(): CallerIdentity = io { sts.getCallerIdentity() }

    override suspend fun putBucketAcl(bucket: BucketRef, acl: Acl) {
        BucketSecurityOperations.aclHeader(acl) // fail fast on Default / Unknown, before any I/O
        io { security.putBucketAcl(bucket, acl) }
    }

    override suspend fun getBucketReferer(bucket: BucketRef): RefererConfig = io { security.getReferer(bucket) }

    override suspend fun putBucketReferer(bucket: BucketRef, config: RefererConfig) =
        io { security.putReferer(bucket, config) }

    override suspend fun getBucketVersioning(bucket: BucketRef): VersioningStatus = io { security.getVersioning(bucket) }

    override suspend fun enableBucketVersioning(bucket: BucketRef) = io { security.enableVersioning(bucket) }

    override suspend fun getBucketEncryption(bucket: BucketRef): String? = io { security.getEncryption(bucket) }

    override suspend fun enableBucketEncryption(bucket: BucketRef) = io { security.enableEncryption(bucket) }

    override suspend fun isBucketLoggingEnabled(bucket: BucketRef): Boolean = io { security.isLoggingEnabled(bucket) }

    override suspend fun getBucketLifecycle(bucket: BucketRef): LifecycleSummary = io { security.getLifecycle(bucket) }

    override suspend fun addAbortIncompleteUploadsRule(bucket: BucketRef, days: Int) {
        require(days >= 1) { "days must be at least 1, was $days" }
        io { security.addAbortIncompleteUploadsRule(bucket, days) }
    }

    override suspend fun countIncompleteUploads(bucket: BucketRef, scanLimit: Int): IncompleteUploads =
        io { security.countIncompleteUploads(bucket, scanLimit) }

    override suspend fun abortIncompleteUploads(bucket: BucketRef): Int = io { security.abortIncompleteUploads(bucket) }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        clients.clear()
        executor.shutdown()
        okHttp.dispatcher.executorService.shutdown()
        okHttp.connectionPool.evictAll()
    }

    companion object {
        private const val SIMPLE_UPLOAD_LIMIT = 5L * 1024 * 1024
        private const val MULTIPART_COPY_THRESHOLD = 1L * 1024 * 1024 * 1024
        private const val DELETE_BATCH = 1000
        private const val BUFFER = 64 * 1024
        private const val STORAGE_CLASS_HEADER = "x-oss-storage-class"

        /** "bytes 100-199/2000" -> 2000. */
        fun parseContentRangeTotal(value: String?): Long? =
            value?.substringAfterLast('/', "")?.trim()?.takeIf { it != "*" }?.toLongOrNull()
    }
}
