package app.yunxia.feature.preview

import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.oss.StorageClass
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Processed preview rendition requested before the original is shown. */
internal const val PREVIEW_PROCESS = "image/resize,m_lfit,w_2048,h_2048/format,webp"
internal const val TEXT_PREVIEW_LIMIT_BYTES = 512L * 1024
internal const val PDF_PREVIEW_LIMIT_BYTES = 50L * 1024 * 1024
internal const val XLSX_PREVIEW_LIMIT_BYTES = 20L * 1024 * 1024
internal const val MAX_LINE_CHARS = 4000

/** Which viewer a file opens in. */
internal enum class PreviewKind { Image, Video, Audio, Text, Pdf, Spreadsheet, Archived, Unsupported }

internal fun needsThaw(storageClass: StorageClass): Boolean = when (storageClass) {
    StorageClass.Archive, StorageClass.ColdArchive, StorageClass.DeepColdArchive -> true
    else -> false
}

/**
 * Chooses the viewer. Images decide archive state per page (siblings can differ), so they always
 * route to [PreviewKind.Image]; every other kind is [PreviewKind.Archived] while it needs thawing.
 */
internal fun routeFor(kind: FileKind, storageClass: StorageClass, ignoreArchive: Boolean = false): PreviewKind {
    if (kind == FileKind.Image) return PreviewKind.Image
    if (needsThaw(storageClass) && !ignoreArchive) return PreviewKind.Archived
    return when (kind) {
        FileKind.Video -> PreviewKind.Video
        FileKind.Audio -> PreviewKind.Audio
        FileKind.Spreadsheet -> PreviewKind.Spreadsheet
        FileKind.Text -> PreviewKind.Text
        FileKind.Pdf -> PreviewKind.Pdf
        else -> PreviewKind.Unsupported
    }
}

/** Folder prefix of [key]: "a/b/c.jpg" -> "a/b/", "c.jpg" -> "". */
internal fun parentPrefix(key: String): String {
    val i = key.lastIndexOf('/')
    return if (i < 0) "" else key.substring(0, i + 1)
}

/** Resolves a relative Markdown image path against [baseKey] inside the same OSS bucket. */
internal fun resolveRelativeKey(baseKey: String, relativePath: String): String? {
    val clean = relativePath.trim().substringBefore('#').substringBefore('?')
    if (clean.isEmpty() || clean.contains("://") || clean.startsWith("data:")) return null
    val baseParts = parentPrefix(baseKey).split('/').filter { it.isNotEmpty() }.toMutableList()
    val relParts = if (clean.startsWith("/")) {
        baseParts.clear()
        clean.trimStart('/').split('/')
    } else {
        clean.split('/')
    }
    for (seg in relParts) {
        when (seg) {
            "", "." -> Unit
            ".." -> if (baseParts.isNotEmpty()) baseParts.removeAt(baseParts.lastIndex)
            else -> baseParts += seg
        }
    }
    return baseParts.joinToString("/").takeIf { it.isNotEmpty() }
}

/** Result of merging the folder listing into a gallery: the image list and the page to start on. */
internal data class Gallery(val images: List<FileItem.File>, val index: Int)

/** Keeps images only, drops duplicates, and guarantees [current] is part of the list. */
internal fun buildGallery(siblings: List<FileItem>, current: FileItem.File): Gallery {
    val images = siblings.filterIsInstance<FileItem.File>()
        .filter { it.kind == FileKind.Image }
        .distinctBy { it.key }
    val idx = images.indexOfFirst { it.key == current.key }
    return if (idx >= 0) Gallery(images, idx) else Gallery(listOf(current) + images, 0)
}

/** 「12月8日 21:14」 */
internal fun formatPreviewDate(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val t = Instant.ofEpochMilli(epochMillis).atZone(zone)
    return String.format(Locale.ROOT, "%d月%d日 %02d:%02d", t.monthValue, t.dayOfMonth, t.hour, t.minute)
}

/** 「3 / 14 · 12月8日 21:14」; the date part is dropped when unknown. */
internal fun imageSubtitle(position: Int, count: Int, epochMillis: Long?, zone: ZoneId = ZoneId.systemDefault()): String {
    val head = "$position / $count"
    return if (epochMillis == null) head else "$head · ${formatPreviewDate(epochMillis, zone)}"
}

/** Stable Coil cache key: presigned URLs change on every call. */
internal fun imageCacheKey(file: FileItem.File, original: Boolean): String =
    "preview/${file.bucket.name}/${file.key}@${file.eTag.orEmpty()}#${if (original) "orig" else "w2048"}"

/** Scope local document copies to both the account and the exact object version. */
internal fun previewCacheName(accountId: String, file: FileItem.File): String {
    val identity = listOf(accountId, file.bucket.name, file.bucket.region, file.key, file.eTag.orEmpty())
    return MessageDigest.getInstance("SHA-256").digest(identity.joinToString("\u0000").toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/** Splits text into display lines, chunking pathological long lines so Text layout stays cheap. */
internal fun chunkLines(text: String, maxChars: Int = MAX_LINE_CHARS): List<String> {
    val out = ArrayList<String>()
    for (raw in text.split('\n')) {
        val line = raw.trimEnd('\r')
        if (line.length <= maxChars) out += line else line.chunked(maxChars).forEach { out += it }
    }
    return out
}

internal fun storageClassLabel(sc: StorageClass): String = when (sc) {
    StorageClass.Standard -> "标准"
    StorageClass.IA -> "低频访问"
    StorageClass.Archive -> "归档"
    StorageClass.ColdArchive -> "冷归档"
    StorageClass.DeepColdArchive -> "深度冷归档"
    StorageClass.Unknown -> "未知"
}

internal fun formatClock(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000).toInt()
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

// ---------- Encrypted vault files (0.7) ----------

/** Status codes of the in-process loopback server that serves decrypted vault content. */
internal const val HTTP_VAULT_TAMPERED = 422
internal const val HTTP_VAULT_LOCKED = 423

/** Vault error carried by an HTTP status from the loopback server, or null for ordinary statuses. */
internal fun vaultErrorKindForHttp(code: Int): ErrorKind? = when (code) {
    HTTP_VAULT_TAMPERED -> ErrorKind.Tampered
    HTTP_VAULT_LOCKED -> ErrorKind.VaultLocked
    else -> null
}

/** What the failure screen says for a vault-related error. These errors cannot be fixed by retrying. */
internal data class VaultFailureText(val title: String, val message: String)

internal fun vaultFailureText(kind: ErrorKind?): VaultFailureText? = when (kind) {
    ErrorKind.Tampered -> VaultFailureText(
        "文件已损坏或被篡改",
        "内容校验没有通过，已停止解密，不会显示任何内容。如果这个 Bucket 开启了版本控制，可以到历史版本中恢复较早的版本。",
    )
    ErrorKind.VaultLocked -> VaultFailureText("保险箱已锁定", "解锁保险箱后才能查看里面的文件。请返回，在文件夹里解锁。")
    else -> null
}

/**
 * The preview may be showing decrypted content of its vault: the opened file is encrypted (or not loaded yet), or
 * the image pager holds an encrypted sibling (a gallery opened on a plain image can be swiped to encrypted ones).
 */
internal fun showsVaultContent(state: PreviewUiState): Boolean =
    state.file?.encrypted != false || state.images.any { it.encrypted }

/** Temp copies of decrypted content live only in the app-private cache, under this folder. */
internal const val VAULT_CACHE_DIR = "preview-vault"
