package app.yunxia.core.oss.internal

import app.yunxia.core.oss.CallerIdentity
import app.yunxia.core.oss.IdentityType
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Aliyun RPC-style signature (Signature V1, HMAC-SHA1), as described in
 * https://help.aliyun.com/zh/sdk/product-overview/rpc-mechanism . Pure functions.
 */
internal object AliyunRpcSigner {
    const val SIGNATURE_METHOD = "HMAC-SHA1"
    const val SIGNATURE_VERSION = "1.0"

    /** RFC 3986: everything but A-Z a-z 0-9 - _ . ~ is escaped; space is %20, '*' is %2A. */
    fun percentEncode(value: String): String = OssEncoding.uriEncode(value)

    /** "yyyy-MM-ddTHH:mm:ssZ" in UTC. */
    fun formatTimestamp(millis: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(millis))

    /** Parameters sorted by encoded name and joined as name=value with '&'. */
    fun canonicalQuery(params: Map<String, String>): String =
        params.entries.map { percentEncode(it.key) to percentEncode(it.value) }
            .sortedBy { it.first }
            .joinToString("&") { (k, v) -> "$k=$v" }

    fun stringToSign(method: String, params: Map<String, String>): String =
        "${method.uppercase(Locale.US)}&${percentEncode("/")}&${percentEncode(canonicalQuery(params))}"

    fun signature(secret: String, stringToSign: String): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec("$secret&".toByteArray(Charsets.UTF_8), "HmacSHA1"))
        return Base64.getEncoder().encodeToString(mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8)))
    }

    /** [params] plus the common signing parameters and Signature, ready to put in a URL. */
    fun signedParams(
        method: String,
        params: Map<String, String>,
        credentials: SigningCredentials,
        nowMillis: Long,
        nonce: String,
    ): Map<String, String> {
        val all = LinkedHashMap(params)
        all["AccessKeyId"] = credentials.accessKeyId
        all["SignatureMethod"] = SIGNATURE_METHOD
        all["SignatureVersion"] = SIGNATURE_VERSION
        all["SignatureNonce"] = nonce
        all["Timestamp"] = formatTimestamp(nowMillis)
        if (!credentials.securityToken.isNullOrEmpty()) all["SecurityToken"] = credentials.securityToken
        all["Signature"] = signature(credentials.accessKeySecret, stringToSign(method, all))
        return all
    }
}

