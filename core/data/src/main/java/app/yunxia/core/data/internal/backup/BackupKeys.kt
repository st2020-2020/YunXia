package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.BackupLayout
import app.yunxia.core.data.internal.UploadNaming
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Object keys of backed-up media: `<prefix><yyyy>/<MM>/<name>` (by month) or `<prefix><name>` (flat).
 * Name clashes with different content become `name (2).ext`, `name (3).ext`, …
 */
internal object BackupKeys {
    /** Highest suffix tried before an item is given up as a naming conflict. */
    const val MAX_NAME_INDEX = 999

    private val YEAR_MONTH = DateTimeFormatter.ofPattern("yyyy/MM/")

    /** "" stays the bucket root; anything else gets exactly one trailing slash. */
    fun normalizePrefix(prefix: String): String = when {
        prefix.isEmpty() -> ""
        prefix.endsWith("/") -> prefix
        else -> "$prefix/"
    }

    /** DATE_TAKEN when the file has one, DATE_ADDED otherwise. */
    fun captureMillis(item: MediaItem): Long = item.dateTakenMillis?.takeIf { it > 0 } ?: item.dateAddedMillis

    /** The folder an item lands in, with a trailing slash ("" for the bucket root). */
    fun folder(prefix: String, layout: BackupLayout, captureMillis: Long, zone: ZoneId): String {
        val base = normalizePrefix(prefix)
        return when (layout) {
            BackupLayout.Flat -> base
            BackupLayout.YearMonth -> base + YEAR_MONTH.format(Instant.ofEpochMilli(captureMillis).atZone(zone))
        }
    }

    /**
     * File name for the [n]th candidate, 1-based: 1 → the (sanitized) original name, n ≥ 2 → "name (n).ext".
     * Names without an extension and dotfiles get the suffix at the end: "README (2)", ".nomedia (2)".
     */
    fun candidateName(displayName: String, n: Int): String {
        val clean = UploadNaming.sanitize(displayName)
        if (n <= 1) return clean
        val (base, ext) = UploadNaming.split(clean)
        return "$base ($n)$ext"
    }

    fun key(prefix: String, layout: BackupLayout, item: MediaItem, n: Int, zone: ZoneId = ZoneId.systemDefault()): String =
        folder(prefix, layout, captureMillis(item), zone) + candidateName(item.displayName, n)
}
