package app.yunxia.core.data.internal.backup

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.room.Room
import androidx.work.ExistingWorkPolicy
import app.yunxia.core.data.AppException
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.Location
import app.yunxia.core.data.BackupEstimate
import app.yunxia.core.data.BackupFailure
import app.yunxia.core.data.BackupRepository
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.MediaAlbum
import app.yunxia.core.data.UiError
import app.yunxia.core.data.internal.account.AccountRepositoryImpl
import app.yunxia.core.data.internal.backup.db.BackupDatabase
import app.yunxia.core.data.internal.error.VaultErrors
import app.yunxia.core.data.internal.error.appError
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.UiErrorDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Photo & video backup (0.6). Device-wide: one config, one state database (backup.db, separate from
 * the transfers database), one set of unique works. Never deletes local media or cloud objects.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class BackupRepositoryImpl(
    private val context: Context,
    private val accounts: AccountRepositoryImpl,
    private val scope: CoroutineScope,
    /** True when the location is inside an encrypted vault of that account (not a backup target in 0.7.0). */
    private val inVault: suspend (accountId: String, location: Location) -> Boolean = { _, _ -> false },
) : BackupRepository {

    private val store = BackupStore(context)
    private val dao = Room.databaseBuilder(context, BackupDatabase::class.java, "backup.db").build().items()
    private val scanner = MediaScanner(context)
    private val checkpointRoot = File(context.noBackupFilesDir, "backup-checkpoints")
    private val index = BackupIndex(dao, scanner, checkpointRoot)
    private val device = DeviceMonitor(context)
    private val permissions = MutableStateFlow(scanner.permissions())
    /** Serializes user actions so config, runtime flags and scheduling never interleave. */
    private val control = Mutex()
    private var indexJob: Job? = null
    /** Orders a target switch (config + reset of backup.db) against results of a run on the old target. */
    private val guard = TargetGuard { store.config.value }

    val notifier = BackupNotifier(context)
    val scheduler = BackupScheduler(context)
    val engine = BackupEngine(
        store, dao, scanner, index, accounts, notifier, checkpointRoot, guard,
        device = { device.state.value },
        onPermissions = { permissions.value = it },
        inVault = inVault,
    )

    override val config: StateFlow<BackupConfig> = store.config

    private val scopeFlow: Flow<BackupScope> = combine(store.config, permissions) { c, p -> BackupScope.of(c, p.canReadVideos) }
        .distinctUntilChanged()

    private val counts: Flow<BackupCounts> = scopeFlow.flatMapLatest { s ->
        dao.observeCounts(s.albumIds.toList(), s.kindNames, s.minAddedMillis)
            .map { BackupCounts(it.done, it.pending, it.pendingBytes, it.failed) }
    }

    override val status: StateFlow<BackupStatus> = combine(
        combine(store.config, store.runtime, permissions, ::Triple),
        counts.onStart { emit(BackupCounts()) },
        combine(scheduler.runRunning().onStart { emit(false) }, engine.progress, index.indexing, ::Triple),
        device.state,
    ) { (config, runtime, perms), counts, (running, progress, indexing), conditions ->
        BackupStatusDeriver.derive(
            StatusInputs(
                config = config, permissions = perms, attention = runtime.attention, paused = runtime.paused,
                workRunning = running, counts = counts, progress = progress, indexing = indexing,
                device = conditions, lastCompletedAtMillis = runtime.lastCompletedAtMillis,
            ),
        )
    }.stateIn(scope, SharingStarted.Eagerly, initialStatus())

    override val failures: Flow<List<BackupFailure>> = scopeFlow.flatMapLatest { s ->
        dao.observeFailures(s.albumIds.toList(), s.kindNames, s.minAddedMillis)
    }.map { rows ->
        rows.map { BackupFailure(it.mediaId, it.displayName, decodeError(it.lastError), it.attempts, it.updatedAt) }
    }

    init {
        scope.launch {
            clearStaleAttention()
            // Re-register triggers after an app update or reboot; KEEP leaves a waiting run alone.
            if (isActive()) scheduler.activate(store.config.value, ExistingWorkPolicy.KEEP)
            refreshIndex()
        }
        scope.launch {
            // Credentials fixed in 账号管理 → the stopped backup may continue.
            merge(accounts.accounts, accounts.session).collect { clearStaleAttention() }
        }
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = refreshPermissions()
        }
        val register = { ProcessLifecycleOwner.get().lifecycle.addObserver(observer) }
        if (Looper.myLooper() == Looper.getMainLooper()) register() else Handler(Looper.getMainLooper()).post { register() }
    }

    // ---------- BackupRepository ----------

    override suspend fun updateConfig(transform: (BackupConfig) -> BackupConfig) = control.withLock {
        val old = store.config.value
        val new = transform(old).let { c -> c.copy(location = c.location?.let { it.copy(prefix = BackupKeys.normalizePrefix(it.prefix)) }) }
        val accountId = new.accountId
        if (accountId != null && accounts.record(accountId) == null) {
            throw appError(ErrorKind.NotFound, "备份目标账号不存在", "这个账号可能已被删除。请重新选择备份到的账号和文件夹。")
        }
        if (new == old) return@withLock
        val targetChanged = !BackupRules.sameTarget(old, new)
        val location = new.location
        if (targetChanged && accountId != null && location != null && inVault(accountId, location)) {
            throw AppException(BACKUP_TO_VAULT)
        }
        if (targetChanged) {
            // What is recorded as done refers to the old destination; HEAD dedupe re-confirms it at the new one.
            // A run on the old target may still be finishing an upload: the guard makes sure its result is
            // either written before the reset (and reset with the rest) or dropped.
            scheduler.cancelRun()
            guard.switchTarget {
                store.updateConfig { new }
                withContext(Dispatchers.IO) {
                    dao.resetAll(System.currentTimeMillis())
                    checkpointRoot.deleteRecursively()
                }
            }
        } else {
            store.updateConfig { new }
        }
        // Turning backup off by hand also forgets a stop reason: an Off status that still carries an error
        // then always means the app turned it off (target account removed), which the page explains.
        if (targetChanged || new.enabled != old.enabled) {
            store.updateRuntime { it.copy(attention = null, attentionGeneration = null) }
        }
        applySchedule(ExistingWorkPolicy.REPLACE)
        refreshIndex()
    }

    override suspend fun albums(): List<MediaAlbum> = withContext(Dispatchers.IO) {
        scanner.albums(readPermissions())
    }

    override suspend fun estimate(config: BackupConfig): BackupEstimate = withContext(Dispatchers.IO) {
        val perms = readPermissions()
        if (!perms.canRead) return@withContext BackupEstimate(0, 0)
        val scope = BackupScope.of(config, perms.canReadVideos)
        val items = scanner.scan(scope, perms)
        // Done rows describe the current destination only.
        val done = if (BackupRules.sameTarget(config, store.config.value)) {
            dao.doneIdentities().associate { it.mediaId to MediaIdentity(it.dateModified, it.size) }
        } else emptyMap()
        BackupRules.estimate(items, scope, done)
    }

    override fun backupNow() {
        scope.launch {
            control.withLock {
                store.updateRuntime { it.copy(paused = false, attention = null, attentionGeneration = null) }
                applySchedule(ExistingWorkPolicy.REPLACE)
            }
        }
    }

    override suspend fun pause() = control.withLock {
        store.updateRuntime { it.copy(paused = true) }
        scheduler.cancelAll()
    }

    override suspend fun resume() = control.withLock {
        store.updateRuntime { it.copy(paused = false) }
        applySchedule(ExistingWorkPolicy.REPLACE)
    }

    override suspend fun retryFailed() = control.withLock {
        withContext(Dispatchers.IO) { dao.resetFailed(System.currentTimeMillis()) }
        store.updateRuntime { it.copy(attention = null, attentionGeneration = null) }
        applySchedule(ExistingWorkPolicy.REPLACE)
    }

    override fun refreshPermissions() {
        val before = permissions.value
        val now = scanner.permissions()
        permissions.value = now
        if (now.canRead && (!before.canRead || before.partial != now.partial || before.canReadVideos != now.canReadVideos)) {
            scope.launch {
                refreshIndex()
                if (isActive()) scheduler.requestRun(store.config.value)
            }
        }
    }

    // ---------- engine & graph hooks ----------

    fun isActive(): Boolean {
        val c = store.config.value
        return c.enabled && c.configured && !store.runtime.value.paused
    }

    /** A media change or the periodic safety net fired. */
    suspend fun onTrigger() {
        clearStaleAttention()
        if (isActive() && store.runtime.value.attention == null) {
            scheduler.requestRun(store.config.value)
        }
    }

    /** The target account was deleted: turn backup off, forget the destination and say why (status.error). */
    suspend fun onAccountRemoved(accountId: String) {
        control.withLock { forgetTarget(accountId) }
    }

    private suspend fun forgetTarget(accountId: String) {
        if (store.config.value.accountId != accountId) return
        scheduler.cancelAll()
        guard.switchTarget {
            store.updateConfig { it.copy(enabled = false, accountId = null, location = null) }
            withContext(Dispatchers.IO) {
                dao.resetAll(System.currentTimeMillis())
                checkpointRoot.deleteRecursively()
            }
        }
        store.updateRuntime { it.copy(attention = ACCOUNT_REMOVED, attentionGeneration = null) }
    }

    // ---------- helpers ----------

    /** Until backup.db has answered, an enabled backup reads as Scanning rather than "0 backed up". */
    private fun initialStatus(): BackupStatus {
        val runtime = store.runtime.value
        return BackupStatusDeriver.derive(
            StatusInputs(
                config = store.config.value, permissions = permissions.value, attention = runtime.attention,
                paused = runtime.paused, workRunning = false, counts = BackupCounts(), progress = RunProgress(),
                indexing = true, device = device.state.value, lastCompletedAtMillis = runtime.lastCompletedAtMillis,
            ),
        )
    }

    private suspend fun applySchedule(run: ExistingWorkPolicy) {
        if (isActive()) scheduler.activate(store.config.value, run) else scheduler.cancelAll()
    }

    /** Clears an account-level stop once the target account's credentials changed since it was recorded. */
    private suspend fun clearStaleAttention() {
        val runtime = store.runtime.value
        val recordedAt = runtime.attentionGeneration ?: return
        val accountId = store.config.value.accountId ?: return
        val generation = accounts.record(accountId)?.generation ?: return
        if (runtime.attention == null || generation == recordedAt) return
        store.updateRuntime { it.copy(attention = null, attentionGeneration = null) }
        if (isActive()) scheduler.enqueueRun(store.config.value, ExistingWorkPolicy.REPLACE)
    }

    /** Refreshes the counts shown in the UI without waiting for the worker's constraints. */
    private fun refreshIndex() {
        val config = store.config.value
        if (!config.enabled) return
        indexJob?.cancel()
        indexJob = scope.launch { runCatching { index.sync(config, permissions.value) } }
    }

    private fun readPermissions(): MediaPermissions = scanner.permissions().also { permissions.value = it }

    private fun decodeError(json: String?): UiError = json?.let {
        runCatching { AppJson.decodeFromString(UiErrorDto.serializer(), it).toModel() }.getOrNull()
    } ?: UNKNOWN_FAILURE

    companion object {
        val BACKUP_TO_VAULT = VaultErrors.notSupported(
            "相册备份暂不支持保险箱",
            "后续版本将支持把照片加密备份到保险箱。现在请选择保险箱以外的文件夹。",
        )

        val ACCOUNT_REMOVED = UiError(
            kind = ErrorKind.NotFound,
            title = "备份目标账号已删除",
            message = "请重新选择备份到的账号和文件夹。已经备份到云端的文件不受影响。",
        )

        private val UNKNOWN_FAILURE = UiError(
            kind = ErrorKind.Unknown,
            title = "备份失败",
            message = "这个文件没有备份成功，原因未知。请稍后重试。",
            retryable = true,
        )
    }
}
