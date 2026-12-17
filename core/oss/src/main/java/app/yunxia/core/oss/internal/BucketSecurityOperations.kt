package app.yunxia.core.oss.internal

import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.EndpointMode
import app.yunxia.core.oss.IncompleteUploads
import app.yunxia.core.oss.LifecycleSummary
import app.yunxia.core.oss.RefererConfig
import app.yunxia.core.oss.VersioningStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.security.MessageDigest
import java.util.Base64

/**
 * Bucket sub-resource calls for the security checkup (?acl, ?referer, ?versioning, ?encryption,
 * ?logging, ?lifecycle, ?uploads), on the V4-signed [OssHttpClient]. Each call passes its RAM action
 * so AccessDenied errors name the missing permission. Responses are parsed by [BucketSecurityXml].
 */
internal class BucketSecurityOperations(
    private val http: OssHttpClient,
) {
    private fun request(
        bucket: BucketRef,
        method: String,
        query: List<Pair<String, String?>>,
        key: String? = null,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
    // Bucket configuration APIs are management operations, which the transfer-acceleration endpoint
    // does not serve; always use the bucket's regional endpoint for them.
    ) = bucketHttpRequest(bucket, EndpointMode.Public, method, key, query, headers, body, contentType)

    private suspend fun get(bucket: BucketRef, subResource: String, action: String): ByteArray =
        http.execute(request(bucket, "GET", listOf(subResource to null)), action).body

    /** GET that yields null when OSS answers 404 with [missingCode] (the configuration does not exist). */
    private suspend fun getOrNull(bucket: BucketRef, subResource: String, action: String, missingCode: String): ByteArray? {
        val req = request(bucket, "GET", listOf(subResource to null))
        val resp = http.executeRaw(req)
        if (resp.isSuccessful) return resp.body
        if (resp.status == 404 && OssXml.parseError(resp.body)?.code == missingCode) return null
        throw http.toException(req, resp, action)
    }

    private suspend fun putXml(
        bucket: BucketRef,
        subResource: String,
        xml: String,
        action: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val body = xml.toByteArray(Charsets.UTF_8)
        val headers = LinkedHashMap(extraHeaders)
        headers[CONTENT_MD5] = contentMd5(body)
        http.execute(
            request(bucket, "PUT", listOf(subResource to null), headers = headers, body = body, contentType = XML),
            action,
        )
    }

    // ------------------------------------------------------------------ ACL / referer

    suspend fun putBucketAcl(bucket: BucketRef, acl: Acl) {
        val value = aclHeader(acl)
        http.execute(request(bucket, "PUT", listOf("acl" to null), headers = mapOf(ACL_HEADER to value)), OssActions.PUT_BUCKET_ACL)
    }

    suspend fun getReferer(bucket: BucketRef): RefererConfig =
        BucketSecurityXml.parseReferer(get(bucket, "referer", OssActions.GET_BUCKET_REFERER))

    suspend fun putReferer(bucket: BucketRef, config: RefererConfig) =
        putXml(bucket, "referer", BucketSecurityXml.refererXml(config), OssActions.PUT_BUCKET_REFERER)

    // ------------------------------------------------------------------ versioning / encryption / logging

    suspend fun getVersioning(bucket: BucketRef): VersioningStatus =
        BucketSecurityXml.parseVersioning(get(bucket, "versioning", OssActions.GET_BUCKET_VERSIONING))

    suspend fun enableVersioning(bucket: BucketRef) =
        putXml(bucket, "versioning", BucketSecurityXml.VERSIONING_ENABLED_XML, OssActions.PUT_BUCKET_VERSIONING)

    suspend fun getEncryption(bucket: BucketRef): String? =
        getOrNull(bucket, "encryption", OssActions.GET_BUCKET_ENCRYPTION, NO_ENCRYPTION_RULE)
            ?.let { BucketSecurityXml.parseEncryption(it) }

    suspend fun enableEncryption(bucket: BucketRef) =
        putXml(bucket, "encryption", BucketSecurityXml.ENCRYPTION_AES256_XML, OssActions.PUT_BUCKET_ENCRYPTION)

    suspend fun isLoggingEnabled(bucket: BucketRef): Boolean =
        BucketSecurityXml.parseLoggingEnabled(get(bucket, "logging", OssActions.GET_BUCKET_LOGGING))

    // ------------------------------------------------------------------ lifecycle

    /** Raw lifecycle document, or null when the bucket has none. */
    suspend fun getLifecycleXml(bucket: BucketRef): String? =
        getOrNull(bucket, "lifecycle", OssActions.GET_BUCKET_LIFECYCLE, NO_LIFECYCLE)?.toString(Charsets.UTF_8)

    suspend fun getLifecycle(bucket: BucketRef): LifecycleSummary =
        BucketSecurityXml.lifecycleSummary(getLifecycleXml(bucket))

    suspend fun addAbortIncompleteUploadsRule(bucket: BucketRef, days: Int) {
        require(days >= 1) { "days must be at least 1, was $days" }
        val updated = BucketSecurityXml.withAbortRule(getLifecycleXml(bucket), days) ?: return
        // Allow the new whole-bucket rule to overlap prefixed rules that also abort uploads.
        putXml(bucket, "lifecycle", updated, OssActions.PUT_BUCKET_LIFECYCLE, mapOf(ALLOW_OVERLAP to "true"))
    }

    // ------------------------------------------------------------------ multipart uploads

    suspend fun listMultipartUploads(
        bucket: BucketRef,
        keyMarker: String?,
        uploadIdMarker: String?,
        maxUploads: Int,
    ): MultipartUploadsPage {
        val query = ArrayList<Pair<String, String?>>()
        query += "uploads" to null
        query += "encoding-type" to "url"
        query += "max-uploads" to maxUploads.coerceIn(1, MAX_UPLOADS_PER_PAGE).toString()
        if (!keyMarker.isNullOrEmpty()) {
            query += "key-marker" to keyMarker
            if (!uploadIdMarker.isNullOrEmpty()) query += "upload-id-marker" to uploadIdMarker
        }
        val resp = http.execute(request(bucket, "GET", query), OssActions.LIST_MULTIPART_UPLOADS)
        return BucketSecurityXml.parseMultipartUploads(resp.body)
    }

    suspend fun countIncompleteUploads(bucket: BucketRef, scanLimit: Int): IncompleteUploads {
        val limit = scanLimit.coerceAtLeast(1)
        var count = 0
        var oldest: Long? = null
        var truncated = false
        var keyMarker: String? = null
        var idMarker: String? = null
        while (true) {
            val page = listMultipartUploads(bucket, keyMarker, idMarker, limit - count)
            for (u in page.uploads) {
                if (count == limit) {
                    truncated = true
                    break
                }
                count++
                u.initiatedMillis?.let { t -> oldest = oldest?.let { minOf(it, t) } ?: t }
            }
            if (truncated || !page.truncated) break
            if (count >= limit || !advanced(page, keyMarker, idMarker)) {
                // More uploads exist than we may (or can) scan.
                truncated = true
                break
            }
            keyMarker = page.nextKeyMarker
            idMarker = page.nextUploadIdMarker
        }
        return IncompleteUploads(count = count, truncated = truncated, oldestInitiatedMillis = oldest, scanLimit = limit)
    }

    /**
     * Aborts every incomplete upload, page by page (markers stay valid because they are lexical).
     * Uploads that vanished in the meantime (NoSuchUpload) are skipped and not counted.
     */
    suspend fun abortIncompleteUploads(bucket: BucketRef): Int {
        var aborted = 0
        var keyMarker: String? = null
        var idMarker: String? = null
        while (true) {
            val page = listMultipartUploads(bucket, keyMarker, idMarker, MAX_UPLOADS_PER_PAGE)
            aborted += coroutineScope {
                val gate = Semaphore(ABORT_PARALLELISM)
                page.uploads.map { u -> async { gate.withPermit { abort(bucket, u) } } }.awaitAll().count { it }
            }
            if (!page.truncated || !advanced(page, keyMarker, idMarker)) break
            keyMarker = page.nextKeyMarker
            idMarker = page.nextUploadIdMarker
        }
        return aborted
    }

    /** True when aborted, false when OSS no longer knows the upload. */
    private suspend fun abort(bucket: BucketRef, upload: MultipartUpload): Boolean {
        val req = request(bucket, "DELETE", listOf("uploadId" to upload.uploadId), key = upload.key)
        val resp = http.executeRaw(req)
        if (resp.isSuccessful) return true
        if (resp.status == 404) return false // NoSuchUpload: already completed or aborted
        throw http.toException(req, resp, OssActions.ABORT_MULTIPART_UPLOAD)
    }

    /** Guards against a server that reports truncation without moving the markers. */
    private fun advanced(page: MultipartUploadsPage, keyMarker: String?, idMarker: String?): Boolean =
        page.nextKeyMarker != null && (page.nextKeyMarker != keyMarker || page.nextUploadIdMarker != idMarker)

    companion object {
        const val ACL_HEADER = "x-oss-acl"
        const val CONTENT_MD5 = "Content-MD5"
        const val ALLOW_OVERLAP = "x-oss-allow-same-action-overlap"
        const val XML = "application/xml"
        const val NO_LIFECYCLE = "NoSuchLifecycle"
        const val NO_ENCRYPTION_RULE = "NoSuchServerSideEncryptionRule"
        const val MAX_UPLOADS_PER_PAGE = 1000
        const val ABORT_PARALLELISM = 4

        fun aclHeader(acl: Acl): String = when (acl) {
            Acl.Private -> "private"
            Acl.PublicRead -> "public-read"
            Acl.PublicReadWrite -> "public-read-write"
            else -> throw IllegalArgumentException("PutBucketAcl accepts Private, PublicRead or PublicReadWrite, not $acl")
        }

        fun contentMd5(body: ByteArray): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(body))
    }
}
