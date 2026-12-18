package app.yunxia.feature.transfer

import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.TransferTask
import app.yunxia.core.data.UiError
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.format.formatEta
import app.yunxia.core.designsystem.format.formatShortDate
import app.yunxia.core.designsystem.format.formatSpeed

/**
 * Tasks split into the three sections. Cancelled tasks are not shown, except uploads that were skipped
 * because of a name clash (Cancelled with an error such as 「已跳过」): those are listed as finished.
 */
internal data class TaskBuckets(
    val running: List<TransferTask>,
    val finished: List<TransferTask>,
    val failed: List<TransferTask>,
)

internal fun partitionTasks(tasks: List<TransferTask>): TaskBuckets = TaskBuckets(
    running = tasks.filter {
        when (it.status) {
            TransferStatus.Queued, TransferStatus.Running, TransferStatus.Paused, TransferStatus.WaitingForWifi, TransferStatus.WaitingForNetwork -> true
            else -> false
        }
    },
    finished = tasks.filter { it.status == TransferStatus.Completed || isSkipped(it) },
    failed = tasks.filter { it.status == TransferStatus.Failed },
)

/** Upload skipped by the 跳过 conflict policy (the engine records it as Cancelled with an error). */
internal fun isSkipped(task: TransferTask): Boolean = task.status == TransferStatus.Cancelled && task.error != null

/**
 * Object counts (done, total) of delete / copy / move tasks; the engine keeps bytes in done/totalBytes
 * and the number of objects in partsDone/partsTotal for these.
 */
private fun objectCounts(task: TransferTask): Pair<Long, Long>? {
    if (task.direction == TransferDirection.Upload || task.direction == TransferDirection.Download) return null
    val total = task.partsTotal?.takeIf { it > 0 } ?: return null
    return (task.partsDone ?: 0).toLong() to total.toLong()
}

/** (done, total) the progress bar follows: bytes, or object counts for deletes / byte-less copies. */
private fun progressUnits(task: TransferTask): Pair<Long, Long> {
    val counts = objectCounts(task)
    return if (counts != null && (task.direction == TransferDirection.Delete || task.totalBytes <= 0)) counts
    else task.doneBytes to task.totalBytes
}

internal fun progressFraction(task: TransferTask): Float {
    val (done, total) = progressUnits(task)
    return if (total <= 0) 0f else (done.toDouble() / total).toFloat().coerceIn(0f, 1f)
}

/** Whole percent, rounded down so "100%" only shows when the transfer is really complete. */
internal fun progressPercent(task: TransferTask): Int {
    val (done, total) = progressUnits(task)
    return if (total <= 0) 0 else (done.toDouble() / total * 100).toInt().coerceIn(0, 100)
}

/** "2.1 / 3.4 MB" — the unit is written once when both sides share it, otherwise "900 KB / 1.2 MB". */
internal fun formatProgressBytes(done: Long, total: Long): String {
    val d = formatBytes(done)
    val t = formatBytes(total)
    val dUnit = d.substringAfterLast(' ')
    val tUnit = t.substringAfterLast(' ')
    return if (dUnit == tUnit) "${d.substringBeforeLast(' ')} / $t" else "$d / $t"
}

private fun progressParts(task: TransferTask, withSpeed: Boolean): String {
    val parts = mutableListOf("${progressPercent(task)}%")
    val counts = objectCounts(task)
    if (task.direction == TransferDirection.Delete || task.totalBytes <= 0) {
        if (counts != null) parts += "${counts.first} / ${counts.second} 个"
        return parts.joinToString(" · ")
    }
    parts += formatProgressBytes(task.doneBytes, task.totalBytes)
    if (withSpeed && task.bytesPerSecond > 0) {
        parts += formatSpeed(task.bytesPerSecond)
        val remaining = task.totalBytes - task.doneBytes
        if (remaining > 0) parts += formatEta((remaining + task.bytesPerSecond - 1) / task.bytesPerSecond)
    }
    val total = task.partsTotal
    val done = task.partsDone
    if (counts != null) {
        if (counts.second > 1) parts += "${counts.first} / ${counts.second} 个文件"
    } else if (total != null && total > 1 && done != null) {
        parts += "分片 $done / $total"
    }
    return parts.joinToString(" · ")
}

