package app.yunxia.core.data

import app.yunxia.core.data.internal.account.AccountsDoc
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.BucketRefDto
import app.yunxia.core.data.internal.store.LocationDto
import app.yunxia.core.data.internal.store.PrefsStore
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.oss.BucketRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.IOException

data class ReadingProgress(val page: Int = 1, val fraction: Float = 0f, val eTag: String? = null)

data class RecentFile(val bucket: BucketRef, val key: String, val position: ReadingProgress? = null) {
    val name get() = key.substringAfterLast('/')
    val parent get() = Location(bucket, key.take(key.lastIndexOf('/') + 1))
}

/** An account's visible history. Pausing hides saved visits without erasing them. */
@ConsistentCopyVisibility
data class VisitHistory internal constructor(
    val enabled: Boolean = true,
    val files: List<RecentFile> = emptyList(),
    val directories: List<Location> = emptyList(),
    val queries: List<String> = emptyList(),
    val selectedSpace: BucketRef? = null,
    val lastUpload: Location? = null,
    private val lastLocations: List<Location> = emptyList(),
    val hasRecords: Boolean = false,
    val saveFailed: Boolean = false,
) {
    fun progress(bucket: BucketRef, key: String): ReadingProgress? =
        if (enabled) files.firstOrNull { it.bucket == bucket && it.key == key }?.position else null

    fun lastLocation(bucket: BucketRef): Location =
        lastLocations.firstOrNull { it.bucket == bucket } ?: Location(bucket)
}

@Serializable
internal data class ReadFileDto(
    val bucket: BucketRefDto,
    val key: String,
    val page: Int? = null,
    val fraction: Float = 0f,
    val eTag: String? = null,
) {
    fun model() = RecentFile(bucket.toModel(), key, page?.let { ReadingProgress(it, fraction, eTag) })
}

@Serializable
internal data class HistoryDoc(
    val enabled: Boolean = true,
    val files: List<ReadFileDto> = emptyList(),
    val directories: List<LocationDto> = emptyList(),
    val queries: List<String> = emptyList(),
    val space: BucketRefDto? = null,
    val upload: LocationDto? = null,
    val lastLocations: List<LocationDto> = emptyList(),
) {
    fun visible() = VisitHistory(
        enabled = enabled,
        files = if (enabled) files.map { it.model() } else emptyList(),
        directories = if (enabled) directories.map { it.toModel() } else emptyList(),
        queries = if (enabled) queries else emptyList(),
        selectedSpace = space?.toModel(),
        lastUpload = if (enabled) upload?.toModel() else null,
        lastLocations = if (enabled) lastLocations.map { it.toModel() } else emptyList(),
        hasRecords = upload != null || files.isNotEmpty() || directories.isNotEmpty() || queries.isNotEmpty() ||
            lastLocations.any { it.prefix.isNotEmpty() },
    )

    fun encode(): String = AppJson.encodeToString(serializer(), this)

    companion object {
        fun decode(raw: String?) = raw?.let {
            runCatching { AppJson.decodeFromString(serializer(), it) }.getOrNull()
        } ?: HistoryDoc()
    }
}

/**
 * Changes are visible synchronously (including the last scroll before leaving a reader).
 * One conflated writer per account runs in the application scope, outside the UI lifetime.
 */
