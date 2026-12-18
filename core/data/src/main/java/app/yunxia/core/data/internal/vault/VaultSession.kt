package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.VaultKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * In-memory unlock state. A process starts with every vault locked. While unlocked, the session owns the
 * vault's [VaultKeys] and name cipher; [lock] destroys the keys. Users of keys never get the session's own
 * instance (see [copyKeys]): a lock in the middle of an upload must not zero the key it is encrypting with.
 */
internal class VaultSession(private val namesFor: (VaultRecord, VaultKeys) -> VaultNames) {
    /** [raw]: plain objects seen in this vault while unlocked (see [RawIndex]). */
    private class Open(val keys: VaultKeys, val names: VaultNames, val raw: RawIndex = RawIndex())

    private val open = HashMap<String, Open>()
    private val _unlocked = MutableStateFlow<Set<String>>(emptySet())
    val unlocked: StateFlow<Set<String>> = _unlocked.asStateFlow()

    /** Takes ownership of [keys]. */
    @Synchronized
    fun unlock(record: VaultRecord, keys: VaultKeys) {
        open.remove(record.id)?.keys?.destroy()
        open[record.id] = Open(keys, namesFor(record, keys))
        _unlocked.value = open.keys.toSet()
    }

    @Synchronized
    fun isUnlocked(id: String) = id in open

    /** Name cipher of an unlocked vault; null while locked. */
    @Synchronized
    fun names(id: String): VaultNames? = open[id]?.names

    /** Path mapping of an unlocked vault, sharing the session's [RawIndex]; null while locked. */
    @Synchronized
    fun paths(record: VaultRecord): VaultPaths? = open[record.id]?.let { VaultPaths(record.rootPrefix, it.names, it.raw) }

    /** An independent copy of the keys of an unlocked vault (the caller destroys it), or null while locked. */
    @Synchronized
    fun copyKeys(id: String): VaultKeys? {
        val keys = open[id]?.keys ?: return null
        val bytes = keys.toBytes()
        return try {
            VaultKeys.fromBytes(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** Returns true when the vault was unlocked. */
    @Synchronized
    fun lock(id: String): Boolean {
        val removed = open.remove(id) ?: return false
        removed.keys.destroy()
        _unlocked.value = open.keys.toSet()
        return true
    }

    @Synchronized
    fun unlockedIds(): List<String> = open.keys.toList()
}

/** Delay before vaults lock after the app went to the background; null = never. */
internal fun autoLockDelayMillis(minutes: Int): Long? = if (minutes < 0) null else minutes * 60_000L

/**
 * Locks every vault [autoLockDelayMillis] after the app goes to the background; coming back cancels it.
 * Driven by ProcessLifecycleOwner in the app, by direct calls in tests.
 *
 * The timer alone is not enough: a cached (frozen) process and a sleeping device don't advance coroutine delays,
 * so the time spent in the background is also measured with [now] (elapsedRealtime in the app, which counts deep
 * sleep) and checked when the app comes back, before the cancelled timer could have fired.
 */
internal class AutoLocker(
    private val scope: CoroutineScope,
    private val minutes: () -> Int,
    private val now: () -> Long = System::currentTimeMillis,
    private val lockAll: () -> Unit,
) {
    private var pending: Job? = null
    /** When the app went to the background and the delay that applied then; null while in the foreground. */
    private var backgroundAt: Long? = null
    private var backgroundDelay: Long? = null

    @Synchronized
    fun onBackground() {
        pending?.cancel()
        pending = null
        val delayMillis = autoLockDelayMillis(minutes())
        backgroundAt = now()
        backgroundDelay = delayMillis
        if (delayMillis == null) return
        if (delayMillis == 0L) {
            lockAll()
            return
        }
        pending = scope.launch {
            delay(delayMillis)
            lockAll()
        }
    }

    @Synchronized
    fun onForeground() {
        pending?.cancel()
        pending = null
        val at = backgroundAt
        val delayMillis = backgroundDelay
        backgroundAt = null
        backgroundDelay = null
        if (at != null && delayMillis != null && now() - at >= delayMillis) lockAll()
    }
}
