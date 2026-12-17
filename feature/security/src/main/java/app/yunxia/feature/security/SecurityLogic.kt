package app.yunxia.feature.security

import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.oss.RefererConfig
import kotlin.math.roundToInt

// ---------- Verdict & counts ----------

internal enum class VerdictKind { Risky, Advice, Incomplete, Clean }

/** The one-line conclusion of a report. [count] is the number shown in [headline]. */
internal data class Verdict(val kind: VerdictKind, val count: Int) {
    val headline: String
        get() = when (kind) {
            VerdictKind.Risky -> "发现 $count 项高风险"
            VerdictKind.Advice -> "有 $count 条建议"
            VerdictKind.Incomplete -> "有 $count 项无法检查"
            VerdictKind.Clean -> "没有发现风险"
        }
}

/**
 * High present → risky; else Medium/Low present → advice; else a check that could not run is never reported as
 * clean (Incomplete); else clean. Info findings never change the verdict.
 */
internal fun verdictOf(report: SecurityReport): Verdict {
    val high = report.count(RiskLevel.High)
    if (high > 0) return Verdict(VerdictKind.Risky, high)
    val advice = report.count(RiskLevel.Medium) + report.count(RiskLevel.Low)
    if (advice > 0) return Verdict(VerdictKind.Advice, advice)
    val unknown = report.count(RiskLevel.Unknown)
    if (unknown > 0) return Verdict(VerdictKind.Incomplete, unknown)
    return Verdict(VerdictKind.Clean, 0)
}

internal data class LevelCount(val level: RiskLevel, val count: Int)

/** Non-zero counts per level, most severe first. */
internal fun countsOf(report: SecurityReport): List<LevelCount> =
    RiskLevel.entries.map { LevelCount(it, report.count(it)) }.filter { it.count > 0 }

internal fun RiskLevel.label(): String = when (this) {
    RiskLevel.High -> "高风险"
    RiskLevel.Medium -> "中风险"
    RiskLevel.Low -> "建议"
    RiskLevel.Info -> "提示"
    RiskLevel.Unknown -> "无法检查"
    RiskLevel.Passed -> "正常"
}

/** Stable identity of a finding across re-checks. */
internal fun SecurityFinding.key(): String = "${check.name}:${bucket?.name.orEmpty()}"

// ---------- Grouping ----------

internal data class FindingGroup(
    val key: String,
    val title: String,
    /** Chinese region name for bucket groups. */
    val subtitle: String?,
    val isAccount: Boolean,
    /** Everything that is not passed, most severe first. */
    val risks: List<SecurityFinding>,
    val passed: List<SecurityFinding>,
)

private fun group(
    key: String,
    title: String,
    subtitle: String?,
    isAccount: Boolean,
    findings: List<SecurityFinding>,
): FindingGroup {
    val (passed, risks) = findings.partition { it.level == RiskLevel.Passed }
    // sortedBy is stable: equal levels keep the checkup order.
    return FindingGroup(key, title, subtitle, isAccount, risks.sortedBy { it.level.ordinal }, passed)
}

/** 「账号」 first, then one group per bucket in report order. [regionName] maps a region id to Chinese. */
internal fun groupReport(report: SecurityReport, regionName: (String) -> String): List<FindingGroup> =
    buildList {
        add(group("account", "账号", null, true, listOf(report.identity)))
        report.buckets.forEach { b ->
            add(group("bucket:${b.bucket.name}", b.bucket.name, regionName(b.bucket.region), false, b.findings))
        }
    }

// ---------- Progress ----------

internal fun progressText(progress: Float): String =
    "正在检查，已完成 ${(progress.coerceIn(0f, 1f) * 100).roundToInt()}%"

// ---------- Fix presentation ----------

internal data class FixPresentation(
    /** Short action name on the row button. */
    val buttonLabel: String,
    val dialogTitle: String,
    val confirmLabel: String,
    /** Red confirm button: data becomes unreachable or is deleted. */
    val destructive: Boolean,
    /** Used when the data layer sends no [SecurityFinding.fixConfirm]. */
    val fallbackMessage: String,
)

