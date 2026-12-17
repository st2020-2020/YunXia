package app.yunxia.core.data.internal.transfer

import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.error.ErrorMapper
import app.yunxia.core.data.internal.error.appError
import app.yunxia.core.data.internal.error.mapErrors
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.ObjectMeta
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.OssGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.coroutineContext

/**
 * A task owns a fixed list of objects. Never list a folder again on retry: new objects under the
 * prefix were not part of the operation. Keep the list and acknowledgements out of Room's cursor
 * window, and write a receipt *only* after a successful, forbid-overwrite OSS copy.
 */
@Serializable
private data class CopyPlan(val specs: List<CopySpecDto>, val items: List<PlannedObject>)

@Serializable
private data class PlannedObject(
    val source: String,
    val target: String,
    val size: Long,
    val eTag: String?,
    val modified: Long?,
)

@Serializable
private data class Revision(val size: Long, val tag: String?, val modified: Long?, val crc: String?) {
    fun sameContent(other: Revision): Boolean {
        if (size != other.size) return false
        // Multipart copies can have different ETags even with identical content.
        if (!crc.isNullOrBlank() && !other.crc.isNullOrBlank()) return crc == other.crc
        return !tag.isNullOrBlank() && tag == other.tag
    }
}

private fun ObjectMeta.revision() = Revision(size, eTag?.trim('"'), lastModifiedMillis, crc64)

@Serializable
private data class Receipt(val original: Revision, val destination: Revision? = null, val removed: Boolean = false)

@OptIn(ExperimentalSerializationApi::class)
private inline fun <reified T> File.load(): T = inputStream().buffered().use { AppJson.decodeFromStream<T>(it) }

