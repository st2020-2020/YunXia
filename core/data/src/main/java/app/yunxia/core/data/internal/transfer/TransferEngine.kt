package app.yunxia.core.data.internal.transfer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import app.yunxia.core.crypto.ContentCipher
import app.yunxia.core.crypto.CryptoException
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ConflictPolicy
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.LinkFormatter
import app.yunxia.core.data.Location
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.UiError
import app.yunxia.core.data.internal.DefaultDataGraph
import app.yunxia.core.data.internal.SharePolicy
import app.yunxia.core.data.internal.UploadNaming
import app.yunxia.core.data.internal.account.AccountRepositoryImpl
import app.yunxia.core.data.internal.bucket.effectiveObjectAcl
import app.yunxia.core.data.internal.bucket.isPublic
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.error.ErrorMapper
import app.yunxia.core.data.internal.error.VaultErrors
import app.yunxia.core.data.internal.objects.PageCache
import app.yunxia.core.data.internal.objects.parentPrefixOf
import app.yunxia.core.data.internal.settings.SettingsRepositoryImpl
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.UiErrorDto
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.data.internal.transfer.db.TransferEntity
import app.yunxia.core.data.internal.vault.VaultDiscovery
import app.yunxia.core.data.internal.vault.VaultManager
import app.yunxia.core.data.internal.vault.VaultPaths
import app.yunxia.core.data.internal.vault.VaultRecord
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.DownloadRequest
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.OssGateway
import app.yunxia.core.oss.ProgressListener
import app.yunxia.core.oss.UploadRequest
import app.yunxia.core.oss.UploadSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** WorkManager entry point; all logic lives in [TransferEngine]. */
internal class TransferWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_ID) ?: return Result.success()
        return DefaultDataGraph.get(applicationContext).transferEngine.run(id, this)
    }

    override suspend fun getForegroundInfo() =
        DefaultDataGraph.get(applicationContext).transferRepository.notifier.foregroundInfo()

    companion object {
        const val KEY_ID = "taskId"
        const val TAG = "yunxia-transfer"
    }
}

/** Progress written by gateway callbacks (any thread), sampled by a coroutine ≤ 2×/s. */
internal class ProgressSink(@Volatile var done: Long, @Volatile var total: Long) {
    @Volatile var partsDone: Int? = null
    @Volatile var partsTotal: Int? = null
    /** Bytes completed by earlier steps (e.g. previous objects of a folder copy). */
    @Volatile var base: Long = 0
    val listener: ProgressListener = { d, t ->
        done = base + d
        // Multi-object tasks (parts = object count) know their total up front; t is one object's size.
        if (base == 0L && t > 0 && partsTotal == null) total = t
    }
}

private val RUNNING = listOf(TransferStatus.Running.name)
private val STARTABLE = listOf(TransferStatus.Queued.name, TransferStatus.WaitingForWifi.name)

internal fun waitForConnection(error: UiError, online: Boolean, attempt: Int): Boolean =
    error.kind == ErrorKind.Network && (!online || attempt < 2)

