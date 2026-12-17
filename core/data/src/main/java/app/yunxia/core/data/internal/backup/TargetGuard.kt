package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.BackupConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps per-item results of a run consistent with a change of destination. A run records its results for the
 * target it started with; switching the target resets backup.db. Without this, an upload to the old target that
 * finishes just after the reset would be recorded as backed up, and the item would never reach the new target.
 */
internal class TargetGuard(private val current: () -> BackupConfig) {
    private val lock = Mutex()

    /** Runs [change] (new target in the config + reset of backup.db) with no item result being written meanwhile. */
    suspend fun <T> switchTarget(change: suspend () -> T): T = lock.withLock { change() }

    /**
     * Writes an item result of a run that started with [runConfig], unless the target changed since.
     * Returns false (nothing written) when it did: the run must stop.
     */
    suspend fun record(runConfig: BackupConfig, write: suspend () -> Unit): Boolean = lock.withLock {
        if (!BackupRules.sameTarget(current(), runConfig)) return@withLock false
        write()
        true
    }
}
