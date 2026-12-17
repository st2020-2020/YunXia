package app.yunxia.core.data.internal.security

import app.yunxia.core.data.BucketSecurity
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.BucketRefDto
import app.yunxia.core.data.internal.store.UiErrorDto
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.oss.RefererConfig
import kotlinx.serialization.Serializable
import java.io.File

// The last report per account, kept on the device. It holds findings and copy only: no keys, tokens or URLs
// with signatures.

@Serializable
internal data class RefererConfigDto(
    val allowEmptyReferer: Boolean = true,
    val allowTruncateQueryString: Boolean? = null,
    val truncatePath: Boolean? = null,
    val referers: List<String> = emptyList(),
    val blacklist: List<String> = emptyList(),
) {
    fun toModel() = RefererConfig(allowEmptyReferer, allowTruncateQueryString, truncatePath, referers, blacklist)
}

internal fun RefererConfig.toDto() = RefererConfigDto(allowEmptyReferer, allowTruncateQueryString, truncatePath, referers, blacklist)

internal enum class SecurityFixType { MakePrivate, EditReferer, AbortIncompleteUploads, AddAbortUploadsRule, EnableVersioning, EnableEncryption }

@Serializable
internal data class SecurityFixDto(val type: SecurityFixType, val referer: RefererConfigDto? = null) {
    fun toModel(): SecurityFix = when (type) {
        SecurityFixType.MakePrivate -> SecurityFix.MakePrivate
        SecurityFixType.EditReferer -> SecurityFix.EditReferer(referer?.toModel() ?: RefererConfig())
        SecurityFixType.AbortIncompleteUploads -> SecurityFix.AbortIncompleteUploads
        SecurityFixType.AddAbortUploadsRule -> SecurityFix.AddAbortUploadsRule
        SecurityFixType.EnableVersioning -> SecurityFix.EnableVersioning
        SecurityFixType.EnableEncryption -> SecurityFix.EnableEncryption
    }
}

internal fun SecurityFix.toDto() = when (this) {
    SecurityFix.MakePrivate -> SecurityFixDto(SecurityFixType.MakePrivate)
    is SecurityFix.EditReferer -> SecurityFixDto(SecurityFixType.EditReferer, current.toDto())
    SecurityFix.AbortIncompleteUploads -> SecurityFixDto(SecurityFixType.AbortIncompleteUploads)
    SecurityFix.AddAbortUploadsRule -> SecurityFixDto(SecurityFixType.AddAbortUploadsRule)
    SecurityFix.EnableVersioning -> SecurityFixDto(SecurityFixType.EnableVersioning)
    SecurityFix.EnableEncryption -> SecurityFixDto(SecurityFixType.EnableEncryption)
}

@Serializable
internal data class SecurityFindingDto(
    val check: SecurityCheck,
    val bucket: BucketRefDto? = null,
    /** A level unknown to this version decodes as Unknown, never as Passed. */
    val level: RiskLevel = RiskLevel.Unknown,
    val title: String,
    val detail: String = "",
    val advice: String? = null,
    val fix: SecurityFixDto? = null,
    val fixConfirm: String? = null,
    val consoleUrl: String? = null,
    val error: UiErrorDto? = null,
) {
    fun toModel() = SecurityFinding(
        check, bucket?.toModel(), level, title, detail, advice, fix?.toModel(), fixConfirm, consoleUrl, error?.toModel(),
    )
}

internal fun SecurityFinding.toDto() = SecurityFindingDto(
    check, bucket?.toDto(), level, title, detail, advice, fix?.toDto(), fixConfirm, consoleUrl, error?.toDto(),
)

@Serializable
internal data class BucketSecurityDto(val bucket: BucketRefDto, val findings: List<SecurityFindingDto> = emptyList())

@Serializable
internal data class SecurityReportDto(
    val version: Int = 1,
    val accountId: String,
    val checkedAtMillis: Long,
    val identity: SecurityFindingDto,
    val buckets: List<BucketSecurityDto> = emptyList(),
) {
    fun toModel() = SecurityReport(
        accountId = accountId,
        checkedAtMillis = checkedAtMillis,
        identity = identity.toModel(),
        buckets = buckets.map { b -> BucketSecurity(b.bucket.toModel(), b.findings.map { it.toModel() }) },
    )
}

internal fun SecurityReport.toDto() = SecurityReportDto(
    accountId = accountId,
    checkedAtMillis = checkedAtMillis,
    identity = identity.toDto(),
    buckets = buckets.map { b -> BucketSecurityDto(b.bucket.toDto(), b.findings.map { it.toDto() }) },
)

/** One JSON file per account under filesDir/yunxia/security. Blocking I/O: call from Dispatchers.IO. */
internal class SecurityReportStore(private val dir: File) {

    private fun file(accountId: String) = File(dir, "${safeName(accountId)}.json")

    fun read(accountId: String): SecurityReport? = runCatching {
        val f = file(accountId)
        if (!f.exists()) null else decode(f.readText())?.takeIf { it.accountId == accountId }
    }.getOrNull()

    fun write(report: SecurityReport) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "${safeName(report.accountId)}.tmp")
            tmp.writeText(encode(report))
            val target = file(report.accountId)
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    fun forget(accountId: String) {
        runCatching { file(accountId).delete() }
    }

    companion object {
        fun encode(report: SecurityReport): String = AppJson.encodeToString(SecurityReportDto.serializer(), report.toDto())

        fun decode(json: String): SecurityReport? =
            runCatching { AppJson.decodeFromString(SecurityReportDto.serializer(), json).toModel() }.getOrNull()

        /** Account ids are UUIDs; anything else is reduced to a safe file name. */
        private fun safeName(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
    }
}
