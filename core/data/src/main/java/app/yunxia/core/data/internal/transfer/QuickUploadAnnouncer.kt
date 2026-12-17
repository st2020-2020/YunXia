package app.yunxia.core.data.internal.transfer

import android.Manifest
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.internal.transfer.db.TransferDao
import app.yunxia.core.data.internal.transfer.db.TransferEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Outcome of a finished quick-upload batch. */
internal data class QuickBatchResult(
    /** Formatted links of the uploaded files, in the picked order. */
    val links: List<String>,
    val uploaded: Int,
    val failed: Int,
) {
    /** What goes on the clipboard: one link per line. */
    val clipboardText: String get() = links.joinToString("\n")

    /** Notification title and text; null when there is nothing to say (everything was cancelled). */
    fun message(): Pair<String, String>? {
        val failures = if (failed > 0) "$failed 个上传失败，点按查看原因" else null
        return when {
            links.isNotEmpty() -> "已复制 ${links.size} 个链接" to (failures ?: "可以直接粘贴使用")
            uploaded > 0 -> "已上传 $uploaded 个文件" to (failures ?: "点按打开云匣")
            failed > 0 -> "$failed 个上传失败" to "点按打开云匣查看原因"
            else -> null
        }
    }

    companion object {
        /**
         * Null while any task of the batch is still unfinished (queued, running, paused, waiting) or still inside
         * its worker ([inFlight]): a worker marks its upload Completed before it stores the link.
         */
        fun of(rows: List<TransferEntity>, inFlight: Set<String> = emptySet()): QuickBatchResult? {
            if (rows.isEmpty()) return null
            if (rows.any { it.status !in FINISHED_STATUSES || it.id in inFlight }) return null
            val sorted = rows.sortedBy { it.createdAtMillis }
            val done = sorted.filter { it.status == TransferStatus.Completed.name }
            return QuickBatchResult(
                links = done.mapNotNull { it.copiedLink?.takeIf(String::isNotBlank) },
                uploaded = done.size,
                failed = sorted.count { it.status == TransferStatus.Failed.name },
            )
        }

        private val FINISHED_STATUSES = setOf(TransferStatus.Completed.name, TransferStatus.Failed.name, TransferStatus.Cancelled.name)
    }
}

/**
 * Copies all links of a quick-upload batch once its last task has finished and posts 「已复制 N 个链接」.
 * Single tasks only store their link ([TransferEngine] skips its per-task clipboard copy for quick uploads),
 * so the clipboard is written exactly once per completion of the batch. A retried batch is announced again.
 */
internal class QuickUploadAnnouncer(private val context: Context, private val dao: TransferDao) {
    private val mutex = Mutex()
    /** batchId → state last announced, so concurrent finishers announce once. */
    private val announced = HashMap<String, String>()
    /**
     * Tasks whose worker is between "Running" and its final [settle]. A worker marks the upload Completed
     * before it stores the link, so without this a sibling finishing in that window would copy a partial
     * list and the batch would be announced twice. Empty after process death, when the rows alone decide.
     */
    private val inFlight = HashSet<String>()
    private var channelCreated = false

    /** A worker started [taskId]; the batch is not settled before that worker calls [settle] with it. */
    suspend fun begin(taskId: String) = mutex.withLock { inFlight += taskId }

    /** [finishedTaskId]: the worker that just ended (null when called outside a worker, e.g. on cancel). */
    suspend fun settle(batchId: String, finishedTaskId: String? = null) = mutex.withLock {
        finishedTaskId?.let { inFlight -= it }
        val rows = dao.batch(batchId).filter { it.isQuickUpload() }
        val result = QuickBatchResult.of(rows, inFlight) ?: return@withLock
        // A link stored just after another task settled the batch triggers one more (complete) announcement.
        val signature = rows.joinToString { "${it.id}:${it.status}:${it.finishedAtMillis}:${it.copiedLink != null}" }
        if (announced[batchId] == signature) return@withLock
        announced[batchId] = signature
        if (result.links.isNotEmpty()) {
            withContext(Dispatchers.Main) {
                runCatching {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("云匣链接", result.clipboardText))
                }
            }
        }
        result.message()?.let { (title, text) -> notify(batchId, title, text) }
    }

    private fun notify(batchId: String, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = NotificationManagerCompat.from(context)
        if (!channelCreated) {
            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName("快速上传")
                    .setDescription("快速上传完成后复制链接的结果")
                    .setShowBadge(false)
                    .build(),
            )
            channelCreated = true
        }
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            it.setAction(ACTION_OPEN_TRANSFERS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            PendingIntent.getActivity(context, 2, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            // File names and links stay off the lock screen.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        runCatching { manager.notify(NOTIFICATION_TAG, batchId.hashCode(), notification) }
    }

    companion object {
        const val CHANNEL_ID = "quick_upload"
        private const val NOTIFICATION_TAG = "quick_upload"
        /** Same action the launcher shortcut uses; MainActivity opens the transfers tab for it. */
        const val ACTION_OPEN_TRANSFERS = "app.yunxia.action.OPEN_TRANSFERS"
    }
}
