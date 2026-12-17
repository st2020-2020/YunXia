package app.yunxia.core.oss.internal

import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import com.alibaba.sdk.android.oss.ClientException
import com.alibaba.sdk.android.oss.ServiceException
import com.alibaba.sdk.android.oss.exception.InconsistentException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.coroutines.cancellation.CancellationException

/** RAM action names used for [OssException.deniedAction]. */
internal object OssActions {
    const val LIST_BUCKETS = "oss:ListBuckets"
    const val GET_BUCKET_LOCATION = "oss:GetBucketLocation"
    const val GET_BUCKET_INFO = "oss:GetBucketInfo"
    const val GET_BUCKET_ACL = "oss:GetBucketAcl"
    const val GET_OBJECT_ACL = "oss:GetObjectAcl"
    const val GET_BUCKET_STAT = "oss:GetBucketStat"
    const val LIST_OBJECTS = "oss:ListObjects"
    const val GET_OBJECT = "oss:GetObject"
    const val PUT_OBJECT = "oss:PutObject"
    const val DELETE_OBJECT = "oss:DeleteObject"
    const val PUT_BUCKET_ACL = "oss:PutBucketAcl"
    const val GET_BUCKET_REFERER = "oss:GetBucketReferer"
    const val PUT_BUCKET_REFERER = "oss:PutBucketReferer"
    const val GET_BUCKET_VERSIONING = "oss:GetBucketVersioning"
    const val PUT_BUCKET_VERSIONING = "oss:PutBucketVersioning"
    const val GET_BUCKET_ENCRYPTION = "oss:GetBucketEncryption"
    const val PUT_BUCKET_ENCRYPTION = "oss:PutBucketEncryption"
    const val GET_BUCKET_LOGGING = "oss:GetBucketLogging"
    const val GET_BUCKET_LIFECYCLE = "oss:GetBucketLifecycle"
    const val PUT_BUCKET_LIFECYCLE = "oss:PutBucketLifecycle"
    const val LIST_MULTIPART_UPLOADS = "oss:ListMultipartUploads"
    const val ABORT_MULTIPART_UPLOAD = "oss:AbortMultipartUpload"
}

/** Maps OSS error codes, HTTP status and client-side failures to [OssException]. */
internal object OssErrors {
    private val ACTION = Regex("\\b(oss:[A-Za-z]+)\\b")
    private val ENDPOINT = Regex("<Endpoint>\\s*([^<\\s]+)\\s*</Endpoint>")

    fun kindFor(code: String?, httpStatus: Int?, hasKey: Boolean = true): OssErrorKind = when (code) {
        "AccessDenied" -> OssErrorKind.AccessDenied
        "InvalidAccessKeyId" -> OssErrorKind.InvalidAccessKey
        "SignatureDoesNotMatch" -> OssErrorKind.SignatureMismatch
        "SecurityTokenExpired", "InvalidSecurityToken" -> OssErrorKind.TokenExpired
        "NoSuchBucket" -> OssErrorKind.NoSuchBucket
        "NoSuchKey" -> OssErrorKind.NoSuchKey
        "FileAlreadyExists" -> OssErrorKind.ObjectAlreadyExists
        "RequestTimeTooSkewed" -> OssErrorKind.ClockSkew
        "InvalidObjectState" -> OssErrorKind.ArchiveNotRestored
        null, "" -> when {
            // HEAD responses carry no body, so only the status is known.
            httpStatus == null -> OssErrorKind.Unknown
            httpStatus >= 500 -> OssErrorKind.Server
            httpStatus == 404 -> if (hasKey) OssErrorKind.NoSuchKey else OssErrorKind.NoSuchBucket
            httpStatus == 403 -> OssErrorKind.AccessDenied
            httpStatus == 409 -> OssErrorKind.ObjectAlreadyExists
            else -> OssErrorKind.Unknown
        }
        else -> if (httpStatus != null && httpStatus >= 500) OssErrorKind.Server else OssErrorKind.Unknown
    }

