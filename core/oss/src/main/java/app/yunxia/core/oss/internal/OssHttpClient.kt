package app.yunxia.core.oss.internal

import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class OssHttpRequest(
    val method: String,
    /** Bucket used in the canonical URI; null for service-level calls. */
    val bucket: String?,
    val key: String?,
    /** Signing region (bucket region, not the accelerate endpoint). */
    val region: String,
    val host: String,
    val query: List<Pair<String, String?>> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val contentType: String? = null,
)

internal class OssHttpResponse(
    val status: Int,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    val isSuccessful: Boolean get() = status in 200..299 && status != 203
    val bodyString: String get() = body.toString(Charsets.UTF_8)
}

/**
 * Small V4-signed REST client for the operations the SDK does not cover (GetBucketStat,
 * GetBucketLocation, CopyObject with x-oss-forbid-overwrite, UploadPartCopy). Responses are fully
 * buffered, so use it only for small XML bodies.
 */
internal class OssHttpClient(
    private val okHttp: OkHttpClient,
    private val credentials: () -> SigningCredentials,
    private val clock: ClockSkew,
    private val maxRetries: Int,
    private val userAgent: String,
) {
    /** Executes and throws [OssException] on non-2xx. */
    suspend fun execute(req: OssHttpRequest, action: String?): OssHttpResponse {
        val resp = executeRaw(req)
        if (!resp.isSuccessful) throw toException(req, resp, action)
        return resp
    }

    /**
     * Executes with retries (network/timeout/5xx up to maxRetries, RequestTimeTooSkewed once after
     * correcting the clock) and returns the final response whatever its status.
     */
    suspend fun executeRaw(req: OssHttpRequest): OssHttpResponse {
        var attempt = 0
        var skewFixed = false
        while (true) {
            val resp = try {
                send(req)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                val mapped = OssErrors.from(e, null)
                if ((mapped.kind == OssErrorKind.Network || mapped.kind == OssErrorKind.Timeout) && attempt < maxRetries) {
                    delay(backoff(attempt++))
                    continue
                }
                throw mapped
            }
            if (!resp.isSuccessful) {
                val err = OssXml.parseError(resp.body)
                if (err?.code == "RequestTimeTooSkewed" && !skewFixed) {
                    val server = ClockSkew.parseServerTime(resp.header("Date"), resp.bodyString)
                    if (server != null) {
                        clock.updateFromServerTime(server)
                        skewFixed = true
                        continue
                    }
                }
                if (resp.status >= 500 && attempt < maxRetries) {
                    delay(backoff(attempt++))
                    continue
                }
            }
            return resp
        }
    }

    fun toException(req: OssHttpRequest, resp: OssHttpResponse, action: String?): OssException {
        val err = OssXml.parseError(resp.body)
        return OssErrors.service(
            code = err?.code,
            message = err?.message,
            requestId = err?.requestId ?: resp.header("x-oss-request-id"),
            httpStatus = resp.status,
            rawBody = resp.bodyString.takeIf { resp.body.isNotEmpty() },
            action = action,
            hasKey = !req.key.isNullOrEmpty(),
        )
    }

    private fun backoff(attempt: Int): Long = 200L shl attempt.coerceAtMost(5)

    /** Builds the signed OkHttp request; exposed for tests. */
    fun buildRequest(req: OssHttpRequest): Request {
        val headers = LinkedHashMap<String, String>()
        req.headers.forEach { (k, v) -> headers[k] = v }
        if (req.body != null || req.method == "PUT" || req.method == "POST") {
            headers["Content-Type"] = req.contentType ?: "application/octet-stream"
        }
        OssV4Signer.signHeaders(
            method = req.method,
            bucket = req.bucket,
            key = req.key,
            region = OssEndpoints.normalizeRegion(req.region),
            query = req.query,
            headers = headers,
            credentials = credentials(),
            nowMillis = clock.now(),
        )
        val path = if (req.bucket != null && !req.key.isNullOrEmpty()) "/" + OssEncoding.encodeKey(req.key) else "/"
        val url = buildString {
            append("https://").append(req.host).append(path)
            if (req.query.isNotEmpty()) append('?').append(OssEndpoints.queryString(req.query))
        }
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        builder.header("User-Agent", userAgent)
        val body = when {
            req.body != null -> req.body.toRequestBody(headers["Content-Type"]?.toMediaTypeOrNull())
            req.method == "PUT" || req.method == "POST" -> ByteArray(0).toRequestBody(headers["Content-Type"]?.toMediaTypeOrNull())
            else -> null
        }
        builder.method(req.method, body)
        return builder.build()
    }

    private suspend fun send(req: OssHttpRequest): OssHttpResponse = okHttp.awaitBuffered(buildRequest(req))
}

/**
 * Executes [request] asynchronously and buffers the whole response. Cancelling the coroutine cancels
 * the call. Network failures surface as [IOException].
 */
internal suspend fun OkHttpClient.awaitBuffered(request: Request): OssHttpResponse {
    val call = newCall(request)
    return suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { r ->
                        val map = LinkedHashMap<String, String>()
                        for (i in 0 until r.headers.size) map[r.headers.name(i)] = r.headers.value(i)
                        OssHttpResponse(r.code, map, r.body.bytes())
                    }
                } catch (e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                    return
                }
                if (cont.isActive) cont.resume(result)
            }
        })
    }
}
