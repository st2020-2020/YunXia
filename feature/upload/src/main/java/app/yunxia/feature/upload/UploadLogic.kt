package app.yunxia.feature.upload

import androidx.core.content.FileProvider
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.Location
import app.yunxia.core.data.NamingRule
import app.yunxia.core.data.UploadOptions
import app.yunxia.core.data.Vault
import app.yunxia.core.data.VisitHistory
import app.yunxia.core.designsystem.component.FileTileKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Own subclass so the manifest entry never collides with another module's FileProvider declaration. */
class UploadFileProvider : FileProvider()

/** Shown in the naming preview before any file is chosen. */
internal const val SAMPLE_FILE_NAME = "IMG_2041.heic"

/** Largest number of incoming files listed one by one; the rest are summarised as 「还有 N 个文件」. */
internal const val MAX_LISTED_FILES = 5

private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)

/**
 * What [original] would be called after upload under [rule]. The random token is only a stand-in for the
 * preview (the upload engine draws a fresh one per file).
 */
internal fun previewName(
    original: String,
    rule: NamingRule,
    nowMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    randomToken: String = "k3x9q2m7",
): String {
    val dot = original.lastIndexOf('.')
    val ext = if (dot > 0 && dot < original.length - 1) original.substring(dot) else ""
    return when (rule) {
        NamingRule.Keep -> original
        NamingRule.Timestamp -> STAMP.format(Instant.ofEpochMilli(nowMillis).atZone(zone)) + ext
        NamingRule.Random -> randomToken + ext
    }
}

/** The one-line preview 「IMG_2041.heic → 20261210-143052.heic」, or 「IMG_2041.heic（保持原名）」. */
internal fun namingPreviewLine(original: String, rule: NamingRule, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    if (rule == NamingRule.Keep) "$original（保持原名）" else "$original → ${previewName(original, rule, nowMillis, zone)}"

/** Null when [raw] is usable as a folder name, otherwise the Chinese reason. */
internal fun validateFolderName(raw: String): String? {
    val name = raw.trim()
    return when {
        name.isEmpty() -> "请输入文件夹名称"
        '/' in name || '\\' in name -> "名称里不能包含 / 或 \\"
        name == "." || name == ".." -> "这个名称不能使用"
        name.toByteArray(Charsets.UTF_8).size > 255 -> "名称太长，请控制在 255 字节以内"
        else -> null
    }
}

internal fun tileKindFor(mimeType: String?, name: String): FileTileKind {
    val mime = mimeType.orEmpty().lowercase()
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        mime.startsWith("image/") -> FileTileKind.Image
        mime.startsWith("video/") -> FileTileKind.Video
        mime.startsWith("audio/") -> FileTileKind.Audio
        mime == "application/pdf" || ext == "pdf" -> FileTileKind.Pdf
        ext == "xlsx" || mime == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> FileTileKind.Spreadsheet
        mime.startsWith("text/") || ext in setOf("txt", "md", "json", "xml", "csv", "log", "kt", "java", "js", "py") -> FileTileKind.Text
        mime.contains("zip") || mime.contains("compressed") || mime.contains("tar") ||
            ext in setOf("zip", "rar", "7z", "tar", "gz") -> FileTileKind.Archive
        else -> FileTileKind.Other
    }
}

/** Share sheets prefer the last confirmed upload, but never fall back to a revoked space. */
fun defaultUploadDestination(
    spaces: List<BucketSummary>,
    visits: VisitHistory,
    shared: Boolean,
): Location? {
    if (shared) {
        visits.lastUpload?.let { target -> if (spaces.any { it.ref == target.bucket }) return target }
    }
    val ref = spaces.firstOrNull { it.ref == visits.selectedSpace }?.ref ?: spaces.firstOrNull()?.ref ?: return null
    return visits.lastLocation(ref)
}

// ---------- Encrypted vault targets (0.7) ----------

/**
 * The vault [target] lies in. Vaults are known for the active account only, so a target in another account
 * (the sheet switches accounts on submit) is treated as an ordinary folder here.
 */
internal fun vaultFor(vaults: List<Vault>, activeAccountId: String?, target: UploadDestination): Vault? =
    if (target.accountId != activeAccountId) null
    else vaults.firstOrNull { it.root.bucket == target.location.bucket && target.location.prefix.startsWith(it.root.prefix) }

/** Links to vault files cannot be shared, so 「上传后复制链接」 is switched off for them. */
internal fun optionsForTarget(options: UploadOptions, encryptedTarget: Boolean): UploadOptions =
    if (encryptedTarget && options.copyLinkFormat != null) options.copy(copyLinkFormat = null) else options

internal const val ENCRYPTED_UPLOAD_NOTICE = "将加密上传到保险箱"
internal const val ENCRYPTED_NO_LINK_NOTICE = "保险箱里的文件没有可分享的链接，上传后不会复制链接。"

/** Quick upload (快传) exists to produce shareable links, so a vault can neither be chosen nor kept as its target. */
internal const val QUICK_UPLOAD_VAULT_REASON = "保险箱不能作为快传位置"
internal const val QUICK_UPLOAD_VAULT_WARNING = "默认位置在加密保险箱里，快传无法使用它（保险箱里的文件没有可分享的链接）。请重新选择位置。"

/** True when [location] of [accountId] lies in a known vault (vaults are known for the active account only). */
internal fun locationInVault(vaults: List<Vault>, activeAccountId: String?, accountId: String?, location: Location?): Boolean =
    location != null && accountId != null && accountId == activeAccountId &&
        vaults.any { it.root.bucket == location.bucket && location.prefix.startsWith(it.root.prefix) }