class HistoryRepository internal constructor(
    private val store: PrefsStore? = null,
    private val scope: CoroutineScope? = null,
) {
    private class Entry(var doc: HistoryDoc) {
        val visible = MutableStateFlow(doc.visible())
        val pending = Channel<HistoryDoc>(Channel.CONFLATED)
        var writer: Job? = null
    }

    private val entries = mutableMapOf<String, Entry>()

    /**
     * True for locations and files inside an encrypted vault (0.7). Their plaintext names are never written to
     * the history; set by the data graph.
     */
    @Volatile
    internal var isPrivate: (accountId: String, bucket: BucketRef, keyOrPrefix: String) -> Boolean = { _, _, _ -> false }
    private val removed = mutableSetOf<String>()

    private fun entry(id: String) = entries.getOrPut(id) {
        val key = PrefsStore.historyKey(id)
        val entry = Entry(HistoryDoc.decode(store?.initial?.get(key)))
        if (store != null) entry.writer = checkNotNull(scope).launch {
            for (doc in entry.pending) {
                try {
                    val json = doc.encode()
                    store.edit { prefs ->
                        // Account deletion and this check use the same atomic DataStore transaction.
                        val accounts = prefs[PrefsStore.ACCOUNTS]?.let { AppJson.decodeFromString(AccountsDoc.serializer(), it) }
                        if (accounts?.accounts?.any { it.id == id } == true) prefs[key] = json
                    }
                } catch (_: IOException) {
                    synchronized(this@HistoryRepository) {
                        if (entry.doc === doc) entry.visible.value = doc.visible().copy(saveFailed = true)
                    }
                }
            }
        }
        entry
    }

    @Synchronized
    fun observe(accountId: String): StateFlow<VisitHistory> =
        if (accountId in removed) MutableStateFlow(VisitHistory(enabled = false))
        else entry(accountId).visible.asStateFlow()

    @Synchronized
    internal fun forget(accountId: String) {
        removed += accountId
        entries.remove(accountId)?.run {
            writer?.cancel()
            pending.close()
            visible.value = VisitHistory(enabled = false)
        }
    }

    @Synchronized
    private fun update(accountId: String, evenIfPaused: Boolean = false, change: (HistoryDoc) -> HistoryDoc) {
        if (accountId in removed || accountId.isBlank()) return
        val e = entry(accountId)
        if (!evenIfPaused && !e.doc.enabled) return
        val next = change(e.doc)
        if (e.doc == next && !e.visible.value.saveFailed) return
        e.doc = next
        e.visible.value = next.visible()
        e.pending.trySend(next)
    }

    fun setEnabled(accountId: String, enabled: Boolean) =
        update(accountId, true) { it.copy(enabled = enabled) }

    fun clear(accountId: String, searchOnly: Boolean = false) = update(accountId, true) {
        if (searchOnly) it.copy(queries = emptyList()) else HistoryDoc(enabled = it.enabled, space = it.space)
    }

    fun rememberQuery(accountId: String, query: String) {
        val text = query.trim().take(160)
        if (text.isNotEmpty()) update(accountId) { it.copy(queries = it.queries.prepend(text, 8)) }
    }

    /** The explicitly selected space is a preference, separate from the optional record of paths. */
    fun selectSpace(accountId: String, bucket: BucketRef) =
        update(accountId, true) { it.copy(space = bucket.toDto()) }

    fun openDirectory(accountId: String, location: Location) {
        if (isPrivate(accountId, location.bucket, location.prefix)) return
        update(accountId) { it.visit(location.toDto()) }
    }

    /** Called once the batch is committed, never on opening or dismissing the confirmation sheet. */
    fun rememberUpload(accountId: String, location: Location) {
        val hidden = isPrivate(accountId, location.bucket, location.prefix)
        update(accountId, true) {
            val dto = location.toDto()
            val selected = it.copy(space = dto.bucket)
            if (it.enabled && !hidden) selected.visit(dto).copy(upload = dto) else selected
        }
    }

    private fun HistoryDoc.visit(dto: LocationDto) = copy(
        directories = if (dto.prefix.isEmpty()) directories else directories.prepend(dto, 6),
        lastLocations = (listOf(dto) + lastLocations.filterNot { it.bucket == dto.bucket }).take(24),
    )

    fun openFile(accountId: String, bucket: BucketRef, key: String) {
        if (isPrivate(accountId, bucket, key)) return
        recordFile(accountId, bucket, key)
    }

    private fun recordFile(accountId: String, bucket: BucketRef, key: String) = update(accountId) {
        val ref = bucket.toDto()
        val file = it.files.firstOrNull { file -> file.bucket == ref && file.key == key } ?: ReadFileDto(ref, key)
        it.copy(files = it.files.prepend(file, 40))
    }

    fun saveProgress(accountId: String, bucket: BucketRef, key: String, progress: ReadingProgress) =
        update(accountId) { doc ->
            // A late scroll callback must never resurrect a cleared or evicted file.
            val ref = bucket.toDto()
            doc.copy(files = doc.files.map {
                if (it.bucket != ref || it.key != key) it else it.copy(
                    page = progress.page.coerceAtLeast(1),
                    fraction = progress.fraction.takeIf { value -> value.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
                    eTag = progress.eTag,
                )
            })
        }

    private fun <T> List<T>.prepend(value: T, limit: Int): List<T> =
        (listOf(value) + filterNot { it == value }).take(limit)
}