    fun service(
        code: String?,
        message: String?,
        requestId: String?,
        httpStatus: Int?,
        rawBody: String?,
        action: String?,
        hasKey: Boolean = true,
        cause: Throwable? = null,
    ): OssException {
        val kind = kindFor(code, httpStatus, hasKey)
        val regionHint = endpointRegionHint(rawBody)
        val denied = if (kind == OssErrorKind.AccessDenied && regionHint == null) {
            listOfNotNull(message, rawBody).firstNotNullOfOrNull { ACTION.find(it)?.groupValues?.get(1) } ?: action
        } else {
            null
        }
        return OssException(
            kind = kind,
            code = code?.takeIf { it.isNotEmpty() } ?: httpStatus?.let { "HTTP $it" },
            message = message?.takeIf { it.isNotBlank() } ?: code ?: httpStatus?.let { "HTTP $it" },
            requestId = requestId?.takeIf { it.isNotBlank() },
            httpStatus = httpStatus,
            deniedAction = denied,
            cause = cause,
            endpointRegionHint = regionHint,
        )
    }

    fun fromService(e: ServiceException, action: String?, hasKey: Boolean = true): OssException = service(
        code = e.errorCode,
        message = e.message,
        requestId = e.requestId,
        httpStatus = e.statusCode.takeIf { it > 0 },
        rawBody = e.rawMessage,
        action = action,
        hasKey = hasKey,
        cause = e,
    )

    fun fromClient(e: ClientException): OssException {
        if (e.isCanceledException == true) return OssException(OssErrorKind.Cancelled, message = "Cancelled", cause = e)
        return fromThrowableCause(e.cause ?: e, e)
    }

    /** Any failure -> OssException. [CancellationException] must be rethrown by callers, not mapped. */
    fun from(t: Throwable, action: String?, hasKey: Boolean = true): OssException = when (t) {
        is OssException -> t
        is ServiceException -> fromService(t, action, hasKey)
        is ClientException -> fromClient(t)
        else -> fromThrowableCause(t, t)
    }

    private fun fromThrowableCause(root: Throwable, wrapper: Throwable): OssException {
        var t: Throwable? = root
        var depth = 0
        while (t != null && depth < 8) {
            when (t) {
                // CRC64 mismatch: the bytes were damaged in transit; retrying can succeed.
                is InconsistentException ->
                    return OssException(OssErrorKind.Network, code = "InconsistentCRC", message = t.message ?: "CRC64 mismatch", cause = wrapper)
                is ServiceException -> return fromService(t, null)
                is CancellationException -> return OssException(OssErrorKind.Cancelled, message = "Cancelled", cause = wrapper)
                is SocketTimeoutException -> return OssException(OssErrorKind.Timeout, message = t.message ?: "Timeout", cause = wrapper)
                is InterruptedIOException -> {
                    val kind = if (t.message?.contains("timeout", ignoreCase = true) == true) OssErrorKind.Timeout else OssErrorKind.Cancelled
                    return OssException(kind, message = t.message ?: kind.name, cause = wrapper)
                }
                is UnknownHostException, is ConnectException, is NoRouteToHostException, is SocketException, is SSLException ->
                    return OssException(OssErrorKind.Network, message = t.message ?: t.javaClass.simpleName, cause = wrapper)
                is IOException -> {
                    if (t.message?.equals("Canceled", ignoreCase = true) == true) {
                        return OssException(OssErrorKind.Cancelled, message = "Cancelled", cause = wrapper)
                    }
                    return OssException(OssErrorKind.Network, message = t.message ?: t.javaClass.simpleName, cause = wrapper)
                }
            }
            t = t.cause
            depth++
        }
        return OssException(OssErrorKind.Unknown, message = wrapper.message ?: wrapper.javaClass.simpleName, cause = wrapper)
    }

    /** Region hinted by an error body's <Endpoint> (e.g. "oss-cn-beijing.aliyuncs.com" -> "cn-beijing"). */
    fun endpointRegionHint(rawBody: String?): String? {
        val endpoint = rawBody?.let { ENDPOINT.find(it)?.groupValues?.get(1) } ?: return null
        val host = endpoint.substringAfter("://").substringBefore('/')
        val label = host.split('.').firstOrNull { it.startsWith("oss-") } ?: return null
        if (label == "oss-accelerate" || label == "oss-accelerate-overseas") return null
        return OssEndpoints.normalizeRegion(label)
    }
}
