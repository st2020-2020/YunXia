package app.yunxia.core.data.internal.security

import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.UiError
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.error.ErrorMapper
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.CallerIdentity
import app.yunxia.core.oss.IdentityType
import app.yunxia.core.oss.IncompleteUploads
import app.yunxia.core.oss.LifecycleSummary
import app.yunxia.core.oss.RefererConfig
import app.yunxia.core.oss.VersioningStatus

/**
 * Pure rules of the storage security checkup (spec 0.5, ID-1 and B-1…B-8): probe results in, findings out.
 * All copy is plain Simplified Chinese and explains consequences in the user's terms.
 */
internal object SecurityRules {

    const val RAM_USERS_URL = "https://ram.console.aliyun.com/users"
    const val ABORT_RULE_DAYS = 7

    fun bucketConsoleUrl(bucket: BucketRef) = "https://oss.console.aliyun.com/bucket/oss-${bucket.region}/${bucket.name}"

    /** Most severe first; checks keep their spec order within one level. */
    fun sorted(findings: List<SecurityFinding>): List<SecurityFinding> = findings.sortedBy { it.level.ordinal }

    fun bucketFindings(p: BucketProbes, nowMillis: Long): List<SecurityFinding> = sorted(
        listOf(
            acl(p.bucket, p.acl),
            referer(p.bucket, p.acl, p.referer),
            incompleteUploads(p.bucket, p.incompleteUploads, nowMillis),
            abortUploadsRule(p.bucket, p.lifecycle),
            versioning(p.bucket, p.versioning),
            encryption(p.bucket, p.encryption),
            logging(p.bucket, p.logging),
        ),
    )

    // ---------- ID-1 / ID-2 ----------

    fun identity(result: Result<CallerIdentity>): SecurityFinding {
        val identity = result.getOrElse { return unknown(SecurityCheck.Identity, null, it) }
        val base = SecurityFinding(check = SecurityCheck.Identity, bucket = null, level = RiskLevel.Passed, title = "", detail = "")
        return when (identity.type) {
            IdentityType.RootAccount -> base.copy(
                level = RiskLevel.High,
                title = "正在使用主账号 AccessKey",
                detail = "这个 AccessKey 属于阿里云主账号，能操作账号下所有云产品，也能开通付费服务。" +
                    "一旦泄露，别人可以删除你所有的 Bucket 和文件，或用你的账号产生费用，而且无法只限制它访问 OSS。",
                advice = "在 RAM 控制台创建一个子账号，只授予它需要的 Bucket 权限（例如系统策略 AliyunOSSFullAccess，" +
                    "或只包含指定 Bucket 的自定义策略），然后在「账号管理」里换成子账号的 AccessKey，" +
                    "最后到主账号的 AccessKey 管理页禁用旧的 AccessKey。",
                consoleUrl = RAM_USERS_URL,
            )
            IdentityType.RamUser -> base.copy(
                title = "使用 RAM 子账号",
                detail = "这个 AccessKey 属于 RAM 子账号，权限可以按需收窄；万一泄露，可以在 RAM 控制台单独禁用，不影响主账号。",
            )
            IdentityType.AssumedRole -> base.copy(
                title = "使用 STS 临时凭证",
                detail = "这是通过 RAM 角色获取的临时凭证，到期后自动失效，即使泄露，影响的时间也有限。",
            )
            IdentityType.Unknown -> base.copy(
                level = RiskLevel.Unknown,
                title = "无法判断凭证身份",
                detail = "阿里云没有返回可识别的身份类型。如果这是主账号的 AccessKey，建议换成 RAM 子账号的 AccessKey。",
                consoleUrl = RAM_USERS_URL,
            )
        }
    }

    // ---------- B-1 / B-2 ----------

    const val MAKE_PRIVATE_CONFIRM = "改为私有后，已发出的公开地址和外链图片将无法访问，限时链接不受影响。"

