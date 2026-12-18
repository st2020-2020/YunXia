package app.yunxia.core.data.internal.error

import app.yunxia.core.crypto.CryptoException
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.UiError
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.coroutines.cancellation.CancellationException

/** What the failing call was doing; used to build the AccessDenied policy and nicer copy. */
internal data class ErrorContext(
    val bucket: String? = null,
    /** Object key or folder prefix the call touched. */
    val path: String? = null,
    /** RAM action the call needs, used when OSS does not say which action was denied. */
    val action: String? = null,
)

/** The single place that turns exceptions into user-facing [UiError]s (Simplified Chinese copy). */
internal object ErrorMapper {

    fun map(t: Throwable, ctx: ErrorContext = ErrorContext()): UiError = when (t) {
        is AppException -> t.error
        is CryptoException -> VaultErrors.fromCrypto(t)
        is OssException -> fromOss(t, ctx)
        is SocketTimeoutException, is InterruptedIOException -> timeout(null)
        is FileNotFoundException -> UiError(
            kind = ErrorKind.NotFound,
            title = "找不到本地文件",
            message = "文件可能已被删除，或云匣已失去读取它的权限。请重新选择文件。",
        )
        is UnknownHostException, is ConnectException, is NoRouteToHostException, is SocketException,
        is SSLException -> network(null)
        is SecurityException -> UiError(
            kind = ErrorKind.AccessDenied,
            title = "没有访问本地文件的权限",
            message = "系统拒绝了云匣读写这个文件。请重新选择文件，或在系统设置中允许存储权限后重试。",
            retryable = true,
        )
        // Decrypting streams may surface an authentication failure wrapped in an IOException.
        is IOException -> (t.cause as? CryptoException)?.let { VaultErrors.fromCrypto(it) } ?: UiError(
            kind = ErrorKind.Unknown,
            title = "读写文件失败",
            message = "${t.message ?: "本地读写出错"}。请检查手机剩余空间后重试。",
            retryable = true,
        )
        is CancellationException -> cancelled()
        else -> UiError(
            kind = ErrorKind.Unknown,
            title = "操作失败",
            message = "出现了意外错误（${t.message ?: t::class.java.simpleName}）。请重试；如果反复出现，请检查账号设置。",
            retryable = true,
        )
    }

