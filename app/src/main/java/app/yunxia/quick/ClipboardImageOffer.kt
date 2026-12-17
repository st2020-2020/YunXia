package app.yunxia.quick

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import app.yunxia.core.data.UploadItem
import app.yunxia.feature.upload.UploadItemResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** True when any of the clip's MIME types is an image. */
internal fun isImageClip(mimeTypes: List<String>): Boolean = mimeTypes.any { it.startsWith("image/", ignoreCase = true) }

/**
 * Remembers the timestamp of the last clip that was offered, so one clipboard image is offered at most once.
 * A timestamp of 0 means the platform did not report one; such clips are never offered because they could
 * not be told apart from an already-offered clip.
 */
internal class ClipboardOfferGate(private val load: () -> Long, private val save: (Long) -> Unit) {
    fun shouldOffer(timestamp: Long): Boolean = timestamp > 0 && timestamp != load()
    fun markShown(timestamp: Long) = save(timestamp)
}

/**
 * Looks at the clipboard's type description only (no content, so no 「已读取剪贴板」 prompt) and keeps the
 * timestamp of an image clip that has not been offered yet in [pending]. The content is read by
 * [readImage] after the user taps 「上传」.
 */
internal class ClipboardImageOffer(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("clipboard_offer", Context.MODE_PRIVATE)
    private val gate = ClipboardOfferGate({ prefs.getLong(LAST_SHOWN, 0L) }, { prefs.edit { putLong(LAST_SHOWN, it) } })

    /** Timestamp of the image clip waiting to be offered; null when there is none. */
    var pending by mutableStateOf<Long?>(null)
        private set

    private val clipboard get() = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** Call when the app window gains focus (the clipboard is only visible to the focused app). */
    fun check() {
        val description = if (clipboard.hasPrimaryClip()) clipboard.primaryClipDescription else null
        val types = description?.let { d -> (0 until d.mimeTypeCount).map(d::getMimeType) }.orEmpty()
        val stamp = description?.timestamp ?: 0L
        pending = when {
            !isImageClip(types) -> null
            stamp == pending -> stamp
            gate.shouldOffer(stamp) -> stamp
            else -> null
        }
    }

    /** The banner for [stamp] has been put on screen. */
    fun markShown(stamp: Long) = gate.markShown(stamp)

    /** The banner for [stamp] is gone (tapped or dismissed). */
    fun clear(stamp: Long) {
        if (pending == stamp) pending = null
    }

    /** Reads the clipboard content. Only call after an explicit tap; blocking provider IO runs off the main thread. */
    suspend fun readImage(): UploadItem? = withContext(Dispatchers.IO) {
        val clip = clipboard.primaryClip ?: return@withContext null
        val mime = clip.description.let { d -> (0 until d.mimeTypeCount).map(d::getMimeType).firstOrNull { it.startsWith("image/") } }
        val uri = clip.items().firstNotNullOfOrNull { it.uri?.takeIf { u -> u.scheme == ContentResolver.SCHEME_CONTENT } }
            ?: return@withContext null
        UploadItemResolver.resolve(app, uri).let { if (it.mimeType == null) it.copy(mimeType = mime) else it }
    }

    private fun ClipData.items() = (0 until itemCount).map(::getItemAt)

    private companion object {
        const val LAST_SHOWN = "lastShownTimestamp"
    }
}