    fun acl(bucket: BucketRef, result: Result<Acl>): SecurityFinding {
        val acl = result.getOrElse { return unknown(SecurityCheck.BucketAcl, bucket, it) }
        val name = "「${bucket.name}」"
        val base = SecurityFinding(SecurityCheck.BucketAcl, bucket, RiskLevel.Passed, "", "")
        return when (acl) {
            Acl.PublicReadWrite -> base.copy(
                level = RiskLevel.High,
                title = "任何人都能上传、覆盖和删除文件",
                detail = "${name}的读写权限是「公共读写」：任何人都能上传、覆盖和删除你的文件，不需要任何密钥；" +
                    "还可能被用来存放违规内容，产生的存储和流量费用由你承担。",
                advice = "改为私有。需要公开的文件可以单独设为公共读，或者分享限时链接。",
                fix = SecurityFix.MakePrivate,
                fixConfirm = MAKE_PRIVATE_CONFIRM,
                consoleUrl = bucketConsoleUrl(bucket),
            )
            Acl.PublicRead -> base.copy(
                level = RiskLevel.Medium,
                title = "任何人都能下载文件",
                detail = "${name}的读写权限是「公共读」：知道文件地址的人不需要密钥就能下载。" +
                    "文件被盗链或被反复下载时，产生的流量费用由你承担。",
                advice = "如果不是用来做网站或图床，建议改为私有，分享时使用限时链接；如果必须公开，请设置防盗链白名单。",
                fix = SecurityFix.MakePrivate,
                fixConfirm = MAKE_PRIVATE_CONFIRM,
                consoleUrl = bucketConsoleUrl(bucket),
            )
            Acl.Private -> base.copy(
                title = "已设为私有",
                detail = "只有获得授权的账号能读写${name}里的文件，别人拿到文件地址也打不开。",
            )
            Acl.Default, Acl.Unknown -> base.copy(
                level = RiskLevel.Unknown,
                title = "无法识别读写权限",
                detail = "OSS 返回了云匣不认识的读写权限，无法判断${name}是否公开。请在 OSS 控制台查看。",
                consoleUrl = bucketConsoleUrl(bucket),
            )
        }
    }

    // ---------- B-3 ----------

    fun referer(bucket: BucketRef, acl: Result<Acl>, result: Result<RefererConfig>?): SecurityFinding {
        val base = SecurityFinding(SecurityCheck.Referer, bucket, RiskLevel.Passed, "", "")
        val knownAcl = acl.getOrNull()
        if (knownAcl == Acl.Private || result == null) {
            return base.copy(
                title = "Bucket 是私有的，无需防盗链",
                detail = "私有 Bucket 的文件只能通过签名链接访问，其他网站无法直接引用。",
            )
        }
        val config = result.getOrElse { return unknown(SecurityCheck.Referer, bucket, it) }
        if (!config.isOpen) {
            val empty = if (config.allowEmptyReferer) "，也允许直接在浏览器中打开" else "，不允许直接在浏览器中打开"
            return base.copy(
                title = "已设置防盗链",
                detail = "只有白名单里的 ${config.referers.size} 个网站能引用文件$empty。",
            )
        }
        if (knownAcl != Acl.PublicRead && knownAcl != Acl.PublicReadWrite) {
            // The whitelist is open but the ACL could not be read: whether that matters is unknown.
            val aclError = acl.exceptionOrNull()?.let { error(SecurityCheck.BucketAcl, bucket, it) }
            return base.copy(
                level = RiskLevel.Unknown,
                title = "无法确认是否需要防盗链",
                detail = "「${bucket.name}」没有设置防盗链白名单，但读写权限无法读取，不能确定它是否公开。",
                advice = aclError?.let { "授予读取 Bucket 读写权限的权限后重新体检。" },
                error = aclError,
            )
        }
        return base.copy(
            level = RiskLevel.Medium,
            title = "没有设置防盗链",
            detail = "「${bucket.name}」是公开的，但没有设置防盗链白名单：任何网站都能直接引用你的图片和文件，" +
                "产生的流量费用由你承担。",
            advice = "添加允许引用文件的域名（例如你的博客域名），其他网站就无法引用。" +
                "需要在浏览器地址栏直接打开文件时，请保留「允许空 Referer」。",
            fix = SecurityFix.EditReferer(config),
            fixConfirm = "保存后只有白名单里的网站能引用文件，其他网站上已有的图片和外链将无法显示。",
            consoleUrl = bucketConsoleUrl(bucket),
        )
    }

    // ---------- B-4 ----------