/** The grey line under the progress bar, e.g. `62% · 2.1 / 3.4 MB · 1.2 MB/s · 还剩 3 秒 · 分片 74 / 320`. */
internal fun statusLine(task: TransferTask, now: Long = System.currentTimeMillis()): String = when (task.status) {
    TransferStatus.Running -> if (task.pendingSourceDelete) "正在核对并删除原文件" else progressParts(task, withSpeed = true)
    TransferStatus.Queued -> if (task.totalBytes > 0) "排队中 · ${formatBytes(task.totalBytes)}" else "排队中"
    TransferStatus.Paused -> "已暂停 · ${progressParts(task, withSpeed = false)}"
    TransferStatus.WaitingForNetwork -> "等待网络恢复"
    TransferStatus.WaitingForWifi ->
        if (task.totalBytes > 0) "等待 Wi-Fi · ${formatBytes(task.totalBytes)}" else "等待 Wi-Fi"
    TransferStatus.Completed -> listOfNotNull(
        if (task.keptBoth) "已保留两份" else null,
        task.totalBytes.takeIf { it > 0 && task.direction != TransferDirection.Delete }?.let { formatBytes(it) },
        formatShortDate(task.finishedAtMillis ?: task.createdAtMillis, now),
    ).joinToString(" · ")
    TransferStatus.Failed -> task.error?.title ?: "传输失败"
    TransferStatus.Cancelled -> task.error?.title ?: "已取消"
}

/** Folder prefix (ending in "/", "" at the root) that contains [key]; a trailing "/" key is treated as a folder itself. */
internal fun containingPrefix(key: String): String {
    val parent = key.trimEnd('/').substringBeforeLast('/', "")
    return if (parent.isEmpty()) "" else "$parent/"
}

internal fun containingLocation(task: TransferTask): Location = Location(task.bucket, containingPrefix(task.key))

/** Mono path line: 「→ bucket/prefix/」 for uploads, 「← bucket/prefix/」 for downloads. */
internal fun pathLine(task: TransferTask): String {
    val path = "${task.bucket.name}/${containingPrefix(task.key)}"
    return when (task.direction) {
        TransferDirection.Upload, TransferDirection.Copy, TransferDirection.Move, TransferDirection.Rename -> "→ $path"
        TransferDirection.Download -> "← $path"
        TransferDirection.Delete -> path
    }
}

internal enum class TransferSection(val label: String) {
    Running("正在传输"), Attention("需要处理"), Finished("已完成")
}

