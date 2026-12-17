package app.yunxia.core.oss.internal

import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.BucketStat
import app.yunxia.core.oss.EndpointMode
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.ProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * A request addressed to [bucket] through its region endpoint (or the accelerate endpoint in
 * [EndpointMode.Accelerate]), signed for the bucket's region.
 */
internal fun bucketHttpRequest(
    bucket: BucketRef,
    mode: EndpointMode,
    method: String,
    key: String? = null,
    query: List<Pair<String, String?>> = emptyList(),
    headers: Map<String, String> = emptyMap(),
    body: ByteArray? = null,
    contentType: String? = null,
) = OssHttpRequest(
    method = method,
    bucket = bucket.name,
    key = key,
    region = bucket.region,
    host = OssEndpoints.bucketHost(bucket.name, bucket.region, mode),
    query = query,
    headers = headers,
    body = body,
    contentType = contentType,
)

/** Operations implemented on [OssHttpClient] because the SDK lacks them (or cannot set the headers we need). */
internal class RestOperations(
    private val http: OssHttpClient,
    private val mode: EndpointMode,
    private val defaultRegion: String,
) {
    private fun bucketRequest(
        bucket: BucketRef,
        method: String,
        key: String? = null,
        query: List<Pair<String, String?>> = emptyList(),
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
    ) = bucketHttpRequest(bucket, mode, method, key, query, headers, body, contentType)

    /** GetBucketStat: GET /?stat. */
    suspend fun getBucketStat(bucket: BucketRef): BucketStat {
        val resp = http.execute(bucketRequest(bucket, "GET", query = listOf("stat" to null)), OssActions.GET_BUCKET_STAT)
        return parseBucketStat(resp.body)
    }

    /**
     * GetBucketLocation through the default region's public endpoint. If OSS answers that the bucket
     * must be addressed through another endpoint, the region is taken from that hint.
     */
    suspend fun getBucketLocation(bucketName: String): String {
        val region = OssEndpoints.normalizeRegion(defaultRegion)
        val req = OssHttpRequest(
            method = "GET",
            bucket = bucketName,
            key = null,
            region = region,
            host = "$bucketName.${OssEndpoints.publicEndpointHost(region)}",
            query = listOf("location" to null),
        )
        val resp = http.executeRaw(req)
        if (resp.isSuccessful) return parseLocation(resp.body)
        OssErrors.endpointRegionHint(resp.bodyString)?.let { return it }
        throw http.toException(req, resp, OssActions.GET_BUCKET_LOCATION)
    }

    /** CopyObject (same bucket), keeping the source's metadata. */
    suspend fun copyObjectSimple(bucket: BucketRef, sourceKey: String, targetKey: String, forbidOverwrite: Boolean): String? {
        val headers = linkedMapOf("x-oss-copy-source" to copySource(bucket.name, sourceKey))
        if (forbidOverwrite) headers[FORBID_OVERWRITE] = "true"
        val resp = http.execute(bucketRequest(bucket, "PUT", key = targetKey, headers = headers), OssActions.PUT_OBJECT)
        return runCatching { OssXml.text(OssXml.parse(resp.body), "ETag")?.trim('"') }.getOrNull()
    }

    /**
     * Multipart copy: InitiateMultipartUpload, UploadPartCopy (a few parts in parallel),
     * CompleteMultipartUpload. Aborts the upload on failure or cancellation.
     */
    suspend fun copyObjectMultipart(
        bucket: BucketRef,
        sourceKey: String,
        targetKey: String,
        size: Long,
        sourceHeaders: Map<String, String>,
        forbidOverwrite: Boolean,
        onProgress: ProgressListener?,
    ) {
        val initHeaders = LinkedHashMap<String, String>()
        if (forbidOverwrite) initHeaders[FORBID_OVERWRITE] = "true"
        // Preserve what a plain CopyObject would keep: content headers and user metadata.
        var contentType: String? = null
        for ((name, value) in sourceHeaders) {
            val lower = name.lowercase()
            when {
                lower == "content-type" -> contentType = value
                lower.startsWith("x-oss-meta-") || lower == "cache-control" || lower == "content-disposition" ||
                    lower == "content-encoding" || lower == "content-language" || lower == "expires" -> initHeaders[lower] = value
            }
        }
        val init = http.execute(
            bucketRequest(bucket, "POST", key = targetKey, query = listOf("uploads" to null), headers = initHeaders, contentType = contentType),
            OssActions.PUT_OBJECT,
        )
        val uploadId = OssXml.text(OssXml.parse(init.body), "UploadId")
            ?: throw OssException(OssErrorKind.Unknown, message = "InitiateMultipartUpload returned no UploadId")
        val parts = planCopyParts(size)
        val done = AtomicLong(0)
        val progress = onProgress?.let { ThrottledProgress(it) }
        progress?.report(0, size)
        try {
            val etags = coroutineScope {
                val gate = Semaphore(COPY_PARALLELISM)
                parts.map { part ->
                    async {
                        gate.withPermit {
                            val headers = mapOf(
                                "x-oss-copy-source" to copySource(bucket.name, sourceKey),
                                "x-oss-copy-source-range" to "bytes=${part.first}-${part.last}",
                            )
                            val resp = http.execute(
                                bucketRequest(
                                    bucket, "PUT", key = targetKey, headers = headers,
                                    query = listOf("partNumber" to part.number.toString(), "uploadId" to uploadId),
                                ),
                                OssActions.PUT_OBJECT,
                            )
                            val etag = resp.header("ETag") ?: OssXml.text(OssXml.parse(resp.body), "ETag")
                                ?: throw OssException(OssErrorKind.Unknown, message = "UploadPartCopy returned no ETag")
                            progress?.report(done.addAndGet(part.length), size)
                            part.number to etag
                        }
                    }
                }.awaitAll()
            }
            val completeHeaders = if (forbidOverwrite) mapOf(FORBID_OVERWRITE to "true") else emptyMap()
            http.execute(
                bucketRequest(
                    bucket, "POST", key = targetKey, query = listOf("uploadId" to uploadId),
                    headers = completeHeaders, body = completeXml(etags).toByteArray(Charsets.UTF_8), contentType = "application/xml",
                ),
                OssActions.PUT_OBJECT,
            )
            progress?.finish(size, size)
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                runCatching {
                    http.executeRaw(bucketRequest(bucket, "DELETE", key = targetKey, query = listOf("uploadId" to uploadId)))
                }
            }
            if (t is CancellationException) throw t
            throw OssErrors.from(t, OssActions.PUT_OBJECT)
        }
    }

    data class CopyPart(val number: Int, val first: Long, val last: Long) {
        val length: Long get() = last - first + 1
    }

    companion object {
        const val FORBID_OVERWRITE = "x-oss-forbid-overwrite"
        const val COPY_PARALLELISM = 4
        const val MIN_COPY_PART = 64L * 1024 * 1024
        const val MAX_PARTS = 10_000

        /** "/bucket/" + URL-encoded key, as x-oss-copy-source expects. */
        fun copySource(bucket: String, key: String) = "/$bucket/${OssEncoding.encodeKey(key)}"

        fun planCopyParts(size: Long): List<CopyPart> {
            require(size > 0)
            val mib = 1024L * 1024
            val needed = (size + MAX_PARTS - 1) / MAX_PARTS
            val partSize = maxOf(MIN_COPY_PART, (needed + mib - 1) / mib * mib)
            val out = ArrayList<CopyPart>()
            var start = 0L
            var n = 1
            while (start < size) {
                val end = minOf(size, start + partSize) - 1
                out += CopyPart(n++, start, end)
                start = end + 1
            }
            return out
        }

        fun completeXml(parts: List<Pair<Int, String>>): String = buildString {
            append("<CompleteMultipartUpload>")
            for ((n, etag) in parts.sortedBy { it.first }) {
                append("<Part><PartNumber>").append(n).append("</PartNumber><ETag>")
                append(OssXml.escape(etag)).append("</ETag></Part>")
            }
            append("</CompleteMultipartUpload>")
        }

        fun parseBucketStat(body: ByteArray): BucketStat {
            val root = OssXml.parse(body)
            return BucketStat(
                storageBytes = OssXml.text(root, "Storage")?.trim()?.toLongOrNull() ?: 0L,
                objectCount = OssXml.text(root, "ObjectCount")?.trim()?.toLongOrNull() ?: 0L,
            )
        }

        fun parseLocation(body: ByteArray): String {
            val root = OssXml.parse(body)
            val text = root.textContent?.trim().orEmpty()
            if (text.isEmpty()) throw OssException(OssErrorKind.Unknown, message = "Empty LocationConstraint")
            return OssEndpoints.normalizeRegion(text)
        }
    }
}