    fun incompleteUploads(bucket: BucketRef, result: Result<IncompleteUploads>, nowMillis: Long): SecurityFinding {
        val uploads = result.getOrElse { return unknown(SecurityCheck.IncompleteUploads, bucket, it) }
        val base = SecurityFinding(SecurityCheck.IncompleteUploads, bucket, RiskLevel.Passed, "", "")
        if (uploads.count <= 0) {
            return base.copy(
                title = "没有上传碎片",
                detail = "分片上传中断后留下的碎片会一直占用存储并计费，目前没有发现。",
            )
        }
        // "有超过 1000 个" / "有 3 个": a space only between a Chinese character and a digit.
        val count = if (uploads.truncated) "超过 ${uploads.count} 个" else " ${uploads.count} 个"
        val age = uploads.oldestInitiatedMillis?.let { "最早的一个已经存在${ageText(nowMillis - it)}。" }.orEmpty()
        return base.copy(
            level = RiskLevel.Low,
            title = "有${count}未完成的上传碎片",
            detail = "「${bucket.name}」里有${count}中断后没有完成的分片上传。这些碎片在文件列表里看不到，" +
                "但会一直占用存储并计费。$age",
            advice = "清理这些碎片，并添加「$ABORT_RULE_DAYS 天后自动清理碎片」的生命周期规则，以后自动清理。",
            fix = SecurityFix.AbortIncompleteUploads,
            fixConfirm = "将清理「${bucket.name}」里所有未完成的分片上传，包括正在进行或已暂停的上传（含云匣里暂停的上传），" +
                "这些上传需要从头开始。已上传完成的文件不受影响。",
        )
    }

    /** Appended to "已经存在": "不到 1 小时" / " 5 小时" / " 3 天". */
    fun ageText(millis: Long): String {
        val hours = millis.coerceAtLeast(0) / 3_600_000
        return when {
            hours < 1 -> "不到 1 小时"
            hours < 24 -> " $hours 小时"
            else -> " ${hours / 24} 天"
        }
    }

    // ---------- B-5 ----------

    fun abortUploadsRule(bucket: BucketRef, result: Result<LifecycleSummary>): SecurityFinding {
        val lifecycle = result.getOrElse { return unknown(SecurityCheck.AbortUploadsRule, bucket, it) }
        val base = SecurityFinding(SecurityCheck.AbortUploadsRule, bucket, RiskLevel.Passed, "", "")
        if (lifecycle.abortsIncompleteUploads) {
            return base.copy(
                title = "已设置自动清理碎片",
                detail = "生命周期规则会自动删除过期的上传碎片，避免它们长期占用存储。",
            )
        }
        val existing = if (lifecycle.ruleCount > 0) {
            "现有的 ${lifecycle.ruleCount} 条生命周期规则都不会清理碎片。"
        } else "「${bucket.name}」还没有任何生命周期规则。"
        return base.copy(
            level = RiskLevel.Low,
            title = "没有自动清理碎片的规则",
            detail = "上传中断后留下的碎片不会自动删除，会一直占用存储并计费。$existing",
            advice = "添加一条「$ABORT_RULE_DAYS 天后自动清理碎片」的规则，已有的规则保持不变。",
            fix = SecurityFix.AddAbortUploadsRule,
            fixConfirm = "将为「${bucket.name}」添加一条生命周期规则：自动删除开始超过 $ABORT_RULE_DAYS 天仍未完成的分片上传。" +
                "已有的规则不会改变。暂停超过 $ABORT_RULE_DAYS 天的上传将无法继续，需要从头开始。",
        )
    }

    // ---------- B-6 ----------

    fun versioning(bucket: BucketRef, result: Result<VersioningStatus>): SecurityFinding {
        val status = result.getOrElse { return unknown(SecurityCheck.Versioning, bucket, it) }
        val base = SecurityFinding(SecurityCheck.Versioning, bucket, RiskLevel.Passed, "", "")
        return when (status) {
            VersioningStatus.Enabled -> base.copy(
                title = "已开启版本控制",
                detail = "文件被覆盖或删除后，旧版本会保留下来，误删、误覆盖时可以恢复。",
            )
            VersioningStatus.Off -> base.copy(
                level = RiskLevel.Low,
                title = "没有开启版本控制",
                detail = "「${bucket.name}」里的文件被覆盖或删除后无法找回。开启后，OSS 会保留旧版本，误删、误覆盖时可以恢复。",
                advice = "开启版本控制，并在 OSS 控制台用生命周期规则定期清理旧版本，控制存储费用。",
                fix = SecurityFix.EnableVersioning,
                fixConfirm = "开启后只能暂停、不能关闭；被覆盖和删除的旧版本会继续占用存储并计费。",
                consoleUrl = bucketConsoleUrl(bucket),
            )
            VersioningStatus.Suspended -> base.copy(
                level = RiskLevel.Low,
                title = "版本控制已暂停",
                detail = "之后被覆盖或删除的文件不会再保留旧版本，无法找回；之前保留的旧版本仍会占用存储并计费。",
                advice = "如果需要找回误删的文件，请在 OSS 控制台的「版本控制」中重新开启。",
                consoleUrl = bucketConsoleUrl(bucket),
            )
        }
    }