    fun fromOss(e: OssException, ctx: ErrorContext = ErrorContext()): UiError {
        val base = when (e.kind) {
            OssErrorKind.Network -> network(e)
            OssErrorKind.Timeout -> timeout(e)
            OssErrorKind.AccessDenied -> accessDenied(e, ctx)
            OssErrorKind.InvalidAccessKey -> UiError(
                kind = ErrorKind.InvalidCredentials,
                title = "AccessKey 无效",
                message = "OSS 不认识这个 AccessKey ID，可能填错了，或已在 RAM 控制台被禁用、删除。请核对后重新输入。",
            )
            OssErrorKind.SignatureMismatch -> UiError(
                kind = ErrorKind.InvalidCredentials,
                title = "AccessKey Secret 不正确",
                message = "签名校验没有通过，通常是 AccessKey Secret 填错或多了空格。请重新粘贴 Secret。",
            )
            OssErrorKind.TokenExpired -> UiError(
                kind = ErrorKind.CredentialsExpired,
                title = "临时凭证已过期",
                message = "STS 临时凭证已失效。请到「账号管理」里粘贴新的 AccessKey ID、Secret 和 Security Token。",
            )
            OssErrorKind.NoSuchBucket -> UiError(
                kind = ErrorKind.NotFound,
                title = "Bucket 不存在",
                message = "${ctx.bucket?.let { "「$it」" } ?: "这个 Bucket "}可能已被删除，或名称、地域填写有误。请刷新列表或检查账号里填写的 Bucket。",
            )
            OssErrorKind.NoSuchKey -> UiError(
                kind = ErrorKind.NotFound,
                title = "文件不存在",
                message = "文件可能已被删除或移动。请刷新文件夹后再试。",
            )
            OssErrorKind.ObjectAlreadyExists -> UiError(
                kind = ErrorKind.AlreadyExists,
                title = "同名文件已存在",
                message = "目标位置已经有同名文件，为避免覆盖已停止。请换一个名称后重试。",
            )
            OssErrorKind.ClockSkew -> UiError(
                kind = ErrorKind.ClockSkew,
                title = "手机时间不准确",
                message = "本机时间与 OSS 服务器相差太多，请求被拒绝。已自动校准时间，请重试。",
                retryable = true,
            )
            OssErrorKind.ArchiveNotRestored -> UiError(
                kind = ErrorKind.ArchiveNotRestored,
                title = "文件需要先解冻",
                message = "这是归档存储的文件，不能直接读取。请先在 OSS 控制台解冻，解冻完成后再下载或预览。",
            )
            OssErrorKind.Cancelled -> cancelled()
            OssErrorKind.Server -> UiError(
                kind = ErrorKind.Server,
                title = "OSS 服务暂时不可用",
                message = "服务器返回了错误${e.httpStatus?.let { "（HTTP $it）" } ?: ""}，通常是暂时的。请稍后重试。",
                retryable = true,
            )
            OssErrorKind.Unknown -> UiError(
                kind = ErrorKind.Unknown,
                title = "操作失败",
                message = "OSS 返回了无法识别的错误${e.message?.let { "：$it" } ?: ""}。请重试；如果反复出现，请检查账号和 Bucket 设置。",
                retryable = true,
            )
        }
        return base.copy(
            code = e.code ?: base.code,
            requestId = e.requestId,
            retryable = base.retryable || e.retryable,
        )
    }

    /** OSS error code (e.g. from DeleteMultipleObjects) → kind. */
    fun kindFromCode(code: String?): OssErrorKind = when (code) {
        "AccessDenied" -> OssErrorKind.AccessDenied
        "InvalidAccessKeyId" -> OssErrorKind.InvalidAccessKey
        "SignatureDoesNotMatch" -> OssErrorKind.SignatureMismatch
        "SecurityTokenExpired", "InvalidSecurityToken" -> OssErrorKind.TokenExpired
        "NoSuchBucket" -> OssErrorKind.NoSuchBucket
        "NoSuchKey" -> OssErrorKind.NoSuchKey
        "FileAlreadyExists" -> OssErrorKind.ObjectAlreadyExists
        "RequestTimeTooSkewed" -> OssErrorKind.ClockSkew
        "InvalidObjectState" -> OssErrorKind.ArchiveNotRestored
        else -> OssErrorKind.Unknown
    }

    private fun network(e: OssException?) = UiError(
        kind = ErrorKind.Network,
        title = "网络连接失败",
        message = "无法连接到 OSS，请检查网络后重试。",
        retryable = true,
    )

    private fun timeout(e: OssException?) = UiError(
        kind = ErrorKind.Network,
        title = "请求超时",
        message = "OSS 长时间没有响应，可能是网络较慢或不稳定。请稍后重试。",
        retryable = true,
    )

    private fun cancelled() = UiError(
        kind = ErrorKind.Cancelled,
        title = "已取消",
        message = "操作已取消。",
        retryable = true,
    )

