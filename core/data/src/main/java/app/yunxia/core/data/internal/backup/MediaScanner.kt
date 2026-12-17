package app.yunxia.core.data.internal.backup

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import app.yunxia.core.data.MediaAlbum

/** Thin MediaStore glue: permissions, scanning the selected albums, listing albums. No business rules here. */
internal class MediaScanner(private val context: Context) {
    private val resolver get() = context.contentResolver

    fun permissions(): MediaPermissions {
        fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        val sdk = Build.VERSION.SDK_INT
        val locationRedacted = sdk >= 29 && !granted(Manifest.permission.ACCESS_MEDIA_LOCATION)
        if (sdk < 33) {
            @Suppress("DEPRECATION")
            val read = granted(Manifest.permission.READ_EXTERNAL_STORAGE)
            return MediaPermissions(read, read, partial = false, locationRedacted = locationRedacted)
        }
        val images = granted(Manifest.permission.READ_MEDIA_IMAGES)
        val videos = granted(Manifest.permission.READ_MEDIA_VIDEO)
        val selected = sdk >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        return MediaPermissions(images, videos, partial = selected && !images, locationRedacted = locationRedacted)
    }

    /**
     * Media of [scope], skipping pending and trashed items. Empty without read permission.
     * Throws [MediaLibraryUnavailable] when MediaStore gives no answer (provider restarting, early boot):
     * an empty result would read as "every photo was deleted" and make the index forget what is backed up.
     */
    fun scan(scope: BackupScope, permissions: MediaPermissions = permissions()): List<MediaItem> {
        if (!permissions.canRead || scope.albumIds.isEmpty()) return emptyList()
        val out = ArrayList<MediaItem>()
        for (kind in scope.kinds) {
            val ids = scope.albumIds.toList()
            val selection = StringBuilder("${MediaStore.MediaColumns.BUCKET_ID} IN (${ids.joinToString(",") { "?" }})")
            val args = ArrayList(ids)
            if (scope.minAddedMillis > 0) {
                // DATE_ADDED is in seconds; filter coarsely here, exactly in BackupScope.includes.
                selection.append(" AND ${MediaStore.MediaColumns.DATE_ADDED} >= ?")
                args += (scope.minAddedMillis / 1000).toString()
            }
            val answered = query(kind, ITEM_COLUMNS, selection.toString(), args.toTypedArray()) { c, idx ->
                out += readItem(c, idx, kind)
            }
            if (!answered) throw MediaLibraryUnavailable()
        }
        return out.filter { scope.includes(it) }
    }

    /** Albums (BUCKET_IDs) with counts; camera first, then by size. Empty without read permission. */
    fun albums(permissions: MediaPermissions = permissions()): List<MediaAlbum> {
        if (!permissions.canRead) return emptyList()
        class Acc(val id: String, var name: String?) {
            var images = 0; var videos = 0; var bytes = 0L; var camera = false
            var newestAdded = Long.MIN_VALUE; var cover: String? = null
        }
        val albums = LinkedHashMap<String, Acc>()
        val kinds = buildList {
            if (permissions.canReadImages || permissions.partial) add(MediaKind.Image)
            if (permissions.canReadVideos || permissions.partial) add(MediaKind.Video)
        }
        for (kind in kinds) {
            query(kind, ALBUM_COLUMNS, null, null) { c, idx ->
                val bucket = c.getStringOrNull(idx[MediaStore.MediaColumns.BUCKET_ID]) ?: return@query
                val acc = albums.getOrPut(bucket) { Acc(bucket, c.getStringOrNull(idx[MediaStore.MediaColumns.BUCKET_DISPLAY_NAME])) }
                if (kind == MediaKind.Image) acc.images++ else acc.videos++
                acc.bytes += c.getLongOrZero(idx[MediaStore.MediaColumns.SIZE]).coerceAtLeast(0)
                if (!acc.camera && isCameraFolder(c, idx)) acc.camera = true
                val added = c.getLongOrZero(idx[MediaStore.MediaColumns.DATE_ADDED])
                if (added >= acc.newestAdded) {
                    acc.newestAdded = added
                    acc.cover = ContentUris.withAppendedId(collection(kind), c.getLong(idx.getValue(MediaStore.MediaColumns._ID))).toString()
                }
            }
        }
        return albums.values
            .map { MediaAlbum(it.id, it.name?.takeIf { n -> n.isNotBlank() } ?: "未命名相册", it.images, it.videos, it.bytes, it.camera, it.cover) }
            .sortedWith(compareByDescending<MediaAlbum> { it.isCamera }.thenByDescending { it.imageCount + it.videoCount })
    }