    // ---------- B-7 ----------

    fun encryption(bucket: BucketRef, result: Result<String?>): SecurityFinding {
        val algorithm = result.getOrElse { return unknown(SecurityCheck.Encryption, bucket, it) }
        val base = SecurityFinding(SecurityCheck.Encryption, bucket, RiskLevel.Passed, "", "")
        if (algorithm != null) {
            return base.copy(
                title = "已开启服务端加密",
                detail = "新上传的文件会用 $algorithm 加密后保存，读取时自动解密。",
            )
        }
        return base.copy(
            level = RiskLevel.Low,
            title = "没有开启服务端加密",
            detail = "「${bucket.name}」里的文件在阿里云的磁盘上没有加密。开启后，OSS 会自动加密新上传的文件，读取和分享方式不变。",
            advice = "开启 OSS 完全托管加密（AES256），不需要管理密钥。",
            fix = SecurityFix.EnableEncryption,
            fixConfirm = "将为「${bucket.name}」开启 OSS 完全托管加密（AES256）。只对之后上传的文件生效，已有的文件保持不变；读取和分享方式不变。",
        )
    }

    // ---------- B-8 ----------

    fun logging(bucket: BucketRef, result: Result<Boolean>): SecurityFinding {
        val enabled = result.getOrElse { return unknown(SecurityCheck.Logging, bucket, it) }
        val base = SecurityFinding(SecurityCheck.Logging, bucket, RiskLevel.Passed, "", "")
        if (enabled) {
            return base.copy(
                title = "已开启访问日志",
                detail = "每次访问都会留下记录，出现异常流量或文件被删时可以追查。",
            )
        }
        return base.copy(
            level = RiskLevel.Info,
            title = "没有开启访问日志",
            detail = "访问日志会记录每次读写的来源和时间，出现异常流量或文件被删时可以追查。" +
                "开启时需要选择存放日志的 Bucket，日志文件也会占用存储。",
            advice = "在 OSS 控制台的「日志管理」中开启，建议存放到另一个私有 Bucket。",
            consoleUrl = bucketConsoleUrl(bucket),
        )
    }

    // ---------- cannot check ----------

    private val SecurityCheck.subject: String
        get() = when (this) {
            SecurityCheck.Identity -> "凭证身份"
            SecurityCheck.BucketAcl -> "读写权限"
            SecurityCheck.Referer -> "防盗链"
            SecurityCheck.IncompleteUploads -> "上传碎片"
            SecurityCheck.AbortUploadsRule -> "生命周期规则"
            SecurityCheck.Versioning -> "版本控制"
            SecurityCheck.Encryption -> "服务端加密"
            SecurityCheck.Logging -> "访问日志"
        }

    fun error(check: SecurityCheck, bucket: BucketRef?, t: Throwable): UiError =
        ErrorMapper.map(t, ErrorContext(bucket = bucket?.name, action = check.readAction))

    /** A check that could not run: never "passed", always with the reason (and the RAM policy when denied). */
    fun unknown(check: SecurityCheck, bucket: BucketRef?, t: Throwable): SecurityFinding {
        val error = error(check, bucket, t)
        val (detail, advice) = when (error.kind) {
            ErrorKind.AccessDenied ->
                "当前 AccessKey 没有读取${check.subject}的权限，这一项无法判断是否安全。" to
                    "在 RAM 控制台为这个账号添加下面的权限策略，然后重新体检。"
            ErrorKind.Network ->
                "检查${check.subject}时网络中断或超时，这一项还不能确定是否安全。" to "检查网络后重新体检。"
            else -> "检查${check.subject}时出错：${error.title}。这一项还不能确定是否安全。" to
                (if (error.retryable) "稍后重新体检。" else null)
        }
        return SecurityFinding(
            check = check,
            bucket = bucket,
            level = RiskLevel.Unknown,
            title = "无法检查${check.subject}",
            detail = detail,
            advice = advice,
            error = error,
        )
    }
}