internal fun SecurityFix.presentation(): FixPresentation = when (this) {
    SecurityFix.MakePrivate -> FixPresentation(
        "一键修复", "改为私有？", "改为私有", true,
        "已发出的公开地址和外链图片将无法访问，限时链接不受影响。",
    )
    is SecurityFix.EditReferer -> FixPresentation(
        "设置白名单", "设置防盗链白名单", "保存", false, "只有白名单里的网站才能引用这个 Bucket 的文件。",
    )
    SecurityFix.AbortIncompleteUploads -> FixPresentation(
        "一键修复", "清理未完成的上传？", "清理", true, "未完成的上传碎片会被删除，不影响已上传完成的文件。",
    )
    SecurityFix.AddAbortUploadsRule -> FixPresentation(
        "一键修复", "添加自动清理规则？", "添加规则", false, "将新增一条规则：未完成的上传 7 天后自动清理，已有规则保持不变。",
    )
    SecurityFix.EnableVersioning -> FixPresentation(
        "一键修复", "开启版本控制？", "开启", false, "开启后无法关闭，只能暂停；被覆盖或删除的旧版本会占用存储空间。",
    )
    SecurityFix.EnableEncryption -> FixPresentation(
        "一键修复", "开启服务端加密？", "开启", false, "只对之后上传的文件生效，已有文件不会改变。",
    )
}

internal fun SecurityFinding.confirmMessage(): String =
    fixConfirm?.takeIf { it.isNotBlank() } ?: fix?.presentation()?.fallbackMessage.orEmpty()

internal val SecurityFinding.isFixable: Boolean get() = fix != null && level != RiskLevel.Passed
internal val SecurityFinding.isRisk: Boolean get() = level != RiskLevel.Passed
internal val SecurityFinding.isIdentity: Boolean get() = check == SecurityCheck.Identity

// ---------- Referer editor ----------

internal sealed interface DomainInput {
    data class Valid(val domain: String) : DomainInput
    data class Invalid(val reason: String) : DomainInput
}

private val LABEL = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
private val SCHEME = Regex("^(https?)://", RegexOption.IGNORE_CASE)
private const val FORMAT_HINT = "域名格式不正确，例如 www.example.com 或 *.example.com"

/**
 * Validates one whitelist entry: a host or a leading-wildcard host (`*.example.com`), optional `http(s)://`
 * and port, no path. The scheme the user typed is kept; the host is lower-cased. [existing] rejects duplicates.
 */
internal fun parseRefererDomain(raw: String, existing: List<String> = emptyList()): DomainInput {
    val text = raw.trim()
    if (text.isEmpty()) return DomainInput.Invalid("请输入域名")
    if (text.any { it.isWhitespace() }) return DomainInput.Invalid("域名里不能有空格")

    var rest = text
    var scheme = ""
    val match = SCHEME.find(text)
    if (match != null) {
        scheme = match.value.lowercase()
        rest = text.substring(match.range.last + 1)
    } else if (text.contains("://")) {
        return DomainInput.Invalid("只支持 http:// 或 https://")
    }
    rest = rest.trimEnd('/')
    if (rest.any { it == '/' || it == '?' || it == '#' }) return DomainInput.Invalid("只填域名，不要带路径")

    var host = rest
    var port = ""
    if (rest.contains(':')) {
        host = rest.substringBeforeLast(':')
        val p = rest.substringAfterLast(':')
        val n = p.toIntOrNull()
        if (p.isEmpty() || !p.all { it.isDigit() } || n == null || n !in 1..65535) return DomainInput.Invalid("端口不正确")
        port = ":$n"
    }
    host = host.lowercase()
    val wildcard = host.startsWith("*.")
    val body = if (wildcard) host.removePrefix("*.") else host
    val labels = body.split('.')
    if (body.isEmpty() || labels.any { !LABEL.matches(it) }) return DomainInput.Invalid(FORMAT_HINT)
    if (wildcard && labels.size < 2) return DomainInput.Invalid("通配符需要写成 *.example.com 这样的完整域名")

    val domain = scheme + host + port
    if (existing.any { it.equals(domain, ignoreCase = true) }) return DomainInput.Invalid("这个域名已经添加过了")
    return DomainInput.Valid(domain)
}

/** The edited config: whitelist and empty-Referer switch from the editor, everything else kept from [current]. */
internal fun mergeReferer(current: RefererConfig, domains: List<String>, allowEmpty: Boolean): RefererConfig =
    current.copy(referers = domains, allowEmptyReferer = allowEmpty)