    /**
     * URI to upload from. With ACCESS_MEDIA_LOCATION on Android 10+ the original bytes (EXIF GPS intact)
     * are requested; otherwise the system may redact location, which the status reports.
     */
    fun uploadUri(item: MediaItem, permissions: MediaPermissions): Uri {
        val uri = ContentUris.withAppendedId(collection(item.kind), item.id)
        return if (Build.VERSION.SDK_INT >= 29 && !permissions.locationRedacted) MediaStore.setRequireOriginal(uri) else uri
    }

    /** Actual byte length when MediaStore reports none; -1 when unknown. Throws FileNotFoundException when gone. */
    fun lengthOf(uri: Uri): Long = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L

    private fun isCameraFolder(c: Cursor, idx: Map<String, Int>): Boolean = if (Build.VERSION.SDK_INT >= 29) {
        c.getStringOrNull(idx[MediaStore.MediaColumns.RELATIVE_PATH])?.trimEnd('/')?.equals("DCIM/Camera", ignoreCase = true) == true
    } else {
        @Suppress("DEPRECATION")
        c.getStringOrNull(idx[MediaStore.MediaColumns.DATA])?.contains("/DCIM/Camera/", ignoreCase = true) == true
    }

    private fun readItem(c: Cursor, idx: Map<String, Int>, kind: MediaKind) = MediaItem(
        id = c.getLong(idx.getValue(MediaStore.MediaColumns._ID)),
        kind = kind,
        bucketId = c.getStringOrNull(idx[MediaStore.MediaColumns.BUCKET_ID]).orEmpty(),
        displayName = c.getStringOrNull(idx[MediaStore.MediaColumns.DISPLAY_NAME]) ?: "未命名",
        size = c.getLongOrZero(idx[MediaStore.MediaColumns.SIZE]),
        dateAddedMillis = c.getLongOrZero(idx[MediaStore.MediaColumns.DATE_ADDED]) * 1000,
        dateTakenMillis = idx[DATE_TAKEN]?.let { if (c.isNull(it)) null else c.getLong(it) }?.takeIf { it > 0 },
        dateModified = c.getLongOrZero(idx[MediaStore.MediaColumns.DATE_MODIFIED]),
        mimeType = c.getStringOrNull(idx[MediaStore.MediaColumns.MIME_TYPE]),
    )

    /** False when the provider returned no cursor at all. */
    private inline fun query(
        kind: MediaKind, columns: List<String>, selection: String?, args: Array<String>?,
        row: (Cursor, Map<String, Int>) -> Unit,
    ): Boolean {
        // Android 10+: exclude items another app is still writing. Trashed items (11+) are excluded by default.
        val finalSelection = if (Build.VERSION.SDK_INT >= 29) {
            listOfNotNull(selection, "${MediaStore.MediaColumns.IS_PENDING} = 0").joinToString(" AND ") { "($it)" }
        } else selection
        val projection = columns.filter { available(it) }.toTypedArray()
        val cursor = resolver.query(collection(kind), projection, finalSelection, args, null) ?: return false
        cursor.use { c ->
            val idx = projection.associateWith { c.getColumnIndex(it) }.filterValues { it >= 0 }
            while (c.moveToNext()) row(c, idx)
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun available(column: String) = when (column) {
        MediaStore.MediaColumns.RELATIVE_PATH -> Build.VERSION.SDK_INT >= 29
        MediaStore.MediaColumns.DATA -> Build.VERSION.SDK_INT < 29
        else -> true
    }

    companion object {
        /** "datetaken": a MediaColumns constant only from API 29, but present on images and videos since API 1. */
        private const val DATE_TAKEN = "datetaken"

        private val ITEM_COLUMNS = listOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED, DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.BUCKET_ID,
        )

        @Suppress("DEPRECATION")
        private val ALBUM_COLUMNS = listOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.BUCKET_ID, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATA,
        )

        fun collection(kind: MediaKind): Uri = when (kind) {
            MediaKind.Image -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            MediaKind.Video -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
    }
}

private fun Cursor.getStringOrNull(index: Int?): String? = if (index == null || isNull(index)) null else getString(index)
private fun Cursor.getLongOrZero(index: Int?): Long = if (index == null || isNull(index)) 0L else getLong(index)

/** MediaStore did not answer a query; nothing about the library can be concluded. */
internal class MediaLibraryUnavailable : java.io.IOException("媒体库暂时不可用")
