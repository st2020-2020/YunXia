package app.yunxia.core.oss.internal

import app.yunxia.core.oss.OssCredentials
import app.yunxia.core.oss.OssCredentialsProvider
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import com.alibaba.sdk.android.oss.ClientException
import com.alibaba.sdk.android.oss.ServiceException
import com.alibaba.sdk.android.oss.callback.OSSCompletedCallback
import com.alibaba.sdk.android.oss.common.auth.OSSFederationToken
import com.alibaba.sdk.android.oss.common.auth.OSSStsTokenCredentialProvider
import com.alibaba.sdk.android.oss.internal.OSSAsyncTask
import com.alibaba.sdk.android.oss.model.OSSRequest
import com.alibaba.sdk.android.oss.model.OSSResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun OssCredentials.toSigning() = SigningCredentials(
    accessKeyId = accessKeyId.trim(),
    accessKeySecret = accessKeySecret.trim(),
    securityToken = securityToken?.trim()?.takeIf { it.isNotEmpty() },
)

/**
 * Credential provider for the SDK that asks [OssCredentialsProvider] on every signature. The SDK's
 * V4 signer calls [getFederationToken] directly for this type (no caching), so key rotation and
 * STS refreshes take effect on the next request.
 */
internal class LiveCredentialProvider(
    private val source: OssCredentialsProvider,
) : OSSStsTokenCredentialProvider("-", "-", "-") {
    override fun getFederationToken(): OSSFederationToken {
        val c = source.current().toSigning()
        return OSSFederationToken(c.accessKeyId, c.accessKeySecret, c.securityToken, Long.MAX_VALUE)
    }
}

/**
 * Runs a resumable multipart upload, and once more from scratch when OSS no longer knows the multipart upload
 * that is running or recorded in [checkpointDir] (NoSuchUpload): it was aborted meanwhile, e.g. by the security
 * checkup's 「清理碎片」 or a lifecycle rule. The SDK already restarts a stale record it detects while resuming;
 * this covers an upload aborted while its parts were being sent or completed, which would otherwise fail.
 */
internal suspend fun <T> restartIfUploadVanished(checkpointDir: File, attempt: suspend () -> T): T = try {
    attempt()
} catch (e: OssException) {
    if (e.code != NO_SUCH_UPLOAD) throw e
    withContext(Dispatchers.IO) {
        checkpointDir.deleteRecursively()
        checkpointDir.mkdirs()
    }
    attempt()
}

internal const val NO_SUCH_UPLOAD = "NoSuchUpload"

/** Failure delivered by an SDK callback, before mapping. */
internal class SdkFailure(val error: Exception) : Exception(error)

/**
 * Starts an SDK async call and suspends until its callback fires. Cancelling the coroutine cancels
 * the SDK task (which cancels the OkHttp call). Throws [SdkFailure] wrapping the SDK exception.
 */
internal suspend fun <Req : OSSRequest, Res : OSSResult> awaitSdk(
    start: (OSSCompletedCallback<Req, Res>) -> OSSAsyncTask<Res>,
): Res = suspendCancellableCoroutine { cont ->
    val callback = object : OSSCompletedCallback<Req, Res> {
        override fun onSuccess(request: Req, result: Res) {
            if (cont.isActive) cont.resume(result)
        }

        override fun onFailure(request: Req, clientException: ClientException?, serviceException: ServiceException?) {
            val e: Exception = serviceException ?: clientException ?: ClientException("Unknown SDK failure")
            if (cont.isActive) cont.resumeWithException(SdkFailure(e))
        }
    }
    val task = try {
        start(callback)
    } catch (e: Exception) {
        if (cont.isActive) cont.resumeWithException(SdkFailure(e))
        return@suspendCancellableCoroutine
    }
    cont.invokeOnCancellation { runCatching { task.cancel() } }
}

/** Server time carried by an SDK RequestTimeTooSkewed failure, if any. */
internal fun skewServerTime(e: Throwable): Long? {
    val se = (e as? SdkFailure)?.error as? ServiceException ?: return null
    if (se.errorCode != "RequestTimeTooSkewed") return null
    return ClockSkew.parseServerTime(se.date, se.rawMessage)
}

internal fun mapSdkFailure(e: Throwable, action: String?, hasKey: Boolean = true): OssException {
    val inner = (e as? SdkFailure)?.error ?: e
    return OssErrors.from(inner, action, hasKey)
}

internal fun cancelled(cause: Throwable? = null) = OssException(OssErrorKind.Cancelled, message = "Cancelled", cause = cause)
