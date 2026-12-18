package app.yunxia.core.data.internal.backup

import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import app.yunxia.core.data.AppException
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.Location
import app.yunxia.core.data.UiError
import app.yunxia.core.data.internal.account.AccountRepositoryImpl
import app.yunxia.core.data.internal.backup.db.BackupItemDao
import app.yunxia.core.data.internal.backup.db.BackupItemEntity
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.UiErrorDto
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.oss.OssGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZoneId

/**
 * One backup run: refresh the index, then upload pending items one at a time (gentle on battery and
 * bandwidth), rescanning before finishing so photos taken meanwhile are included. Stopping (pause,
 * constraints, system) cancels the coroutine; rows stay Pending and multipart checkpoints are kept.
 */
internal class BackupEngine(
    private val store: BackupStore,
    private val dao: BackupItemDao,
    private val scanner: MediaScanner,
    private val index: BackupIndex,
    private val accounts: AccountRepositoryImpl,
    private val notifier: BackupNotifier,
    private val checkpointRoot: File,
    /** Shared with the repository: results of a run never land after its target was switched. */
    private val guard: TargetGuard,
    private val device: () -> DeviceConditions,
    private val onPermissions: (MediaPermissions) -> Unit,
    private val inVault: suspend (accountId: String, location: Location) -> Boolean = { _, _ -> false },
) {
    // REPLACE may start the next worker before the cancelled one has unwound.
    private val runLock = Mutex()
    private val _progress = MutableStateFlow(RunProgress())
    val progress: StateFlow<RunProgress> = _progress.asStateFlow()
    private var lastNotified = 0L

    suspend fun run(worker: CoroutineWorker): ListenableWorker.Result = runLock.withLock {
        val config = store.config.value
        val runtime = store.runtime.value
        if (!config.enabled || !config.configured || runtime.paused || runtime.attention != null) {
            return@withLock ListenableWorker.Result.success()
        }
        val permissions = scanner.permissions().also(onPermissions)
        if (!permissions.canRead) return@withLock ListenableWorker.Result.success()
        val accountId = requireNotNull(config.accountId)
        // A vault was set up at (or around) the target after backup was configured: not supported in 0.7.0.
        val targetInVault = try {
            inVault(accountId, requireNotNull(config.location))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false // e.g. offline: the uploads below fail and retry the same way
        }
        if (targetInVault) {
            guard.record(config) { needsAttention(BackupRepositoryImpl.BACKUP_TO_VAULT, accountId) }
            return@withLock ListenableWorker.Result.success()
        }
        try {
            // Every media change anywhere wakes a run; most find nothing new. Only show the notification
            // (and ask for a foreground service) once there is something to upload.
            _progress.value = RunProgress(active = true, scanning = true)
            index.sync(config, permissions)
            val scope = BackupScope.of(config, permissions.canReadVideos)
            if (dao.pending(scope.albumIds.toList(), scope.kindNames, scope.minAddedMillis).isEmpty()) {
                store.updateRuntime { it.copy(lastCompletedAtMillis = now()) }
                return@withLock ListenableWorker.Result.success()
            }
            publish(RunProgress(active = true, scanning = true), force = true)
            startForeground(worker)
            val lease = try {
                accounts.pool.acquire(accountId)
            } catch (e: AppException) {
                // Not when the target was switched meanwhile (e.g. its account was removed): that set its own message.
                guard.record(config) { needsAttention(e.error, accountId) }
                return@withLock ListenableWorker.Result.success()
            }
            lease.use { uploadPending(config, permissions, it.gateway) }
        } finally {
            withContext(NonCancellable) {
                _progress.value = RunProgress()
                notifier.cancel()
            }
        }
    }

    private suspend fun uploadPending(config: BackupConfig, permissions: MediaPermissions, gw: OssGateway): ListenableWorker.Result {
        val accountId = requireNotNull(config.accountId)
        val location = requireNotNull(config.location)
        val prefix = BackupKeys.normalizePrefix(location.prefix)
        val scope = BackupScope.of(config, permissions.canReadVideos)
        val albums = scope.albumIds.toList()
        val ctx = ErrorContext(bucket = location.bucket.name, path = prefix, action = "oss:PutObject")
        val zone = ZoneId.systemDefault()

        val attempted = HashSet<Long>()
        var retryLater = false
        var consecutiveRetries = 0

        for (pass in 0 until MAX_PASSES) {
            val batch = dao.pending(albums, scope.kindNames, scope.minAddedMillis).filter { it.mediaId !in attempted }
            if (batch.isEmpty()) break
            val total = attempted.size + batch.size
            for (row in batch) {
                currentCoroutineContext().ensureActive()
                // Paused: stop cleanly (rows stay Pending). Throwing CancellationException here would be a
                // self-cancellation, which WorkManager records as a failed run.
                if (store.runtime.value.paused) return ListenableWorker.Result.success()
                publish(RunProgress(active = true, done = attempted.size, total = total, currentName = row.displayName))
                attempted += row.mediaId
                val uri = scanner.uploadUri(row.toMediaItem(), permissions)
                val outcome = try {
                    val key = backUpOne(row, config, prefix, zone, uri, gw)
                    // The target may have been switched while this item uploaded: then backup.db was reset and
                    // this result belongs to the old target. Stop; the repository already scheduled a new run.
                    if (!guard.record(config) { dao.markDone(row.mediaId, key, now()) }) return ListenableWorker.Result.success()
                    BackupCheckpoints.delete(checkpointRoot, row.mediaId)
                    consecutiveRetries = 0
                    continue
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    // The gateway may surface a stop as its own "cancelled" error: never count that as a failure.
                    if (!currentCoroutineContext().isActive) throw CancellationException("备份已停止")
                    BackupRules.classify(t, ctx) { isReadable(uri) }
                }
                // Written under the guard: a result for a target the user just switched away from is dropped.
                var stop: ListenableWorker.Result? = null
                val sameTarget = guard.record(config) {
                    when (outcome) {
                        ItemOutcome.Vanished -> dao.markAttempt(row.mediaId, ItemStatus.Skipped, row.attempts, null, now())
                        is ItemOutcome.Failed -> dao.markAttempt(row.mediaId, ItemStatus.Failed, row.attempts + 1, json(outcome.error), now())
                        is ItemOutcome.Retry -> {
                            val next = BackupRules.afterRetryableError(row.attempts)
                            dao.markAttempt(row.mediaId, next.status, next.attempts, json(outcome.error), now())
                            if (next.status == ItemStatus.Pending) retryLater = true
                            // A dead network or an outage fails every file: back off instead of burning attempts.
                            if (++consecutiveRetries >= MAX_CONSECUTIVE_RETRIES || !device().online) {
                                stop = ListenableWorker.Result.retry()
                            }
                        }
                        is ItemOutcome.StopRun -> {
                            needsAttention(outcome.error, accountId)
                            stop = ListenableWorker.Result.success()
                        }
                        is ItemOutcome.LocalAccessDenied -> {
                            val current = scanner.permissions().also(onPermissions)
                            if (!current.canRead) {
                                stop = ListenableWorker.Result.success()
                            } else {
                                dao.markAttempt(row.mediaId, ItemStatus.Failed, row.attempts + 1, json(outcome.error), now())
                            }
                        }
                    }
                }
                if (!sameTarget) return ListenableWorker.Result.success()
                stop?.let { return it }
            }
            // Photos taken while this pass uploaded.
            publish(RunProgress(active = true, scanning = true, done = attempted.size, total = attempted.size))
            index.sync(config, permissions)
        }
        if (retryLater) return ListenableWorker.Result.retry()
        store.updateRuntime { it.copy(lastCompletedAtMillis = now()) }
        return ListenableWorker.Result.success()
    }

    /** Returns the object key the item is (now) stored under. */
    private suspend fun backUpOne(
        row: BackupItemEntity, config: BackupConfig, prefix: String, zone: ZoneId,
        uri: android.net.Uri, gw: OssGateway,
    ): String {
        val item = row.toMediaItem()
        // The bytes the SDK uploads are the file's actual length, which can differ from a stale MediaStore SIZE.
        // Comparing the cloud copy with SIZE would then upload a duplicate "name (2)" after a reinstall.
        // Opening it also tells a deleted photo (FileNotFoundException) apart from a network error.
        val measured = withContext(Dispatchers.IO) { scanner.lengthOf(uri) }
        // Some providers report SIZE 0; never upload an empty object in place of a photo.
        val size = if (measured > 0) measured else item.size
        if (size <= 0) throw java.io.FileNotFoundException("无法读取 ${item.displayName} 的大小")
        val remote = OssRemoteTarget(
            gateway = gw,
            bucket = requireNotNull(config.location).bucket,
            source = uri,
            size = size,
            contentType = item.mimeType,
            storageClass = config.storageClass,
            checkpointDir = BackupCheckpoints.dir(checkpointRoot, item.id).apply { mkdirs() },
            onProgress = { _, _ -> },
        )
        return BackupUploader.backUp({ n -> BackupKeys.key(prefix, config.layout, item, n, zone) }, size, remote).key
    }

    private suspend fun needsAttention(error: UiError, accountId: String) {
        store.updateRuntime { it.copy(attention = error, attentionGeneration = accounts.record(accountId)?.generation) }
    }

    private suspend fun startForeground(worker: CoroutineWorker) {
        try {
            worker.setForeground(notifier.foregroundInfo(_progress.value))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // Background foreground-service start not allowed (Android 12+): keep going; the notification is posted directly.
        }
    }

    private fun publish(p: RunProgress, force: Boolean = false) {
        _progress.value = p
        val t = System.currentTimeMillis()
        if (force || t - lastNotified >= 1000) {
            lastNotified = t
            notifier.update(p)
        }
    }

    /** Whether the photo can still be opened (an SDK read error does not prove it was deleted). Rare path. */
    private fun isReadable(uri: android.net.Uri): Boolean = runCatching { scanner.lengthOf(uri) }.isSuccess

    private fun json(e: UiError) = AppJson.encodeToString(UiErrorDto.serializer(), e.toDto())
    private fun now() = System.currentTimeMillis()

    private companion object {
        /** Upload, rescan, upload…: bounds a run while photos keep arriving. */
        const val MAX_PASSES = 20
        const val MAX_CONSECUTIVE_RETRIES = 3
    }
}