    private fun accessDenied(e: OssException, ctx: ErrorContext): UiError {
        val regionHint = e.endpointRegionHint?.takeIf { it.isNotBlank() }
        if (regionHint != null) {
            val bucket = ctx.bucket?.let { "「$it」" } ?: "该 Bucket "
            return UiError(
                kind = ErrorKind.Unknown,
                title = "Bucket 所在地域不匹配",
                message = "Bucket ${bucket}实际位于 $regionHint，与当前选择的地域不一致。请将「Bucket 所在地域」改为「自动检测」或对应地域后重试。",
                retryable = false,
            )
        }
        val action = e.deniedAction?.takeIf { it.isNotBlank() } ?: ctx.action ?: "oss:GetObject"
        val title = when {
            action.contains("ListBuckets") -> "没有列出 Bucket 的权限"
            action.startsWith("oss:PutBucket") -> "没有修改 Bucket 设置的权限"
            action.contains("ListMultipartUploads") -> "没有查看上传碎片的权限"
            action.contains("AbortMultipartUpload") -> "没有清理上传碎片的权限"
            action.startsWith("oss:GetBucket") && action !in BUCKET_INFO_READS -> "没有读取 Bucket 配置的权限"
            action.contains("Delete") -> "没有删除这些文件的权限"
            WRITE_HINTS.any { action.contains(it) } -> "没有写入这个目录的权限"
            action.contains("ListObjects") -> "没有查看这个目录的权限"
            action.contains("Bucket") -> "没有读取 Bucket 信息的权限"
            else -> "没有读取这个文件的权限"
        }
        val listBucketsHint = if (action.contains("ListBuckets")) {
            " 也可以在添加账号时选择「指定空间」，填写有权访问的空间名称，无需授予此权限。"
        } else ""
        return UiError(
            kind = ErrorKind.AccessDenied,
            title = title,
            message = "当前 AccessKey 所属的 RAM 账号缺少 $action 权限。请在 RAM 控制台为它添加下面的权限策略，然后重试。$listBucketsHint",
            retryable = false,
            suggestedPolicy = suggestedPolicy(action, ctx.bucket, ctx.path),
        )
    }

    private val WRITE_HINTS = listOf("Put", "Post", "Copy", "Multipart", "Append", "Upload", "Restore")

    /** Bucket reads that the browser uses for everyday display (keep the generic "Bucket 信息" title). */
    private val BUCKET_INFO_READS = setOf(
        "oss:GetBucketAcl", "oss:GetBucketStat", "oss:GetBucketInfo", "oss:GetBucketLocation",
    )

    /**
     * Bucket-level actions need the bucket resource itself; object actions get bucket/prefix*.
     * Every Get/PutBucket* configuration action (ACL, Referer, Lifecycle, Versioning, Encryption, Logging…)
     * is bucket-level too.
     */
    private val BUCKET_LEVEL = setOf(
        "oss:ListObjects", "oss:ListObjectVersions", "oss:ListMultipartUploads",
    )

    private fun isBucketLevel(action: String) =
        action in BUCKET_LEVEL || action.startsWith("oss:GetBucket") || action.startsWith("oss:PutBucket")

    fun suggestedPolicy(action: String, bucket: String?, path: String?): String {
        val resource = when {
            !action.startsWith("oss:") -> "*"
            action == "oss:ListBuckets" || bucket.isNullOrBlank() -> "acs:oss:*:*:*"
            isBucketLevel(action) -> "acs:oss:*:*:$bucket"
            else -> "acs:oss:*:*:$bucket/${folderOf(path)}*"
        }
        return """
            |{
            |  "Version": "1",
            |  "Statement": [
            |    {
            |      "Effect": "Allow",
            |      "Action": [
            |        "${jsonEscape(action)}"
            |      ],
            |      "Resource": [
            |        "${jsonEscape(resource)}"
            |      ]
            |    }
            |  ]
            |}
        """.trimMargin()
    }

    /** "a/b/c.txt" → "a/b/", "a/b/" → "a/b/", null/"" → "". */
    private fun folderOf(path: String?): String = when {
        path.isNullOrEmpty() -> ""
        path.endsWith("/") -> path
        path.contains('/') -> path.substringBeforeLast('/') + "/"
        else -> ""
    }

    private fun jsonEscape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}

/** User-facing errors of encrypted vaults (0.7). */
internal object VaultErrors {
    fun locked() = UiError(
        kind = ErrorKind.VaultLocked,
        title = "保险箱已锁定",
        message = "请先解锁保险箱，然后再试一次。",
        retryable = true,
    )

