package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.internal.backup.db.BackupItemDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Brings backup.db in line with MediaStore for the configured albums. Serialized; safe to call from UI and worker. */
internal class BackupIndex(
    private val dao: BackupItemDao,
    private val scanner: MediaScanner,
    private val checkpointRoot: File,
) {
    private val mutex = Mutex()
    private val _indexing = MutableStateFlow(false)
    val indexing: StateFlow<Boolean> = _indexing.asStateFlow()

    suspend fun sync(config: BackupConfig, permissions: MediaPermissions) {
        if (!permissions.canRead || config.albumIds.isEmpty()) return
        mutex.withLock {
            _indexing.value = true
            try {
                withContext(Dispatchers.IO) {
                    val scope = BackupScope.of(config, permissions.canReadVideos)
                    // No answer from MediaStore: keep the index as it is rather than treat every photo as deleted.
                    val scanned = try {
                        scanner.scan(scope, permissions)
                    } catch (_: MediaLibraryUnavailable) {
                        return@withContext
                    }
                    val plan = BackupRules.plan(dao.index(), scanned, scope, completeListing = !permissions.partial)
                    if (plan.isEmpty) return@withContext
                    dao.apply(plan, System.currentTimeMillis())
                    // A new version or a deleted file makes an unfinished multipart upload useless.
                    (plan.resets.map { it.id } + plan.deletes).forEach { BackupCheckpoints.delete(checkpointRoot, it) }
                }
            } finally {
                _indexing.value = false
            }
        }
    }
}

/** Per-item multipart checkpoint directories: noBackupFilesDir/backup-checkpoints/<mediaId>. */
internal object BackupCheckpoints {
    fun dir(root: File, mediaId: Long) = File(root, mediaId.toString())

    fun delete(root: File, mediaId: Long) {
        runCatching { dir(root, mediaId).deleteRecursively() }
    }
}
