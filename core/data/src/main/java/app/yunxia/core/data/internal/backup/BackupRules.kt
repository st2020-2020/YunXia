package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.AppException
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupEstimate
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.UiError
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.error.ErrorMapper
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import java.io.FileNotFoundException

/** What a HEAD of a candidate key found. */
internal sealed interface HeadResult {
    data object Missing : HeadResult
    data class Exists(val size: Long) : HeadResult
    /** HEAD is not permitted (RAM policy grants PutObject only); rely on forbid-overwrite. */
    data object Unknown : HeadResult
}

internal enum class NameDecision {
    /** Same name and size already in the cloud: count it as backed up (reinstall-safe). */
    AlreadyBackedUp,
    Upload,
    /** Same name, different content: try the next "name (n)". */
    NextName,
}

/** How one item's attempt ended, decided from the thrown error. */
internal sealed interface ItemOutcome {
    /** The file is gone from the device; not a failure. */
    data object Vanished : ItemOutcome
    /** Transient (network, server, timeout…): keep it pending and let WorkManager back off. */
    data class Retry(val error: UiError) : ItemOutcome
    /** Retrying cannot help for this file. */
    data class Failed(val error: UiError) : ItemOutcome
    /** Hits every file (credentials, permission, bucket): stop the whole run and ask the user. */
    data class StopRun(val error: UiError) : ItemOutcome
    /** The media library may no longer be readable; the engine re-checks the permission. */
    data class LocalAccessDenied(val error: UiError) : ItemOutcome
}

/** Where a pending item goes after a retryable error. */
internal data class RetryUpdate(val status: ItemStatus, val attempts: Int)

/** Snapshot of a backup.db row used for reconciling with MediaStore. */
internal data class IndexedRow(
    val mediaId: Long,
    val kind: MediaKind,
    val bucketId: String,
    val displayName: String,
    val size: Long,
    val dateModified: Long,
    val dateAddedMillis: Long,
    val dateTakenMillis: Long?,
    val mimeType: String?,
    val status: ItemStatus,
) {
    val identity: MediaIdentity get() = MediaIdentity(dateModified, size)
}

/** Changes that bring backup.db in line with a MediaStore scan. */
internal data class SyncPlan(
    /** New media: insert as pending. */
    val inserts: List<MediaItem> = emptyList(),
    /** Same id, new content (edited): back up again from scratch. */
    val resets: List<MediaItem> = emptyList(),
    /** Same content, other metadata (moved album, renamed): keep the status. */
    val updates: List<MediaItem> = emptyList(),
    /** Deleted from the device: forget the row (the cloud copy is never touched). */
    val deletes: List<Long> = emptyList(),
) {
    val isEmpty: Boolean get() = inserts.isEmpty() && resets.isEmpty() && updates.isEmpty() && deletes.isEmpty()
}

/** Pure decisions of the backup engine. */
internal object BackupRules {
    const val MAX_ATTEMPTS = 5

    /** Errors that stop the run: retrying other files cannot succeed either. */
    private val ACCOUNT_LEVEL = setOf(
        OssErrorKind.AccessDenied, OssErrorKind.InvalidAccessKey, OssErrorKind.SignatureMismatch,
        OssErrorKind.TokenExpired, OssErrorKind.NoSuchBucket,
    )
    private val ACCOUNT_LEVEL_UI = setOf(ErrorKind.InvalidCredentials, ErrorKind.CredentialsExpired, ErrorKind.AccessDenied)

    fun decide(head: HeadResult, localSize: Long): NameDecision = when (head) {
        HeadResult.Missing, HeadResult.Unknown -> NameDecision.Upload
        is HeadResult.Exists -> if (head.size == localSize) NameDecision.AlreadyBackedUp else NameDecision.NextName
    }

    /** Done rows only describe the destination they were uploaded to. */
    fun sameTarget(a: BackupConfig, b: BackupConfig): Boolean =
        a.accountId == b.accountId && a.location == b.location && a.layout == b.layout