    /** Background transfer of a vault whose keys are not remembered on this device. */
    fun lockedForTransfer() = UiError(
        kind = ErrorKind.VaultLocked,
        title = "保险箱已锁定",
        message = "这个保险箱没有在本机记住密码，锁定后不能在后台加密或解密。请解锁保险箱后点重试。",
        retryable = true,
    )

    fun forgotten() = UiError(
        kind = ErrorKind.VaultLocked,
        title = "保险箱已从本机移除",
        message = "这个任务所属的保险箱已经不在本机的列表里。请重新打开保险箱后再操作。",
    )

    fun wrongPassword() = UiError(
        kind = ErrorKind.WrongPassword,
        title = "密码错误",
        message = "这个密码打不开保险箱。请检查大小写、空格和全角字符后重试。",
    )

    /** openExisting: the password, salt or name settings don't match the files. */
    fun wrongPasswordOrSalt() = UiError(
        kind = ErrorKind.WrongPassword,
        title = "密码或盐不正确",
        message = "用这组密码、盐和文件名设置解不开文件夹里的文件。请核对恢复卡上的内容（包括文件名加密方式）后重试。",
    )

    /** The marker has no password check (云匣 always writes one): its name settings can't be trusted. */
    fun incompleteMarker() = notSupported(
        "保险箱标记文件不完整",
        "这个保险箱的标记文件（.yunxia-vault）缺少密码校验信息，可能不是云匣写入的，或被人改动过，无法确认它的文件名加密设置。" +
            "请在文件夹的「更多」菜单中选择「作为加密文件夹打开」，按恢复卡重新填写密码、盐和文件名设置；云匣会写入完整的标记文件。",
    )

    fun tampered() = UiError(
        kind = ErrorKind.Tampered,
        title = "文件已损坏或被篡改",
        message = "解密时校验没有通过：云端的密文和加密时不一样。为了安全，云匣没有输出其中任何内容。" +
            "如果这个 Bucket 开启了版本控制，可以在 OSS 控制台从历史版本恢复。",
    )

    fun notSupported(title: String, message: String) =
        UiError(kind = ErrorKind.NotSupported, title = title, message = message)

    fun crossBoundary() = notSupported(
        "暂不支持移入或移出保险箱",
        "保险箱里的文件是加密保存的，在云端直接移动或复制不会加密或解密它们。请先下载，再上传到目标位置。",
    )

    fun noShareLink() = notSupported(
        "加密文件不能生成分享链接",
        "保险箱里的文件在云端只有密文，别人打开链接只能拿到无法查看的乱码。如需分享，请先下载解密后再发送。",
    )

    fun fromCrypto(e: CryptoException): UiError = when (e.kind) {
        CryptoException.Kind.AuthenticationFailed, CryptoException.Kind.Truncated -> tampered()
        CryptoException.Kind.BadHeader -> UiError(
            kind = ErrorKind.Tampered,
            title = "无法解密这个文件",
            message = "它不是云匣或 rclone 加密的文件（文件头不对），可能是用其他工具直接放进保险箱的，或已损坏。" +
                "可以下载原始数据自行检查，或从历史版本恢复。",
        )
        CryptoException.Kind.BadName -> UiError(
            kind = ErrorKind.NotSupported,
            title = "文件名无法加密",
            message = "这个名称不能用于保险箱（可能太长）。请换一个短一些的名称。",
        )
    }
}

/** Runs [block], turning any failure (except coroutine cancellation) into [AppException]. */
internal suspend inline fun <T> mapErrors(ctx: ErrorContext, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: AppException) {
    throw e
} catch (t: Throwable) {
    throw AppException(ErrorMapper.map(t, ctx), t)
}

internal fun appError(kind: ErrorKind, title: String, message: String, retryable: Boolean = false) =
    AppException(UiError(kind = kind, title = title, message = message, retryable = retryable))