/** A single ordered group spans all statuses, so a half-finished batch never splits into sections. */
internal data class TransferGroup(val id: String, val tasks: List<TransferTask>) {
    val first = tasks.first()
    val batch = tasks.size > 1
    /** Vault transfer (0.7): encrypted on upload, decrypted on download. No share links. */
    val encrypted = tasks.any { it.encrypted }
    val direction = first.direction
    val operation = direction.label
    val title = if (batch) "${tasks.size} 个文件" else first.displayName
    val completed = tasks.filter { it.status == TransferStatus.Completed }
    val failed = tasks.filter { it.status == TransferStatus.Failed }
    val active = tasks.filter { it.status != TransferStatus.Completed && it.status != TransferStatus.Failed && !isSkipped(it) }
    val skipped = tasks.count(::isSkipped)
    val total = tasks.sumOf { it.totalBytes.coerceAtLeast(0) }
    val paused = active.isNotEmpty() && active.all { it.status == TransferStatus.Paused }
    val offline = active.any { it.status == TransferStatus.WaitingForNetwork }
    val waitingForWifi = active.any { it.status == TransferStatus.WaitingForWifi }
    val partial = first.pendingSourceDelete && first.status == TransferStatus.Failed
    val section = when {
        active.isNotEmpty() -> TransferSection.Running
        failed.isNotEmpty() -> TransferSection.Attention
        else -> TransferSection.Finished
    }
    val progress: Float = when {
        section == TransferSection.Finished -> 1f
        !batch -> progressFraction(first)
        tasks.all { it.totalBytes > 0 } -> {
            val done = tasks.sumOf {
                if (it.status == TransferStatus.Completed || isSkipped(it)) it.totalBytes
                else it.doneBytes.coerceIn(0, it.totalBytes)
            }
            (done.toDouble() / total).toFloat()
        }
        else -> (completed.size + skipped).toFloat() / tasks.size
    }
    val percent = (progress * 100).toInt().coerceIn(0, if (section == TransferSection.Finished) 100 else 99)
    val result = buildList {
        if (batch || completed.isNotEmpty()) add("成功 ${completed.size} 项")
        if (failed.isNotEmpty()) add("失败 ${failed.size} 项")
        if (skipped > 0) add("跳过 $skipped 项")
    }.joinToString("，")
    val status = when {
        partial -> "${operation}未完成"
        first.keptBoth -> "已保留两份"
        section == TransferSection.Attention && completed.isNotEmpty() -> "部分上传失败"
        section == TransferSection.Attention -> "${operation}失败"
        section == TransferSection.Finished && skipped == tasks.size -> "已跳过"
        section == TransferSection.Finished -> if (batch) result else "已完成"
        paused -> "已暂停"
        offline -> "等待网络"
        waitingForWifi -> "等待 Wi-Fi"
        active.none { it.status == TransferStatus.Running } -> "排队中"
        first.pendingSourceDelete -> "正在核对并删除原文件"
        else -> "${operation}中"
    }
    val explanation = when {
        partial && first.error?.kind == ErrorKind.AccessDenied ->
            if (first.partsTotal == 1) "文件已复制，原文件仍在。" else "目标文件已复制，原文件未全部删除。"
        partial -> "复制已完成，原文件的清理尚未确认。"
        batch -> result
        direction in listOf(TransferDirection.Move, TransferDirection.Rename) && (first.partsDone ?: 0) > 0 ->
            "已复制 ${first.partsDone} 项，未删除原文件。"
        else -> first.error?.title ?: "请查看任务详情。"
    }
}

internal fun groupTransfers(tasks: List<TransferTask>): List<TransferGroup> = tasks
    .filterNot { it.status == TransferStatus.Cancelled && !isSkipped(it) }
    .groupBy { task ->
        if (task.direction == TransferDirection.Upload && !task.batchId.isNullOrBlank()) "upload:${task.accountId}:${task.batchId}"
        else "task:${task.id}"
    }
    .map { (id, group) -> TransferGroup(id, group.sortedBy { it.createdAtMillis }) }
    .sortedByDescending { it.tasks.last().createdAtMillis }

/** Extra line under a vault-related failure, or null for ordinary errors. */
internal fun vaultErrorHint(kind: ErrorKind): String? = when (kind) {
    ErrorKind.VaultLocked -> "解锁保险箱后重试"
    ErrorKind.Tampered -> "内容校验没有通过，已停止解密，不会保存被篡改的内容。如果这个 Bucket 开启了版本控制，可以到历史版本中恢复较早的版本。"
    ErrorKind.WrongPassword -> "保险箱密码不正确，请解锁时重新输入。"
    else -> null
}

internal fun vaultErrorTitle(error: UiError): String = when (error.kind) {
    ErrorKind.VaultLocked -> "保险箱已锁定"
    ErrorKind.Tampered -> "文件已损坏或被篡改"
    else -> error.title
}

/** 复制链接 only makes sense for completed, unencrypted uploads. */
internal fun linkableFiles(tasks: List<TransferTask>): List<TransferTask> = tasks.filterNot { it.encrypted }
