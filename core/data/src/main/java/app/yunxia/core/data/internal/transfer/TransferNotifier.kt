package app.yunxia.core.data.internal.transfer

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.internal.DefaultDataGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In-process concurrency gate whose limit follows settings.concurrentTransfers. */
internal class DynamicLimiter(private val limit: () -> Int) {
    private var running = 0
    private val version = MutableStateFlow(0L)
    private val lock = Any()

    suspend fun <T> withPermit(onWait: suspend () -> Unit = {}, block: suspend () -> T): T {
        var waited = false
        while (true) {
            val seen = version.value
            val acquired = synchronized(lock) {
                if (running < limit().coerceAtLeast(1)) { running++; true } else false
            }
            if (acquired) break
            if (!waited) { waited = true; onWait() }
            version.first { it != seen }
        }
        try {
            return block()
        } finally {
            synchronized(lock) { running-- }
            version.update { it + 1 }
        }
    }

    fun limitChanged() = version.update { it + 1 }
}

/** Live progress of one running task, for the shared notification. */
internal data class LiveProgress(
    val accountId: String, val name: String, val operation: TransferDirection, val done: Long, val total: Long,
    /** Quick uploads show their progress even while another account is current. */
    val alwaysVisible: Boolean = false,
)

/** The single ongoing "传输" notification shared by all running transfer workers. */
internal class TransferNotifier(private val context: Context, private val currentAccount: () -> String?) {
    private val live = LinkedHashMap<String, LiveProgress>()
    private val mutex = Mutex()
    private var lastPost = 0L

    init {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("传输")
                .setDescription("上传、下载等后台任务的进度")
                .setShowBadge(false)
                .build(),
        )
    }

    suspend fun foregroundInfo(): ForegroundInfo {
        val n = mutex.withLock { build() }
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
    }

    suspend fun update(id: String, progress: LiveProgress, force: Boolean = false) {
        mutex.withLock {
            live[id] = progress
            val now = System.currentTimeMillis()
            if (!force && now - lastPost < 1000) return
            lastPost = now
            post(build())
        }
    }

    suspend fun refreshAccount() = mutex.withLock {
        if (live.isNotEmpty()) post(build())
    }

    suspend fun remove(id: String) {
        mutex.withLock {
            live.remove(id)
            if (live.isNotEmpty()) {
                post(build())
            } else {
                // Posted by notify() when the worker could not go foreground: it would stay "ongoing" forever.
                // (A foreground-service notification ignores this and is removed by WorkManager instead.)
                runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
            }
        }
    }

    private fun post(n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n) }
    }

    private fun build(): Notification {
        val accountId = currentAccount()
        val items = live.values.filter { it.accountId == accountId || it.alwaysVisible }
        val total = items.sumOf { it.total.coerceAtLeast(0) }
        val done = items.sumOf { it.done.coerceAtLeast(0) }
        val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
        val title = when {
            items.isEmpty() -> if (live.isEmpty()) "正在准备传输" else "正在后台传输"
            items.size == 1 -> "正在${items[0].operation.label} ${items[0].name}"
            else -> "正在传输 ${items.size} 项"
        }
        val text = if (total > 0) "$percent% · ${formatSize(done)} / ${formatSize(total)}" else "请稍候"
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val pauseAll = PendingIntent.getBroadcast(
            context, 1,
            Intent(context, TransferActionReceiver::class.java).setAction(ACTION_PAUSE_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val upload = items.firstOrNull()?.operation != TransferDirection.Download
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(if (upload) android.R.drawable.stat_sys_upload else android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(launch)
            .apply { if (items.isNotEmpty()) addAction(0, "全部暂停", pauseAll) }
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "transfers"
        const val NOTIFICATION_ID = 0x7A11
        const val ACTION_PAUSE_ALL = "app.yunxia.core.data.action.PAUSE_ALL"
    }
}

internal fun formatSize(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return when {
        i == 0 -> "$bytes B"
        v < 100 -> String.format(java.util.Locale.US, "%.1f %s", v, units[i])
        else -> "${v.toLong()} ${units[i]}"
    }
}

/** Handles the notification's 全部暂停 action. */
internal class TransferActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TransferNotifier.ACTION_PAUSE_ALL) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                DefaultDataGraph.get(context).transferRepository.pauseAllShown()
            } finally {
                pending.finish()
            }
        }
    }
}
