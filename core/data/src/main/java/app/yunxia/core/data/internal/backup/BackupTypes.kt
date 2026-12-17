package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.BackupConfig

/** Internal value types of the photo backup engine. Free of Android types so the rules stay unit-testable. */

internal enum class MediaKind { Image, Video }

/** Local backup state of one media item (stored by name in backup.db). */
internal enum class ItemStatus {
    /** Not in the cloud yet; also used while waiting for an automatic retry (attempts > 0). */
    Pending,
    Done,
    /** Gave up after [BackupRules.MAX_ATTEMPTS] or a non-retryable error; [app.yunxia.core.data.BackupRepository.retryFailed] resets it. */
    Failed,
    /** The file disappeared or became unreadable as a file of its own; neither backed up nor a failure. */
    Skipped,
}

/** One MediaStore row, as far as backup cares. All instants are epoch milliseconds. */
internal data class MediaItem(
    val id: Long,
    val kind: MediaKind,
    /** MediaStore BUCKET_ID (album). */
    val bucketId: String,
    val displayName: String,
    val size: Long,
    val dateAddedMillis: Long,
    /** DATE_TAKEN; null when the file carries none. */
    val dateTakenMillis: Long?,
    /** DATE_MODIFIED in seconds, exactly as MediaStore reports it; part of the identity. */
    val dateModified: Long,
    val mimeType: String?,
) {
    val identity: MediaIdentity get() = MediaIdentity(dateModified, size)
}

/**
 * Together with the media id, decides whether a stored result still describes the file.
 * An edited photo keeps its id but changes both values, so it is backed up again.
 */
internal data class MediaIdentity(val dateModified: Long, val size: Long)

/** What the app may read from the media library right now. */
internal data class MediaPermissions(
    val canReadImages: Boolean,
    val canReadVideos: Boolean,
    /** Android 14+ "selected photos only": only part of the library is visible. */
    val partial: Boolean,
    /** ACCESS_MEDIA_LOCATION missing on Android 10+: the system strips GPS from what we read. */
    val locationRedacted: Boolean,
) {
    val canRead: Boolean get() = canReadImages || canReadVideos || partial

    companion object {
        val NONE = MediaPermissions(canReadImages = false, canReadVideos = false, partial = false, locationRedacted = true)
        val FULL = MediaPermissions(canReadImages = true, canReadVideos = true, partial = false, locationRedacted = false)
    }
}

/** Which media a config backs up. */
internal data class BackupScope(
    val albumIds: Set<String>,
    val kinds: Set<MediaKind>,
    /** Inclusive lower bound on DATE_ADDED (ms); [Long.MIN_VALUE] for "all existing media too". */
    val minAddedMillis: Long,
) {
    fun includes(item: MediaItem): Boolean =
        item.bucketId in albumIds && item.kind in kinds && item.dateAddedMillis >= minAddedMillis

    val kindNames: List<String> get() = kinds.map { it.name }

    companion object {
        fun of(config: BackupConfig, canReadVideos: Boolean = true) = BackupScope(
            albumIds = config.albumIds,
            kinds = buildSet {
                add(MediaKind.Image)
                if (config.includeVideos && canReadVideos) add(MediaKind.Video)
            },
            minAddedMillis = config.onlyAfterMillis ?: Long.MIN_VALUE,
        )
    }
}

/** Aggregates of backup.db for the selected scope. */
internal data class BackupCounts(
    val done: Int = 0,
    val pending: Int = 0,
    val pendingBytes: Long = 0,
    val failed: Int = 0,
) {
    val isEmpty: Boolean get() = done == 0 && pending == 0 && failed == 0
}

/** Live progress of the running backup worker (in-process only). */
internal data class RunProgress(
    val active: Boolean = false,
    val scanning: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val currentName: String? = null,
)

/** Device conditions relevant to the work constraints, best effort. */
internal data class DeviceConditions(
    val online: Boolean = true,
    val unmetered: Boolean = true,
    val charging: Boolean = false,
)