@OptIn(ExperimentalSerializationApi::class)
private inline fun <reified T> File.save(value: T) {
    parentFile?.mkdirs()
    val temp = File(parentFile, "$name.tmp")
    temp.outputStream().use {
        AppJson.encodeToStream(value, it)
        it.fd.sync()
    }
    // renameTo cannot replace an existing file on every platform (e.g. a JVM on Windows); Files.move can.
    try {
        Files.move(temp.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: Exception) {
        throw IOException("无法保存任务进度", e)
    }
}

private fun unsafeCleanup(): Nothing = throw appError(
    ErrorKind.Unknown, "无法确认文件未变更",
    "原文件或目标文件已变更，或缺少复制记录。为保护数据，已停止删除。请核对两处文件后再处理。",
)

private fun missingCopy(): Nothing = throw appError(
    ErrorKind.NotFound, "目标文件不存在", "找不到已复制的文件，已停止删除。请检查目标位置。",
)

internal class CopyOperation(
    private val gw: OssGateway,
    private val bucket: BucketRef,
    private val directory: File,
) {
    private fun receipt(index: Int) = File(directory, "receipts/${index / 512}/$index.json")

    suspend fun execute(
        payload: CopyPayload,
        sink: ProgressSink,
        /** Persist the phase before the first delete; check for pause/cancellation before every delete. */
        prepareCleanup: suspend () -> Unit,
        checkRunning: suspend () -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (payload.keptBoth || payload.specs.isEmpty()) unsafeCleanup()
        val manifest = File(directory, "copy-plan.json")
        val plan = when {
            manifest.exists() -> manifest.load<CopyPlan>()
            payload.readyToDelete || File(directory, "receipts").exists() -> unsafeCleanup()
            else -> CopyPlan(payload.specs, expand(payload.specs)).also { manifest.save(it) }
        }
        if (plan.specs != payload.specs || plan.items.isEmpty()) unsafeCleanup()
        val items = plan.items
        val receipts = items.indices.map { i ->
            receipt(i).takeIf { it.exists() }?.let { it.load<Receipt>() }
        }.toMutableList()
        if (payload.readyToDelete && receipts.any { it == null }) unsafeCleanup()
        sink.total = items.sumOf { it.size }
        sink.partsTotal = items.size
        sink.partsDone = receipts.count { it != null }
        sink.base = items.indices.sumOf { i -> if (receipts[i] == null) 0L else items[i].size }
        sink.done = sink.base

        for ((i, item) in items.withIndex()) {
            coroutineContext.ensureActive()
            if (receipts[i] != null) continue
            val original = head(item.source)?.revision() ?: throw OssException(OssErrorKind.NoSuchKey)
            if (payload.deleteSource && (original.tag.isNullOrBlank() || original.size != item.size ||
                    item.eTag?.trim('"') != original.tag ||
                    (item.modified != null && original.modified?.div(1000) != item.modified / 1000))) unsafeCleanup()
            // A conflict is never evidence of our own copy, even with an identical ETag.
            mapErrors(ErrorContext(bucket.name, item.target, "oss:PutObject")) {
                gw.copyObject(bucket, item.source, item.target, forbidOverwrite = true, onProgress = sink.listener)
            }
            val ack = Receipt(original)
            receipt(i).save(ack)
            receipts[i] = ack
            sink.base += item.size
            sink.done = sink.base
            sink.partsDone = (sink.partsDone ?: 0) + 1
        }
        if (!payload.deleteSource) return@withContext
        if (!payload.readyToDelete) prepareCleanup()

        for ((i, item) in items.withIndex()) {
            coroutineContext.ensureActive()
            val ack = receipts[i] ?: unsafeCleanup()
            if (ack.removed) continue
            val dest = head(item.target)?.revision() ?: missingCopy()
            if (!ack.original.sameContent(dest) || ack.destination?.let { it != dest } == true) unsafeCleanup()
            val verified = ack.copy(destination = dest)
            if (ack.destination == null) receipt(i).save(verified)
            val live = head(item.source)?.revision()
            if (live != null) {
                if (live != ack.original) unsafeCleanup()
                checkRunning()
                coroutineContext.ensureActive()
                // Do not accumulate a batch of stale checks. Check each source immediately before deleting it.
                mapErrors(ErrorContext(bucket.name, item.source, "oss:DeleteObject")) {
                    val result = gw.deleteObjects(bucket, listOf(item.source))
                    if (item.source !in result.deleted || item.source in result.failed) {
                        val code = result.failed[item.source]
                        throw OssException(ErrorMapper.kindFromCode(code), code = code, deniedAction = "oss:DeleteObject")
                    }
                }
            }
            // A lost delete response may leave no source. The destination was verified above.
            receipt(i).save(verified.copy(removed = true))
        }
    }

    private suspend fun head(key: String): ObjectMeta? = try {
        gw.headObject(bucket, key)
    } catch (e: OssException) {
        if (e.kind == OssErrorKind.NoSuchKey) null
        else throw AppException(ErrorMapper.fromOss(e, ErrorContext(bucket.name, key, "oss:GetObject")), e)
    }

    private suspend fun expand(specs: List<CopySpecDto>): List<PlannedObject> {
        val items = mutableListOf<PlannedObject>()
        for (spec in specs) {
            val before = items.size
            val source = spec.sourceKey
            head(source)?.let { items += PlannedObject(source, spec.targetKey, it.size, it.eTag, it.lastModifiedMillis) }
            if (source.endsWith('/')) {
                var token: String? = null
                do {
                    val page = mapErrors(ErrorContext(bucket.name, source, "oss:ListObjects")) {
                        gw.listObjects(bucket, source, null, token, 1000)
                    }
                    for (e in page.objects) {
                        if (e.key == source || !e.key.startsWith(source)) continue
                        val target = spec.targetKey + e.key.removePrefix(source)
                        items += PlannedObject(e.key, target, e.size, e.eTag, e.lastModifiedMillis)
                    }
                    token = page.nextContinuationToken
                } while (token != null)
            }
            if (items.size == before) throw OssException(OssErrorKind.NoSuchKey)
        }
        return items.distinct()
    }
}
