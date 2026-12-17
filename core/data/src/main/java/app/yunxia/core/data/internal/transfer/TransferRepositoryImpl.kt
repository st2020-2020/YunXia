package app.yunxia.core.data.internal.transfer

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.HistoryRepository
import app.yunxia.core.data.ConflictPolicy
import app.yunxia.core.data.Location
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferRepository
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.TransferTask
import app.yunxia.core.data.UploadItem
import app.yunxia.core.data.UploadOptions
import app.yunxia.core.data.internal.DownloadPolicy
import app.yunxia.core.data.internal.UploadNaming
import app.yunxia.core.data.internal.account.AccountRepositoryImpl
import app.yunxia.core.data.internal.error.appError
import app.yunxia.core.data.internal.objects.BackgroundOps
import app.yunxia.core.data.internal.objects.CopySpec
import app.yunxia.core.data.internal.objects.nameOf
import app.yunxia.core.data.internal.objects.parentPrefixOf
import app.yunxia.core.data.internal.settings.SettingsRepositoryImpl
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.UiErrorDto
import app.yunxia.core.data.internal.store.UploadOptionsDto
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.data.internal.transfer.db.TransferDao
import app.yunxia.core.data.internal.transfer.db.TransferEntity
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.StorageClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
internal data class UploadPayload(
    val targetPrefix: String,
    val baseName: String,
    val options: UploadOptionsDto,
    /** Part of a quick-upload batch: links are copied once for the whole batch and announced in a notification. */
    val quick: Boolean = false,
)

internal fun TransferEntity.uploadPayload(): UploadPayload? {
    if (direction != TransferDirection.Upload.name) return null
    return payloadJson?.let { runCatching { AppJson.decodeFromString(UploadPayload.serializer(), it) }.getOrNull() }
}

internal fun TransferEntity.isQuickUpload(): Boolean = uploadPayload()?.quick == true

@Serializable
internal data class DeletePayload(val keys: List<String>, val prefixes: List<String>)

@Serializable
internal data class CopySpecDto(val sourceKey: String, val targetKey: String)

@Serializable
internal data class CopyPayload(
    val specs: List<CopySpecDto>,
    val deleteSource: Boolean,
    val readyToDelete: Boolean = false,
    val keptBoth: Boolean = false,
)

internal fun TransferEntity.copyPayload(): CopyPayload? {
    if (direction != "Copy" && direction != "Move" && direction != "Rename") return null
    return payloadJson?.let { runCatching { AppJson.decodeFromString(CopyPayload.serializer(), it) }.getOrNull() }
}

private val FINISHED = listOf(TransferStatus.Completed, TransferStatus.Cancelled, TransferStatus.Failed).map { it.name }

internal val ACTIVE = listOf(TransferStatus.Queued, TransferStatus.Running, TransferStatus.WaitingForWifi).map { it.name }

