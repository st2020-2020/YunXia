package app.yunxia.feature.upload

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import app.yunxia.core.data.Location
import app.yunxia.core.data.UploadItem
import app.yunxia.core.designsystem.format.formatShortDate
import java.time.ZoneId

// ---------- Photo permission ----------

/** How much of the photo library the app can read. [Partial] is Android 14's 「仅允许部分照片」. */
enum class PhotoAccess { None, Partial, Full }

/** Runtime permissions to request for reading screenshots, by API level. */
fun photoPermissions(sdk: Int): Array<String> = when {
    sdk >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    sdk >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

/** Pure mapping from granted permissions to [PhotoAccess]. */
fun photoAccessOf(sdk: Int, isGranted: (String) -> Boolean): PhotoAccess = when {
    sdk >= 33 && isGranted(Manifest.permission.READ_MEDIA_IMAGES) -> PhotoAccess.Full
    sdk >= 34 && isGranted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> PhotoAccess.Partial
    sdk < 33 && isGranted(Manifest.permission.READ_EXTERNAL_STORAGE) -> PhotoAccess.Full
    else -> PhotoAccess.None
}

fun Context.photoAccess(sdk: Int = android.os.Build.VERSION.SDK_INT): PhotoAccess = photoAccessOf(sdk) {
    ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
}

// ---------- Screenshot lookup ----------

/** The newest screenshot found in MediaStore. [uri] is a content:// Uri. */
data class Screenshot(val uri: String, val name: String, val size: Long, val mimeType: String?, val addedAtMillis: Long) {
    fun toUploadItem() = UploadItem(uri, name, size, mimeType)
}

/** Selection clause and arguments for the newest-screenshot query. */
data class ScreenshotQuery(val selection: String, val args: List<String>)

/** Folder names that screenshots land in across the common Android skins. */
internal val ScreenshotFolders = listOf("Screenshots", "Screenshot", "截屏", "屏幕截图")

/**
 * Images whose folder (RELATIVE_PATH on Android 10+, the file path before that) contains a screenshot
 * folder name, or whose bucket is named like one. LIKE is case-insensitive for ASCII in SQLite.
 */
@Suppress("DEPRECATION")
fun screenshotQuery(sdk: Int): ScreenshotQuery {
    val pathColumn = if (sdk >= 29) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
    val bucket = MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME
    val pathClauses = ScreenshotFolders.joinToString(" OR ") { "$pathColumn LIKE ?" }
    val bucketClause = "$bucket IN (${ScreenshotFolders.joinToString(",") { "?" }})"
    return ScreenshotQuery(
        selection = "(($pathClauses) OR $bucketClause) AND ${MediaStore.MediaColumns.MIME_TYPE} LIKE ?",
        args = ScreenshotFolders.map { "%$it%" } + ScreenshotFolders + "image/%",
    )
}

object ScreenshotFinder {
    /**
     * Blocking: call off the main thread. Returns null when there is no screenshot or the photo permission
     * is missing (check [photoAccess] first to tell the two apart).
     */
    fun latest(context: Context, sdk: Int = android.os.Build.VERSION.SDK_INT): Screenshot? {
        val query = screenshotQuery(sdk)
        val extras = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, query.selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, query.args.toTypedArray())
            putStringArray(
                ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns._ID),
            )
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED,
        )
        return try {
            context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, extras, null)?.use { c ->
                if (!c.moveToFirst()) return null
                val id = c.getLong(0)
                Screenshot(
                    uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id).toString(),
                    name = c.getString(1) ?: "截图.png",
                    size = c.getLong(2),
                    mimeType = c.getString(3),
                    addedAtMillis = c.getLong(4) * 1000,
                )
            }
        } catch (_: SecurityException) {
            null
        }
    }
}

// ---------- Copy ----------

/** 「5 分钟前」 style label; falls back to the short date after a week. */
fun formatRelativeTime(thenMillis: Long, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val seconds = (nowMillis - thenMillis) / 1000
    return when {
        seconds < 60 -> "刚刚"
        seconds < 3_600 -> "${seconds / 60} 分钟前"
        seconds < 86_400 -> "${seconds / 3_600} 小时前"
        seconds < 7 * 86_400 -> "${seconds / 86_400} 天前"
        else -> formatShortDate(thenMillis, nowMillis, zone)
    }
}

/** Toast shown when a quick upload was queued. [copiesLinks] is false when the user chose 「不复制」. */
fun quickUploadStartedMessage(count: Int, copiesLinks: Boolean): String =
    if (copiesLinks) "已开始上传 $count 个文件，完成后自动复制链接" else "已开始上传 $count 个文件"

/** 「bucket/folder/」 as shown in settings. */
fun quickTargetLabel(location: Location): String = location.bucket.name + "/" + location.prefix