    /**
     * Classifies a failed attempt. [ctx] should name the bucket, the destination folder and `oss:PutObject`
     * so an AccessDenied carries a ready-to-copy policy for the backup folder.
     *
     * The OSS SDK reads the content URI itself and wraps local read errors (the photo was deleted, access was
     * revoked) into a network-looking [OssException]; the cause chain tells them apart. A missing file found that
     * way only counts as [ItemOutcome.Vanished] when [localFileReadable] confirms it can no longer be opened, so a
     * photo that is still there is never skipped silently.
     */
    fun classify(t: Throwable, ctx: ErrorContext, localFileReadable: () -> Boolean = { false }): ItemOutcome {
        val error = ErrorMapper.map(t, ctx)
        val local = if (t is OssException) localCause(t) else null
        return when {
            t is FileNotFoundException -> ItemOutcome.Vanished
            t is SecurityException -> ItemOutcome.LocalAccessDenied(error)
            local is FileNotFoundException ->
                if (localFileReadable()) ItemOutcome.Retry(error.copy(retryable = true)) else ItemOutcome.Vanished
            local is SecurityException -> ItemOutcome.LocalAccessDenied(ErrorMapper.map(local, ctx))
            t is OssException -> when (t.kind) {
                in ACCOUNT_LEVEL -> ItemOutcome.StopRun(error)
                OssErrorKind.ArchiveNotRestored -> ItemOutcome.Failed(error)
                // Thrown by BackupUploader after every "name (n)" was taken: retrying finds the same names.
                OssErrorKind.ObjectAlreadyExists -> ItemOutcome.Failed(error)
                else -> ItemOutcome.Retry(error.copy(retryable = true))
            }
            else -> classifyOther(t, error)
        }
    }

    private fun classifyOther(t: Throwable, error: UiError): ItemOutcome = when (t) {
        is AppException -> when {
            t.error.kind in ACCOUNT_LEVEL_UI -> ItemOutcome.StopRun(error)
            t.error.retryable -> ItemOutcome.Retry(error)
            else -> ItemOutcome.Failed(error)
        }
        // Local read errors may be transient (storage busy); they become Failed after MAX_ATTEMPTS.
        else -> ItemOutcome.Retry(error.copy(retryable = true))
    }

    /** A local file error somewhere in the cause chain of an OSS failure (the SDK opened the content URI). */
    private fun localCause(e: OssException): Throwable? {
        var c: Throwable? = e.cause
        var depth = 0
        while (c != null && depth++ < 8) {
            if (c is FileNotFoundException || c is SecurityException) return c
            c = c.cause
        }
        return null
    }

    /** [attempts] counts the attempt that just failed too. */
    fun afterRetryableError(previousAttempts: Int): RetryUpdate {
        val attempts = previousAttempts + 1
        return RetryUpdate(if (attempts >= MAX_ATTEMPTS) ItemStatus.Failed else ItemStatus.Pending, attempts)
    }

    /**
     * Reconciles backup.db with a scan of [scope]. Rows outside the scan (other albums, videos when they are
     * excluded, media older than the cut-off) are kept so that re-selecting an album does not start over.
     * With [completeListing] false (Android 14 partial access) nothing is deleted: invisible ≠ deleted.
     */
    fun plan(existing: List<IndexedRow>, scanned: List<MediaItem>, scope: BackupScope, completeListing: Boolean): SyncPlan {
        val byId = existing.associateBy { it.mediaId }
        val inserts = ArrayList<MediaItem>()
        val resets = ArrayList<MediaItem>()
        val updates = ArrayList<MediaItem>()
        for (item in scanned) {
            if (!scope.includes(item)) continue
            val row = byId[item.id]
            when {
                row == null -> inserts += item
                row.identity != item.identity || row.kind != item.kind -> resets += item
                row.bucketId != item.bucketId || row.displayName != item.displayName ||
                    row.mimeType != item.mimeType || row.dateTakenMillis != item.dateTakenMillis ||
                    row.dateAddedMillis != item.dateAddedMillis -> updates += item
            }
        }
        val deletes = if (!completeListing) emptyList() else {
            val seen = scanned.mapTo(HashSet()) { it.id }
            existing.filter {
                it.mediaId !in seen && it.bucketId in scope.albumIds && it.kind in scope.kinds &&
                    it.dateAddedMillis >= scope.minAddedMillis
            }.map { it.mediaId }
        }
        return SyncPlan(inserts, resets, updates, deletes)
    }

    /** Items of [scope] whose current version is not recorded as backed up. */
    fun estimate(items: List<MediaItem>, scope: BackupScope, done: Map<Long, MediaIdentity>): BackupEstimate {
        var count = 0
        var bytes = 0L
        for (item in items) {
            if (!scope.includes(item) || done[item.id] == item.identity) continue
            count++
            bytes += item.size.coerceAtLeast(0)
        }
        return BackupEstimate(count, bytes)
    }
}