/** STS GetCallerIdentity over HTTPS, signed with [AliyunRpcSigner]. Needs no RAM permission. */
internal class StsClient(
    private val okHttp: OkHttpClient,
    private val credentials: () -> SigningCredentials,
    private val clock: ClockSkew,
    private val maxRetries: Int,
    private val userAgent: String,
    private val endpoint: String = "https://sts.aliyuncs.com/",
    private val nonce: () -> String = { UUID.randomUUID().toString() },
) {
    suspend fun getCallerIdentity(): CallerIdentity {
        var attempt = 0
        var skewFixed = false
        while (true) {
            val resp = try {
                okHttp.awaitBuffered(buildRequest(GET_CALLER_IDENTITY))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                val mapped = OssErrors.from(e, null)
                if ((mapped.kind == OssErrorKind.Network || mapped.kind == OssErrorKind.Timeout) && attempt < maxRetries) {
                    delay(200L shl attempt++)
                    continue
                }
                throw mapped
            }
            if (resp.isSuccessful) return parseCallerIdentity(resp.bodyString)
            val error = parseError(resp.status, resp.bodyString, resp.header("x-acs-request-id"))
            if (error.kind == OssErrorKind.ClockSkew && !skewFixed) {
                val server = resp.header("Date")?.let { ClockSkew.parseRfc822(it) }
                if (server != null) {
                    clock.updateFromServerTime(server)
                    skewFixed = true
                    continue
                }
            }
            if (error.kind == OssErrorKind.Server && attempt < maxRetries) {
                delay(200L shl attempt++)
                continue
            }
            throw error
        }
    }

    /** Signed GET for [params]; a fresh nonce and timestamp each call. Exposed for tests. */
    fun buildRequest(params: Map<String, String>): Request {
        val signed = AliyunRpcSigner.signedParams("GET", params, credentials(), clock.now(), nonce())
        val query = signed.entries.joinToString("&") { (k, v) ->
            AliyunRpcSigner.percentEncode(k) + "=" + AliyunRpcSigner.percentEncode(v)
        }
        return Request.Builder()
            .url("$endpoint?$query")
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .get()
            .build()
    }

    companion object {
        val GET_CALLER_IDENTITY = mapOf(
            "Action" to "GetCallerIdentity",
            "Version" to "2015-04-01",
            "Format" to "JSON",
        )

        fun parseCallerIdentity(body: String): CallerIdentity {
            val json = try {
                MiniJson.parseObject(body)
            } catch (e: IllegalArgumentException) {
                throw OssException(OssErrorKind.Unknown, message = "Unreadable GetCallerIdentity response", cause = e)
            }
            val accountId = (json["AccountId"] as? String)?.takeIf { it.isNotBlank() }
                ?: throw OssException(
                    OssErrorKind.Unknown,
                    message = "GetCallerIdentity returned no AccountId",
                    requestId = json["RequestId"] as? String,
                )
            return CallerIdentity(
                type = identityType(json["IdentityType"] as? String),
                accountId = accountId,
                arn = (json["Arn"] as? String)?.takeIf { it.isNotBlank() },
            )
        }

        fun identityType(value: String?): IdentityType = when (value) {
            "Account" -> IdentityType.RootAccount
            "RAMUser" -> IdentityType.RamUser
            "AssumedRoleUser" -> IdentityType.AssumedRole
            else -> IdentityType.Unknown
        }

        /** Maps an STS error response (JSON with Code / Message / RequestId) to [OssException]. */
        fun parseError(status: Int, body: String, requestIdHeader: String?): OssException {
            val json = runCatching { MiniJson.parseObject(body) }.getOrNull()
            val code = (json?.get("Code") as? String)?.takeIf { it.isNotBlank() }
            val message = (json?.get("Message") as? String)?.takeIf { it.isNotBlank() }
            val kind = kindFor(code, status)
            return OssException(
                kind = kind,
                code = code ?: "HTTP $status",
                message = message ?: code ?: "HTTP $status",
                requestId = (json?.get("RequestId") as? String)?.takeIf { it.isNotBlank() } ?: requestIdHeader,
                httpStatus = status,
                deniedAction = if (kind == OssErrorKind.AccessDenied) ACTION else null,
            )
        }

        private const val ACTION = "sts:GetCallerIdentity"

        fun kindFor(code: String?, status: Int): OssErrorKind = when {
            code == null -> when {
                status >= 500 -> OssErrorKind.Server
                status == 403 -> OssErrorKind.AccessDenied
                else -> OssErrorKind.Unknown
            }
            code.startsWith("InvalidAccessKeyId") -> OssErrorKind.InvalidAccessKey
            code == "SignatureDoesNotMatch" || code == "IncompleteSignature" -> OssErrorKind.SignatureMismatch
            code.startsWith("InvalidSecurityToken") || code.startsWith("SecurityToken") -> OssErrorKind.TokenExpired
            code.startsWith("InvalidTimeStamp") || code.startsWith("IllegalTimestamp") -> OssErrorKind.ClockSkew
            code.startsWith("Forbidden") || code == "NoPermission" || code == "AccessDenied" -> OssErrorKind.AccessDenied
            code.startsWith("Throttling") || code == "ServiceUnavailable" || code == "InternalError" ||
                status >= 500 -> OssErrorKind.Server
            else -> OssErrorKind.Unknown
        }
    }
}
