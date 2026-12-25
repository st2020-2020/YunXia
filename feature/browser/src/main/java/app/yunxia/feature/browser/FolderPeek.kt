package app.yunxia.feature.browser

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.data.FilePage
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.VaultUrls
import app.yunxia.core.designsystem.component.FolderCover
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** What a folder shows before it is opened: up to two photos and how much is inside. */
@Immutable
internal class FolderPeek(val covers: List<FolderCover>, val papers: Int, val caption: String)

private const val PEEK_PAGE = 100
private const val PEEK_PHOTOS = 2
private const val PEEK_PX = 320
private const val PEEK_CACHE = 120

/** The first photos in listing order. Encrypted objects are never shown on the outside of a folder. */
internal fun peekPhotos(page: FilePage): List<FileItem.File> =
    page.items.asSequence().filterIsInstance<FileItem.File>()
        .filter { it.kind == FileKind.Image && !it.encrypted }.take(PEEK_PHOTOS).toList()

/** OSS has no folder sizes. Count what the first page returned and say so when there is more. */
internal fun peekCaption(count: Int, more: Boolean): String = when {
    more -> "$count+ 项"
    count == 0 -> "空文件夹"
    else -> "$count 项"
}

internal fun photoKey(file: FileItem.File) = "${file.bucket.name}/${file.key}"

/**
 * Reads one page per folder, at most three folders at a time, and keeps the result in memory. The listing goes
 * through the shared page cache, so opening the folder afterwards shows its files at once.
 */
internal class FolderPeeks(
    private val context: Context,
    private val objects: ObjectRepository,
    private val thumbnails: ThumbnailSource,
) {
    private class Entry(val signature: String, val peek: FolderPeek)

    private val entries = object : LinkedHashMap<Location, Entry>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Location, Entry>?) = size > PEEK_CACHE
    }
    private val gate = Semaphore(3)
    private val relist = mutableSetOf<Location>()

    /** Changes when folders should be read again. */
    var generation by mutableIntStateOf(0)
        private set

    fun known(location: Location): FolderPeek? = entries[location]?.peek

    fun refresh() {
        relist += entries.keys
        generation++
    }

    suspend fun load(folder: FileItem.Folder, photos: Boolean): FolderPeek? {
        if (folder.encrypted) return null
        val location = folder.location
        val page = try {
            objects.cachedPage(location)?.takeIf { location !in relist }
                ?: gate.withPermit { objects.listPage(location, pageSize = PEEK_PAGE) }.also { relist -= location }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Offline or not allowed to list. The folder stays closed; opening it reports the reason.
            return known(location)
        }
        if (page.lockedVault != null) return null
        val files = if (photos) peekPhotos(page) else emptyList()
        val signature = "${page.items.size}:${page.nextToken != null}:" + files.joinToString { it.key + it.eTag }
        entries[location]?.takeIf { it.signature == signature }?.let { return it.peek }
        val covers = files.mapNotNull { cover(it) }
        val papers = if (covers.isEmpty()) minOf(page.items.size, 2) else 0
        val peek = FolderPeek(covers, papers, peekCaption(page.items.size, page.nextToken != null))
        // A photo that failed to load is tried again the next time the folder is shown.
        if (covers.size == files.size) entries[location] = Entry(signature, peek)
        return peek
    }

    companion object {
        private var last: Pair<Any, FolderPeeks>? = null

        /** One set of peeks per account, so a page knows its folder's photos from the page before. */
        fun shared(context: Context, objects: ObjectRepository, accountId: String, thumbnails: ThumbnailSource): FolderPeeks {
            val owner = objects to accountId
            last?.takeIf { it.first == owner }?.let { return it.second }
            return FolderPeeks(context.applicationContext, objects, thumbnails).also { last = owner to it }
        }
    }

    private suspend fun cover(file: FileItem.File): FolderCover? {
        val url = thumbnails.url(file, PEEK_PX) ?: return null
        if (VaultUrls.isDecrypted(url)) return null
        val key = thumbnails.cacheKey(file, PEEK_PX)
        val request = ImageRequest.Builder(context).data(url).size(PEEK_PX)
            .memoryCacheKey(key).diskCacheKey(key).allowHardware(false).build()
        val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image ?: return null
        return withContext(Dispatchers.Default) { FolderCover.of(image.toBitmap(), photoKey(file)) }
    }
}

/** Shows what is known at once and fills in the rest when it arrives. */
@Composable
internal fun rememberPeek(folder: FileItem.Folder, peeks: FolderPeeks?, photos: Boolean): FolderPeek? {
    if (peeks == null) return null
    var peek by remember(folder.location, peeks) { mutableStateOf(peeks.known(folder.location)) }
    LaunchedEffect(folder, peeks, photos, peeks.generation) {
        peek = peeks.load(folder, photos)
    }
    return peek
}