internal class TransferRepositoryImpl(
    private val context: Context,
    val dao: TransferDao,
    private val accounts: AccountRepositoryImpl,
    private val settings: SettingsRepositoryImpl,
    private val history: HistoryRepository,
    scope: CoroutineScope,
) : TransferRepository, BackgroundOps {

    private val workManager by lazy { WorkManager.getInstance(context) }
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val online = MutableStateFlow(isOnline())
    private val control = Mutex()
    private val notification = lazy { TransferNotifier(context) { accounts.session.value?.accountId } }
    val notifier by notification
    val limiter = DynamicLimiter { settings.settings.value.concurrentTransfers }
    val quickUploads = QuickUploadAnnouncer(context, dao)

    /** Completes once leftovers of a previous process were reconciled; workers wait for it. */
    val ready: Deferred<Unit> = scope.async(Dispatchers.IO) {
        // Nothing runs before this process's workers start, so "Running" rows are stale.
        dao.withStatus(ACTIVE).forEach {
            if (it.status == TransferStatus.Running.name) {
                dao.transition(it.id, listOf(TransferStatus.Running.name), TransferStatus.Queued.name)
            }
            // Repair the narrow window between Room committing a task and WorkManager accepting it.
            // KEEP leaves a running worker or its current retry backoff untouched.
            schedule(it, ExistingWorkPolicy.KEEP)
        }
    }

    init {
        scope.launch {
            accounts.session.map { it?.accountId }.distinctUntilChanged().collect {
                if (notification.isInitialized()) notifier.refreshAccount()
            }
        }
        scope.launch {
            var last = settings.settings.value.concurrentTransfers
            settings.settings.collect { if (it.concurrentTransfers != last) { last = it.concurrentTransfers; limiter.limitChanged() } }
        }
        runCatching {
            connectivity?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    online.value = isOnline()
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    online.value = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    scope.launch(Dispatchers.IO) {
                        ready.await()
                        if (unmetered) dao.moveWifiTasks(TransferStatus.WaitingForWifi.name, TransferStatus.Queued.name)
                        else dao.moveWifiTasks(TransferStatus.Queued.name, TransferStatus.WaitingForWifi.name)
                    }
                }
            })
        }
    }

    /** Offline is a display state. WorkManager retains the original network constraint and resumes it. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val tasks: Flow<List<TransferTask>> = accounts.session.map { it?.accountId }
        .distinctUntilChanged()
        .flatMapLatest { accountId ->
            if (accountId == null) flowOf(emptyList())
            else combine(dao.observeAccount(accountId), online) { rows, connected ->
                rows.map { it.toTask(connected) }
            }
        }.flowOn(Dispatchers.Default)

    // ---------- enqueue ----------

    override suspend fun enqueueUploads(
        items: List<UploadItem>, target: Location, options: UploadOptions, expectedAccountId: String?,
    ): List<String> {
        if (items.isEmpty()) return emptyList()
        val accountId = requireAccount()
        checkUploadAccount(expectedAccountId, accountId)
        val ids = insertUploads(items, accountId, target, options, quick = false) {
            // A temporary share grant can take a while to persist. Recheck before publishing the batch.
            checkUploadAccount(accountId, accounts.session.value?.accountId)
        }
        history.rememberUpload(accountId, target)
        return ids
    }

    /**
     * Quick upload goes to its configured account even when another account is current: the worker leases that
     * account's gateway by the task's accountId. Its tasks appear in the transfer list once that account is
     * current; progress and result notifications always show (see [TransferNotifier] and [QuickUploadAnnouncer]).
     * It does not change the upload panel's remembered location.
     */
    override suspend fun enqueueQuickUpload(items: List<UploadItem>): List<String> {
        if (items.isEmpty()) return emptyList()
        val quick = settings.settings.value.quickUpload
        val (accountId, target) = requireQuickTarget(quick)
        val options = UploadOptions(
            naming = quick.naming,
            conflict = ConflictPolicy.AutoRename,
            storageClass = StorageClass.Standard,
            compressImages = quick.compressImages,
            copyLinkFormat = quick.linkFormat,
        )
        return insertUploads(items, accountId, target, options, quick = true) {
            // The account may have been removed while shared files were being copied.
            requireQuickTarget(quick)
        }
    }

    private fun requireQuickTarget(quick: QuickUploadSettings) = quickUploadTarget(quick) { accounts.record(it) != null }

    /**
     * Makes every source durable, then inserts one batch and schedules it. [verify] runs under the control lock
     * right before the insert and may throw to abandon the batch (its private copies are removed again).
     */
    private suspend fun insertUploads(
        items: List<UploadItem>, accountId: String, target: Location, options: UploadOptions, quick: Boolean,
        verify: () -> Unit,
    ): List<String> {
        val batchId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val ids = items.map { UUID.randomUUID().toString() }
        var committed = false
        try {
            val entities = items.mapIndexed { i, item ->
                val id = ids[i]
                val sourceUri = withContext(Dispatchers.IO) { durableSource(id, item.uri.toUri()) }
                val uri = sourceUri.toUri()
                val size = if (item.size >= 0 && sourceUri == item.uri) item.size else withContext(Dispatchers.IO) { querySize(context, uri) }
                val name = UploadNaming.targetName(item.displayName, options.naming, now)
                TransferEntity(
                    id = id,
                    accountId = accountId,
                    batchId = batchId,
                    direction = TransferDirection.Upload.name,
                    displayName = name,
                    bucketName = target.bucket.name,
                    bucketRegion = target.bucket.region,
                    key = target.prefix + name,
                    localUri = sourceUri,
                    mimeType = item.mimeType ?: mimeOf(item.displayName),
                    totalBytes = size.coerceAtLeast(0),
                    doneBytes = 0,
                    bytesPerSecond = 0,
                    partsDone = null,
                    partsTotal = null,
                    status = TransferStatus.Queued.name,
                    errorJson = null,
                    copiedLink = null,
                    payloadJson = AppJson.encodeToString(
                        UploadPayload.serializer(), UploadPayload(target.prefix, name, options.toDto(), quick),
                    ),
                    wifiOnly = false,
                    // Keep the picked order: later items get later timestamps.
                    createdAtMillis = now + i,
                    finishedAtMillis = null,
                )
            }
            withContext(NonCancellable) {
                control.withLock {
                    verify()
                    dao.insertAll(entities)
                    committed = true
                    entities.forEach { schedule(it) }
                }
            }
            return ids
        } finally {
            if (!committed) withContext(NonCancellable + Dispatchers.IO) { ids.forEach { cleanup(it) } }
        }
    }

    /**
     * A source URI the worker can still read later, possibly in a new process after the activity is gone.
     * Picker / document URIs get a persistable grant. Others (share-sheet grants, which end with the
     * receiving activity) are copied into app storage first, removed again by [cleanup].
     */
    private fun durableSource(id: String, uri: Uri): String {
        if (uri.scheme != "content") return uri.toString()
        if (uri.authority?.startsWith(context.packageName) == true) return uri.toString() // own FileProvider
        val persisted = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isSuccess
        if (persisted) return uri.toString()
        val copy = uploadSourceCopy(context, id)
        return try {
            copy.parentFile?.mkdirs()
            val input = context.contentResolver.openInputStream(uri) ?: return uri.toString()
            input.use { src -> copy.outputStream().use { src.copyTo(it, 256 * 1024) } }
            Uri.fromFile(copy).toString()
        } catch (e: Exception) {
            // Out of space or unreadable: fall back to the original URI (works while the grant lasts).
            copy.delete()
            uri.toString()
        }
    }

    override suspend fun enqueueDownload(file: FileItem.File): String {
        val accountId = requireAccount()
        val wifiOnly = DownloadPolicy.needsWifi(file.size, settings.settings.value)
        val entity = TransferEntity(
            id = UUID.randomUUID().toString(),
            accountId = accountId,
            batchId = null,
            direction = TransferDirection.Download.name,
            displayName = file.name,
            bucketName = file.bucket.name,
            bucketRegion = file.bucket.region,
            key = file.key,
            localUri = null,
            mimeType = mimeOf(file.name),
            totalBytes = file.size,
            doneBytes = 0,
            bytesPerSecond = 0,
            partsDone = null,
            partsTotal = null,
            status = initialStatus(wifiOnly).name,
            errorJson = null,
            copiedLink = null,
            payloadJson = null,
            wifiOnly = wifiOnly,
            createdAtMillis = System.currentTimeMillis(),
            finishedAtMillis = null,
        )
        dao.upsert(entity)
        schedule(entity)
        return entity.id
    }

    override suspend fun enqueueDelete(accountId: String, bucket: BucketRef, keys: List<String>, prefixes: List<String>): String {
        val all = keys + prefixes
        val entity = backgroundEntity(
            accountId, bucket, TransferDirection.Delete,
            displayName = if (all.size == 1) nameOf(all[0]) else "${all.size} 项",
            // The UI shows (and opens) the folder containing [key]; items come from one folder, so any one will do.
            key = all.first(),
            payload = AppJson.encodeToString(DeletePayload.serializer(), DeletePayload(keys, prefixes)),
        )
        dao.upsert(entity)
        schedule(entity)
        return entity.id
    }

    override suspend fun enqueueCopy(
        accountId: String, bucket: BucketRef, specs: List<CopySpec>, deleteSource: Boolean, rename: Boolean,
    ): String = control.withLock {
        if (deleteSource) {
            val overlapping = dao.withStatus(ACTIVE + TransferStatus.Paused.name + TransferStatus.Failed.name).any { row ->
                row.accountId == accountId && row.bucketName == bucket.name &&
                    row.copyPayload()?.takeIf {
                        it.deleteSource && (row.status != TransferStatus.Failed.name || it.readyToDelete)
                    }?.specs?.any { current ->
                        specs.any { overlaps(current.sourceKey, it.sourceKey) }
                    } == true
            }
            if (overlapping) throw appError(ErrorKind.AlreadyExists, "已有未完成的任务", "请在「传输」中查看原任务的进度。")
        }
        val direction = when {
            rename -> TransferDirection.Rename
            deleteSource -> TransferDirection.Move
            else -> TransferDirection.Copy
        }
        val entity = backgroundEntity(
            accountId, bucket, direction,
            displayName = when {
                rename -> nameOf(specs.single().targetKey)
                specs.size == 1 -> nameOf(specs[0].sourceKey)
                else -> "${specs.size} 项"
            },
            // All targets share the target folder, which the UI derives from the key's containing folder.
            key = specs.first().targetKey,
            payload = AppJson.encodeToString(
                CopyPayload.serializer(),
                CopyPayload(specs.map { CopySpecDto(it.sourceKey, it.targetKey) }, deleteSource),
            ),
        )
        dao.upsert(entity)
        schedule(entity)
        entity.id
    }

    private fun backgroundEntity(
        accountId: String, bucket: BucketRef, direction: TransferDirection, displayName: String, key: String, payload: String,
    ) = TransferEntity(
        id = UUID.randomUUID().toString(), accountId = accountId, batchId = null, direction = direction.name,
        displayName = displayName, bucketName = bucket.name, bucketRegion = bucket.region, key = key, localUri = null,
        mimeType = null, totalBytes = 0, doneBytes = 0, bytesPerSecond = 0, partsDone = null, partsTotal = null,
        status = TransferStatus.Queued.name, errorJson = null, copiedLink = null, payloadJson = payload,
        wifiOnly = false, createdAtMillis = System.currentTimeMillis(), finishedAtMillis = null,
    )

    // ---------- control ----------

    override fun shouldConfirmDownload(bytes: Long): Boolean =
        DownloadPolicy.shouldConfirm(bytes, settings.settings.value, isMetered())

    private suspend fun owned(id: String): TransferEntity? =
        dao.get(id)?.takeIf { it.accountId == accounts.session.value?.accountId }

    override suspend fun pause(id: String) = control.withLock {
        owned(id) ?: return@withLock
        pauseLocked(id)
    }

    private suspend fun pauseLocked(id: String) {
        if (dao.transition(id, ACTIVE, TransferStatus.Paused.name) != 0) {
            workManager.cancelUniqueWork(workName(id))
        }
    }

    /**
     * The notification's 全部暂停 pauses everything the notification shows: the current account's tasks and
     * quick uploads of any account. Paused quick uploads of another account resume from its transfer list.
     */
    suspend fun pauseAllShown() {
        val accountId = accounts.session.value?.accountId
        dao.withStatus(ACTIVE).filter { it.accountId == accountId || it.isQuickUpload() }.forEach {
            control.withLock { pauseLocked(it.id) }
        }
    }

    override suspend fun resume(id: String) =
        restart(id, setOf(TransferStatus.Paused, TransferStatus.WaitingForWifi))

    override suspend fun retry(id: String) = restart(id, setOf(TransferStatus.Failed))

    override suspend fun retrySourceDelete(id: String) = restart(id, setOf(TransferStatus.Failed), confirmedDelete = true)

    override suspend fun keepBoth(id: String) = control.withLock {
        val e = owned(id) ?: return@withLock
        val payload = e.copyPayload()?.takeIf { it.deleteSource && it.readyToDelete } ?: return@withLock
        val updated = AppJson.encodeToString(CopyPayload.serializer(), payload.copy(readyToDelete = false, keptBoth = true))
        if (dao.keepBoth(id, updated, System.currentTimeMillis()) == 1) {
            withContext(Dispatchers.IO) { cleanup(id) }
        }
    }

    private suspend fun restart(id: String, allowed: Set<TransferStatus>, confirmedDelete: Boolean = false) = control.withLock {
        val e = owned(id) ?: return@withLock
        val status = TransferStatus.valueOf(e.status)
        if (status !in allowed) return@withLock
        // A failed cleanup must not go through ordinary retry, bulk resume or an old UI callback.
        if (status == TransferStatus.Failed && (e.copyPayload()?.readyToDelete == true) != confirmedDelete) return@withLock
        val wifiOnly = e.wifiOnly && status != TransferStatus.WaitingForWifi
        val next = initialStatus(wifiOnly).name
        if (dao.restart(id, e.status, next, wifiOnly) == 1) schedule(e.copy(status = next, wifiOnly = wifiOnly))
    }

    override suspend fun cancel(id: String) = control.withLock {
        val e = owned(id) ?: return@withLock
        if (e.status in FINISHED) {
            if (e.status == TransferStatus.Failed.name && e.copyPayload()?.readyToDelete == true) return@withLock
            dao.delete(id)
        } else {
            if (dao.finishIf(id, ACTIVE + TransferStatus.Paused.name, TransferStatus.Cancelled.name, null, System.currentTimeMillis()) == 0) return@withLock
            workManager.cancelUniqueWork(workName(id))
            // Cancelling the last unfinished item completes a quick-upload batch.
            if (e.isQuickUpload()) e.batchId?.let { quickUploads.settle(it) }
        }
        withContext(Dispatchers.IO) { cleanup(id) }
    }

    override suspend fun pauseAll() {
        val accountId = accounts.session.value?.accountId ?: return
        dao.withStatus(ACTIVE).filter { it.accountId == accountId }.forEach { pause(it.id) }
    }

    override suspend fun resumeAll() {
        val accountId = requireAccount()
        dao.withStatus(listOf(TransferStatus.Paused.name)).filter { it.accountId == accountId }.forEach { resume(it.id) }
    }

    override suspend fun clearFinished() {
        dao.clearFinished(requireAccount())
    }

    /** Account removal is independent of the new active account. Drop any saved links and receipts too. */
    suspend fun forgetAccount(accountId: String) = control.withLock {
        val rows = dao.forAccount(accountId)
        dao.deleteForAccount(accountId)
        withContext(Dispatchers.IO) {
            rows.forEach {
                if (it.status in ACTIVE) workManager.cancelUniqueWork(workName(it.id))
                cleanup(it.id)
            }
        }
    }

    // ---------- helpers ----------

    private fun schedule(e: TransferEntity, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (e.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(TransferWorker.KEY_ID to e.id))
            .addTag(TransferWorker.TAG)
            .build()
        workManager.enqueueUniqueWork(workName(e.id), policy, request)
    }

    fun cleanup(id: String) {
        runCatching { checkpointDir(context, id).deleteRecursively() }
        runCatching { compressedFile(context, id).delete() }
        runCatching { downloadTemp(context, id).delete() }
        runCatching { uploadSourceCopy(context, id).delete() }
    }

    fun isOnline(): Boolean = runCatching {
        val cm = connectivity ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(true)

    fun isMetered(): Boolean = runCatching { connectivity?.isActiveNetworkMetered ?: false }.getOrDefault(false)

    private fun initialStatus(wifiOnly: Boolean): TransferStatus = if (wifiOnly && !hasUnmeteredNetwork()) TransferStatus.WaitingForWifi else TransferStatus.Queued

    private fun hasUnmeteredNetwork(): Boolean = runCatching {
        val cm = connectivity ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    private fun requireAccount(): String = accounts.session.value?.accountId
        ?: throw appError(ErrorKind.InvalidCredentials, "还没有添加账号", "请先添加一个阿里云账号。")

    companion object {
        fun workName(id: String) = "transfer-$id"
        fun checkpointDir(context: Context, id: String) = File(context.filesDir, "yunxia/transfers/$id")
        fun compressedFile(context: Context, id: String) = File(context.cacheDir, "yunxia/upload/$id.webp")
        fun downloadTemp(context: Context, id: String) = File(context.cacheDir, "yunxia/downloads/$id.part")
        /** Private copy of a shared file whose read grant would not outlive the activity. */
        fun uploadSourceCopy(context: Context, id: String) = File(context.filesDir, "yunxia/upload-src/$id")
        fun mimeOf(name: String): String? =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
    }
}

/** Account and folder of a usable quick-upload setting; throws [app.yunxia.core.data.AppException] otherwise. */
internal fun quickUploadTarget(quick: QuickUploadSettings, accountExists: (String) -> Boolean): Pair<String, Location> {
    val accountId = quick.accountId
    val target = quick.location
    if (accountId == null || target == null) {
        throw appError(ErrorKind.NotFound, "还没有设置快速上传位置", "请先在「设置 → 快速上传」中选择账号和文件夹，然后再试一次。")
    }
    if (!accountExists(accountId)) {
        throw appError(ErrorKind.NotFound, "快速上传的账号已删除", "请在「设置 → 快速上传」中重新选择账号和文件夹，然后再试一次。")
    }
    return accountId to target
}

internal fun checkUploadAccount(expected: String?, current: String?) {
    if (expected != null && expected != current) {
        throw appError(ErrorKind.InvalidCredentials, "上传账号已切换", "请重新确认上传账号和目标位置。")
    }
}

internal fun overlaps(a: String, b: String): Boolean =
    a == b || (a.endsWith('/') && b.startsWith(a)) || (b.endsWith('/') && a.startsWith(b))

internal fun TransferEntity.toTask(connected: Boolean = true): TransferTask {
    val payload = copyPayload()
    val operation = runCatching { TransferDirection.valueOf(direction) }.getOrDefault(TransferDirection.Upload)
    val shown = if (!connected && status in ACTIVE) TransferStatus.WaitingForNetwork
        else runCatching { TransferStatus.valueOf(status) }.getOrDefault(TransferStatus.Failed)
    return TransferTask(
        id = id,
        // Old Room rows used Copy for all three operations. A same-parent move was a rename.
        direction = when {
            operation != TransferDirection.Copy || payload?.deleteSource != true -> operation
            payload.specs.singleOrNull()?.let {
                parentPrefixOf(it.sourceKey) == parentPrefixOf(it.targetKey)
            } == true -> TransferDirection.Rename
            else -> TransferDirection.Move
        },
        displayName = displayName,
        bucket = BucketRef(bucketName, bucketRegion),
        key = key,
        localUri = localUri,
        totalBytes = totalBytes,
        doneBytes = doneBytes,
        bytesPerSecond = if (shown == TransferStatus.Running) bytesPerSecond else 0,
        partsDone = partsDone,
        partsTotal = partsTotal,
        status = shown,
        error = errorJson?.let { runCatching { AppJson.decodeFromString(UiErrorDto.serializer(), it).toModel() }.getOrNull() },
        copiedLink = copiedLink,
        createdAtMillis = createdAtMillis,
        finishedAtMillis = finishedAtMillis,
        batchId = batchId,
        accountId = accountId,
        sourceKeys = payload?.specs?.map { it.sourceKey }.orEmpty(),
        pendingSourceDelete = payload?.readyToDelete == true && shown != TransferStatus.Completed,
        keptBoth = payload?.keptBoth == true,
        uploadLinkFormat = if (operation == TransferDirection.Upload && shown == TransferStatus.Completed) {
            payloadJson?.let { runCatching { AppJson.decodeFromString(UploadPayload.serializer(), it).options.toModel().copyLinkFormat }.getOrNull() }
        } else null,
    )
}