internal class TransferEngine(
    private val context: Context,
    private val repo: TransferRepositoryImpl,
    private val accounts: AccountRepositoryImpl,
    private val settings: SettingsRepositoryImpl,
    private val pageCache: PageCache,
    private val vaults: VaultManager,
    private val discovery: VaultDiscovery,
) {
    private val dao get() = repo.dao

    // REPLACE can start a resumed worker before cancellation of the previous request unwinds.
    // Never allow two workers to update one checkpoint or reset one another's status.
    private val gates = Array(256) { Mutex() }

    suspend fun run(id: String, worker: CoroutineWorker): ListenableWorker.Result =
        gates[id.hashCode() and 255].withLock { runTask(id, worker) }

    private suspend fun runTask(id: String, worker: CoroutineWorker): ListenableWorker.Result {
        repo.ready.await()
        val first = dao.get(id) ?: return ListenableWorker.Result.success()
        if (first.status !in ACTIVE) return ListenableWorker.Result.success()
        return repo.limiter.withPermit {
            if (dao.transition(id, STARTABLE, TransferStatus.Running.name) == 0) return@withPermit ListenableWorker.Result.success()
            val task = dao.get(id)?.takeIf { it.status == TransferStatus.Running.name }
                ?: return@withPermit ListenableWorker.Result.success()
            try {
                worker.setForeground(repo.notifier.foregroundInfo())
            } catch (e: CancellationException) {
                withContext(NonCancellable) { onStopped(task) }
                throw e
            } catch (t: Throwable) {
                // Background FGS start not allowed (Android 12+) or similar: keep going without it.
            }
            val quickBatch = task.batchId?.takeIf { task.isQuickUpload() }
            var ctx = ErrorContext(task.bucketName, task.key)
            try {
                if (quickBatch != null) repo.quickUploads.begin(id)
                accounts.pool.acquire(task.accountId).use { lease ->
                    val gw = lease.gateway
                    when (TransferDirection.valueOf(task.direction)) {
                        TransferDirection.Upload -> { ctx = ctx.copy(action = "oss:PutObject"); upload(task, gw) }
                        TransferDirection.Download -> { ctx = ctx.copy(action = "oss:GetObject"); download(task, gw) }
                        TransferDirection.Delete -> { ctx = ctx.copy(action = "oss:DeleteObject"); delete(task, gw) }
                        TransferDirection.Copy, TransferDirection.Move, TransferDirection.Rename -> { ctx = ctx.copy(action = "oss:PutObject"); copy(task, gw) }
                    }
                }
                ListenableWorker.Result.success()
            } catch (e: CancellationException) {
                withContext(NonCancellable) { onStopped(task) }
                throw e
            } catch (t: Throwable) {
                // Read before NonCancellable: inside it the context always reports active.
                val stopped = !currentCoroutineActive()
                withContext(NonCancellable) {
                    val error = ErrorMapper.map(t, ctx)
                    when {
                        stopped -> onStopped(task)
                        waitForConnection(error, repo.isOnline(), worker.runAttemptCount) -> {
                            if (dao.transition(id, RUNNING, TransferStatus.Queued.name) == 1) {
                                return@withContext ListenableWorker.Result.retry()
                            }
                        }
                        else -> dao.finishIf(id, RUNNING, TransferStatus.Failed.name, errorJson(error), now())
                    }
                    ListenableWorker.Result.success()
                }
            } finally {
                withContext(NonCancellable) {
                    repo.notifier.remove(id)
                    // The last finished task of a quick-upload batch copies all links and announces the result.
                    if (quickBatch != null) runCatching { repo.quickUploads.settle(quickBatch, finishedTaskId = id) }
                }
            }
        }
    }

    private suspend fun currentCoroutineActive() = kotlin.coroutines.coroutineContext.isActive

    /** Work was stopped: by pause/cancel (status already changed) or by the system (constraints, quota). */
    private suspend fun onStopped(task: TransferEntity) {
        val now = dao.get(task.id) ?: return
        when (now.status) {
            TransferStatus.Running.name -> dao.transition(
                task.id, RUNNING,
                if (now.wifiOnly) TransferStatus.WaitingForWifi.name else TransferStatus.Queued.name,
            )
            TransferStatus.Cancelled.name -> repo.cleanup(task.id)
        }
    }

    // ---------- progress ----------

    private suspend fun <T> tracked(task: TransferEntity, sink: ProgressSink, block: suspend () -> T): T = coroutineScope {
        val operation = task.toTask().direction
        val quick = task.isQuickUpload()
        val sampler = launch {
            var lastDone = sink.done
            var lastAt = System.nanoTime()
            var bps = 0.0
            var lastWritten = -1L
            while (isActive) {
                delay(500)
                val done = sink.done
                val t = System.nanoTime()
                val dt = (t - lastAt) / 1e9
                if (done < lastDone) bps = 0.0
                else if (dt > 0) {
                    val inst = (done - lastDone) / dt
                    bps = if (bps == 0.0) inst else bps * 0.7 + inst * 0.3
                }
                lastDone = done; lastAt = t
                if (done != lastWritten || bps > 0) {
                    lastWritten = done
                    dao.progress(task.id, done, sink.total, bps.toLong(), sink.partsDone, sink.partsTotal)
                    repo.notifier.update(task.id, LiveProgress(task.accountId, currentName(task), operation, done, sink.total, quick))
                }
            }
        }
        try {
            block()
        } finally {
            sampler.cancel()
            withContext(NonCancellable) {
                dao.progress(task.id, sink.done, sink.total, 0, sink.partsDone, sink.partsTotal)
            }
        }
    }

    private suspend fun currentName(task: TransferEntity) = dao.get(task.id)?.displayName ?: task.displayName

    // ---------- upload ----------

    private suspend fun upload(task: TransferEntity, gw: OssGateway) {
        var payload = AppJson.decodeFromString(UploadPayload.serializer(), requireNotNull(task.payloadJson))
        if (payload.vaultId == null) {
            // Queued without a vault: the target may still be inside one this device didn't know (or couldn't check
            // offline). Cheap: known vaults and folders without a marker are remembered. Network errors take the
            // ordinary wait-for-network path.
            val bucket = BucketRef(task.bucketName, task.bucketRegion)
            val found = discovery.find(task.accountId, gw, Location(bucket, payload.targetPrefix))
            when (uploadVaultDecision(found != null, payload.quick)) {
                UploadVaultDecision.Plain -> Unit
                UploadVaultDecision.RefuseQuick -> throw AppException(QUICK_UPLOAD_VAULT)
                UploadVaultDecision.Encrypt -> {
                    // Never a link to ciphertext; the stored payload makes the transfer list show the lock.
                    payload = payload.copy(
                        vaultId = found!!.id, objectPrefix = null,
                        options = payload.options.toModel().copy(copyLinkFormat = null).toDto(),
                    )
                    dao.updateRunningPayload(task.id, AppJson.encodeToString(UploadPayload.serializer(), payload))
                }
            }
        }
        // Vault uploads (0.7) encrypt with the unlocked session's keys or the remembered ones.
        val vault = payload.vaultId?.let { vaults.registry.get(it) ?: throw AppException(VaultErrors.forgotten()) }
        val keys = vault?.let { vaults.transferKeys(it) ?: throw AppException(VaultErrors.lockedForTransfer()) }
        try {
            upload(task, gw, payload, vault?.let { VaultUpload(it, keys!!) })
        } finally {
            keys?.destroy()
        }
    }

    private class VaultUpload(val record: VaultRecord, val keys: VaultKeys) {
        val paths = VaultPaths(record.rootPrefix, VaultManager.cipherNames(record, keys))
    }

    private suspend fun upload(task: TransferEntity, gw: OssGateway, payload: UploadPayload, vault: VaultUpload?) {
        val options = payload.options.toModel()
        val bucket = BucketRef(task.bucketName, task.bucketRegion)
        val srcUri = requireNotNull(task.localUri).toUri()
        var baseName = payload.baseName
        var contentType = task.mimeType
        val originalSize = if (task.totalBytes > 0) task.totalBytes else querySize(context, srcUri)

        var source: UploadSource = if (srcUri.scheme == "file") UploadSource.LocalFile(File(requireNotNull(srcUri.path)))
        else UploadSource.ContentUri(srcUri, originalSize)

        if (options.compressImages && ImageCompressor.canCompress(contentType, baseName)) {
            val out = TransferRepositoryImpl.compressedFile(context, task.id)
            val ok = (out.exists() && out.length() > 0) ||
                withContext(Dispatchers.IO) { ImageCompressor.compress(context, srcUri, out) }
            if (ok && (originalSize <= 0 || out.length() < originalSize)) {
                source = UploadSource.LocalFile(out)
                contentType = "image/webp"
                baseName = UploadNaming.withExtension(baseName, ".webp")
            } else {
                out.delete()
            }
        }

        // Plaintext key → object key. Inside a vault the name is encrypted and the content was encrypted into a
        // private temp file that survives pauses, so a resumed multipart upload sends exactly the same bytes.
        val objectKeyOf: (String) -> String
        var uploadType = contentType
        if (vault != null) {
            source = UploadSource.LocalFile(encryptedSource(task, source, vault.keys))
            // Uploads into a vault are always encrypted, also inside a plain folder of it.
            val prefix = payload.objectPrefix ?: vault.paths.objectKey(payload.targetPrefix)
            objectKeyOf = { plainKey -> prefix + vault.paths.encryptedFileName(plainKey.removePrefix(payload.targetPrefix)) }
            // The object's metadata must not reveal what the plaintext is.
            uploadType = "application/octet-stream"
        } else {
            objectKeyOf = { it }
        }

        var index = when (options.conflict) {
            ConflictPolicy.Overwrite -> 0
            else -> firstFreeIndex(gw, bucket, baseName, options.conflict) { objectKeyOf(payload.targetPrefix + it) }
        }
        if (index < 0) return skip(task)

        val sink = ProgressSink(0, source.size.coerceAtLeast(0))
        val checkpoint = TransferRepositoryImpl.checkpointDir(context, task.id).apply { mkdirs() }
        var finalKey: String
        var finalName: String
        while (true) {
            finalName = UploadNaming.conflictName(baseName, index)
            finalKey = payload.targetPrefix + finalName
            val objectKey = objectKeyOf(finalKey)
            dao.retarget(task.id, finalKey, finalName, contentType, sink.total)
            try {
                tracked(task, sink) {
                    gw.upload(
                        UploadRequest(
                            bucket = bucket, key = objectKey, source = source, contentType = uploadType,
                            storageClass = options.storageClass,
                            forbidOverwrite = options.conflict != ConflictPolicy.Overwrite,
                            checkpointDir = checkpoint,
                        ),
                        sink.listener,
                    )
                    // Once OSS acknowledged the upload, a pause or a slow ACL check must not
                    // submit this file a second time under a new auto-generated name.
                    withContext(NonCancellable) {
                        sink.done = sink.total
                        pageCache.invalidate(task.accountId, bucket.name, finalKey)
                        dao.finishIf(
                            task.id, ACTIVE + TransferStatus.Paused.name, TransferStatus.Completed.name, null, now(),
                        )
                        repo.cleanup(task.id)
                    }
                }
                break
            } catch (e: OssException) {
                if (e.kind != OssErrorKind.ObjectAlreadyExists) throw e
                when (options.conflict) {
                    ConflictPolicy.Skip -> return skip(task)
                    ConflictPolicy.AutoRename -> {
                        index++
                        if (index > 999) throw e
                        checkpoint.deleteRecursively(); checkpoint.mkdirs()
                        sink.done = 0
                    }
                    ConflictPolicy.Overwrite -> throw e
                }
            }
        }

        val format = options.copyLinkFormat
        // Quick uploads always produce a link, whichever account is current; the batch copies them together.
        // Never for vault uploads: the link would only lead to ciphertext.
        if (vault == null && format != null && (payload.quick || accounts.session.value?.accountId == task.accountId)) {
            runCatching { copyLink(task, gw, bucket, finalKey, finalName, format, toClipboard = !payload.quick) }
        }
    }

    /**
     * The rclone crypt ciphertext of [source] in an app-private temp file. Written to a ".tmp" sibling and renamed,
     * so an existing file is always complete and is reused on resume (same nonce, same bytes as the checkpoint).
     */
    private suspend fun encryptedSource(task: TransferEntity, source: UploadSource, keys: VaultKeys): File =
        withContext(Dispatchers.IO) {
            val out = TransferRepositoryImpl.vaultUploadTemp(context, task.id)
            if (out.exists()) {
                // Reuse only ciphertext made with these keys: the vault may have been forgotten and set up again at the
                // same place (same id, new password) while this task was paused. Otherwise start over with new bytes.
                if (encryptedWith(out, keys)) return@withContext out
                out.delete()
                TransferRepositoryImpl.checkpointDir(context, task.id).deleteRecursively()
            }
            out.parentFile?.mkdirs()
            val tmp = File(out.parentFile, out.name + ".tmp")
            try {
                val input = when (source) {
                    is UploadSource.LocalFile -> source.file.inputStream()
                    is UploadSource.ContentUri -> context.contentResolver.openInputStream(source.uri)
                        ?: throw java.io.FileNotFoundException("cannot open source")
                }
                input.use { plain ->
                    ContentCipher.encrypt(keys, plain).use { cipher ->
                        tmp.outputStream().use { cipher.copyTo(it, 256 * 1024) }
                    }
                }
                if (!tmp.renameTo(out)) throw java.io.IOException("cannot finish encrypted temp file")
                out
            } finally {
                tmp.delete()
            }
        }

    /** True when the first block of the rclone crypt file [file] authenticates with [keys] (or it has no block). */
    private fun encryptedWith(file: File, keys: VaultKeys): Boolean = try {
        file.inputStream().use { input ->
            ContentCipher.decrypt(keys, input).use { it.read(ByteArray(ContentCipher.BLOCK_DATA_SIZE)) }
        }
        true
    } catch (e: java.io.IOException) {
        false
    }

    /**
     * Index n for "name (n).ext" that is free (0 = original name). With Skip, -1 when the name is taken.
     * When HEAD is not permitted, returns 0 and relies on forbid-overwrite at upload time.
     */
    private suspend fun firstFreeIndex(
        gw: OssGateway, bucket: BucketRef, name: String, policy: ConflictPolicy, objectKeyOf: (String) -> String,
    ): Int {
        var n = 0
        while (n <= 999) {
            try {
                gw.headObject(bucket, objectKeyOf(UploadNaming.conflictName(name, n)))
            } catch (e: OssException) {
                return if (e.kind == OssErrorKind.NoSuchKey) n else 0
            }
            if (policy == ConflictPolicy.Skip) return -1
            n++
        }
        return n
    }

    private suspend fun skip(task: TransferEntity) {
        val error = UiError(
            kind = ErrorKind.AlreadyExists,
            title = "已跳过",
            message = "目标文件夹里已有同名文件，按设置没有上传。",
        )
        dao.finishIf(task.id, RUNNING, TransferStatus.Cancelled.name, errorJson(error), now())
        repo.cleanup(task.id)
    }

    private suspend fun copyLink(
        task: TransferEntity, gw: OssGateway, bucket: BucketRef, key: String, name: String,
        format: app.yunxia.core.data.LinkFormat, toClipboard: Boolean,
    ) {
        val s = settings.settings.value
        val url = if (gw.effectiveObjectAcl(bucket, key).isPublic()) {
            gw.publicUrl(bucket, key, s.customDomain)
        } else {
            val max = SharePolicy.maxExpirySeconds(accounts.stsRemainingMillis(accounts.record(task.accountId)))
            if (max <= 0) return
            gw.presignGet(bucket, key, SharePolicy.cap(s.defaultShareExpiry.seconds, max), null, s.customDomain)
        }
        val formatted = LinkFormatter.format(url, name, format)
        dao.setCopiedLink(task.id, formatted)
        if (!toClipboard) return
        // Copy the links of the whole batch so a multi-file upload yields all links at once.
        val links = task.batchId?.let { b ->
            dao.batch(b).filter { it.accountId == task.accountId }.mapNotNull { e -> if (e.id == task.id) formatted else e.copiedLink.takeIf { e.status == TransferStatus.Completed.name } }
        } ?: listOf(formatted)
        withContext(Dispatchers.Main) {
            if (accounts.session.value?.accountId != task.accountId) return@withContext
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("云匣链接", links.joinToString("\n")))
        }
    }

    // ---------- download ----------

    private suspend fun download(task: TransferEntity, gw: OssGateway) {
        val vaultPayload = task.downloadPayload()
        if (vaultPayload?.encrypted == true) return downloadFromVault(task, gw, vaultPayload)
        val bucket = BucketRef(task.bucketName, task.bucketRegion)
        val temp = TransferRepositoryImpl.downloadTemp(context, task.id)
        temp.parentFile?.mkdirs()
        val sink = ProgressSink(temp.length(), task.totalBytes)
        tracked(task, sink) {
            // A plain file inside a vault may live under an encrypted folder name.
            gw.download(DownloadRequest(bucket, vaultPayload?.objectKey ?: task.key, temp), sink.listener)
        }
        val uri = withContext(Dispatchers.IO) { DownloadPublisher.publish(context, temp, task.displayName, task.mimeType) }
        dao.setLocalUri(task.id, uri)
        dao.finishIf(task.id, RUNNING, TransferStatus.Completed.name, null, now())
        temp.delete()
    }

    /**
     * Downloads the ciphertext (resumable, like any download), decrypts it completely into a second private temp
     * file and only then publishes the plaintext: nothing unauthenticated ever reaches the public Download folder.
     */
    private suspend fun downloadFromVault(task: TransferEntity, gw: OssGateway, payload: DownloadPayload) {
        val vault = vaults.registry.get(payload.vaultId) ?: throw AppException(VaultErrors.forgotten())
        val bucket = BucketRef(task.bucketName, task.bucketRegion)
        val temp = TransferRepositoryImpl.downloadTemp(context, task.id)
        val plain = TransferRepositoryImpl.vaultDownloadPlain(context, task.id)
        temp.parentFile?.mkdirs()
        // Check for keys before spending traffic.
        vaults.transferKeys(vault)?.destroy() ?: throw AppException(VaultErrors.lockedForTransfer())
        // The row's totalBytes holds the ciphertext size once a first attempt made progress.
        val plainSize = payload.plainSize.takeIf { it >= 0 } ?: task.totalBytes.takeIf { task.doneBytes == 0L } ?: -1L
        val sink = ProgressSink(temp.length(), if (plainSize >= 0) ContentCipher.encryptedSize(plainSize) else task.totalBytes)
        val result = tracked(task, sink) {
            gw.download(DownloadRequest(bucket, payload.objectKey, temp), sink.listener)
        }
        val keys = vaults.transferKeys(vault) ?: throw AppException(VaultErrors.lockedForTransfer())
        try {
            withContext(Dispatchers.IO) {
                val written = temp.inputStream().use { cipher ->
                    ContentCipher.decrypt(keys, cipher).use { input -> plain.outputStream().use { input.copyTo(it, 256 * 1024) } }
                }
                // rclone crypt cannot detect whole blocks cut off at the end: compare with the sizes we know.
                val expected = ContentCipher.decryptedSize(temp.length())
                if (expected == null || written != expected || temp.length() != result.totalBytes ||
                    (plainSize >= 0 && written != plainSize)
                ) throw CryptoException(CryptoException.Kind.Truncated, "decrypted size mismatch")
            }
            val uri = withContext(Dispatchers.IO) { DownloadPublisher.publish(context, plain, task.displayName, task.mimeType) }
            dao.setLocalUri(task.id, uri)
            dao.finishIf(task.id, RUNNING, TransferStatus.Completed.name, null, now())
            temp.delete()
        } catch (e: CryptoException) {
            // Corrupted or tampered (never retried as a network error): a retry must download again.
            temp.delete()
            throw AppException(VaultErrors.fromCrypto(e), e)
        } finally {
            keys.destroy()
            withContext(NonCancellable + Dispatchers.IO) { plain.delete() }
        }
    }

    // ---------- delete ----------

    private suspend fun delete(task: TransferEntity, gw: OssGateway) {
        val payload = AppJson.decodeFromString(DeletePayload.serializer(), requireNotNull(task.payloadJson))
        val bucket = BucketRef(task.bucketName, task.bucketRegion)
        // Counting pass for honest progress.
        var count = payload.keys.size.toLong()
        var bytes = 0L
        for (prefix in payload.prefixes) forEachPage(gw, bucket, prefix) { page -> count += page.size; bytes += page.sumOf { it.second } }
        val sink = ProgressSink(0, bytes).apply { partsTotal = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(); partsDone = 0 }
        var deleted = 0
        var firstFailure: Pair<String, String>? = null
        suspend fun deleteBatch(keys: List<String>, size: Long, counted: Boolean = true) {
            if (keys.isEmpty()) return
            val result = gw.deleteObjects(bucket, keys)
            if (counted) deleted = (deleted + result.deleted.size).coerceAtMost(count.toInt())
            if (firstFailure == null) firstFailure = result.failed.entries.firstOrNull()?.toPair()
            sink.partsDone = deleted
            sink.done += size
        }
        tracked(task, sink) {
            payload.keys.chunked(1000).forEach { deleteBatch(it, 0) }
            for (prefix in payload.prefixes) {
                forEachPage(gw, bucket, prefix) { page -> deleteBatch(page.map { it.first }, page.sumOf { it.second }) }
                deleteBatch(listOf(prefix), 0, counted = false) // folder marker, if any (already counted when listed)
            }
        }
        (payload.plain ?: (payload.keys + payload.prefixes)).forEach { pageCache.invalidate(task.accountId, bucket.name, it) }
        firstFailure?.let { (key, code) ->
            throw OssException(ErrorMapper.kindFromCode(code), code = code, message = "删除 $key 失败", deniedAction = "oss:DeleteObject")
        }
        dao.finishIf(task.id, RUNNING, TransferStatus.Completed.name, null, now())
    }

    // ---------- copy / move ----------

    private suspend fun copy(task: TransferEntity, gw: OssGateway) {
        val payload = AppJson.decodeFromString(CopyPayload.serializer(), requireNotNull(task.payloadJson))
        val bucket = BucketRef(task.bucketName, task.bucketRegion)
        val operation = CopyOperation(gw, bucket, TransferRepositoryImpl.checkpointDir(context, task.id))
        val sink = ProgressSink(task.doneBytes, task.totalBytes)
        try {
            tracked(task, sink) {
                operation.execute(
                    payload, sink,
                    prepareCleanup = {
                        val json = AppJson.encodeToString(CopyPayload.serializer(), payload.copy(readyToDelete = true))
                        if (dao.prepareCleanup(task.id, json) != 1) throw CancellationException("任务已暂停或取消")
                    },
                    checkRunning = {
                        if (dao.get(task.id)?.status != TransferStatus.Running.name) throw CancellationException("任务已暂停或取消")
                    },
                )
            }
        } finally {
            // A failed cleanup still changes what is visible in the target folder.
            // Vault pages are cached under plaintext locations.
            (payload.plainSpecs ?: payload.specs).forEach {
                pageCache.invalidate(task.accountId, bucket.name, it.sourceKey)
                pageCache.invalidate(task.accountId, bucket.name, it.targetKey)
                pageCache.invalidate(task.accountId, bucket.name, parentPrefixOf(it.targetKey))
            }
        }
        if (dao.finishIf(task.id, RUNNING, TransferStatus.Completed.name, null, now()) == 1) repo.cleanup(task.id)
    }

    /** Recursive listing in pages of (key, size). */
    private suspend fun forEachPage(gw: OssGateway, bucket: BucketRef, prefix: String, action: suspend (List<Pair<String, Long>>) -> Unit) {
        var token: String? = null
        do {
            val page = gw.listObjects(bucket, prefix, null, token, 1000)
            if (page.objects.isNotEmpty()) action(page.objects.map { it.key to it.size })
            token = page.nextContinuationToken
        } while (token != null)
    }

    private fun errorJson(e: UiError) = AppJson.encodeToString(UiErrorDto.serializer(), e.toDto())
    private fun now() = System.currentTimeMillis()
}
