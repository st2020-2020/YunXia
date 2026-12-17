package app.yunxia.core.data.internal.backup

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
import app.yunxia.core.data.internal.DefaultDataGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The ongoing 「相册备份 · 23 / 120」 notification of the backup worker, with a 暂停 action. */
internal class BackupNotifier(private val context: Context) {

    init {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("相册备份")
                .setDescription("相册自动备份的进度")
                .setShowBadge(false)
                .build(),
        )
    }

    fun foregroundInfo(progress: RunProgress): ForegroundInfo {
        val n = build(progress)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
    }

    /** Updates the notification in place (also when it belongs to the foreground service). */
    fun update(progress: RunProgress) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, build(progress)) }
    }

    /** Removes a notification posted without a foreground service; WorkManager removes the service's own. */
    fun cancel() {
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
    }

    private fun build(p: RunProgress): Notification {
        val title = if (p.total > 0) "相册备份 · ${p.done} / ${p.total}" else "相册备份"
        val text = when {
            p.currentName != null -> p.currentName
            p.scanning -> "正在检查相册"
            else -> "正在准备"
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            it.setAction(ACTION_OPEN_BACKUP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            PendingIntent.getActivity(context, REQUEST_OPEN, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val pause = PendingIntent.getBroadcast(
            context, REQUEST_PAUSE,
            Intent(context, BackupActionReceiver::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(p.total.coerceAtLeast(0), p.done.coerceIn(0, p.total.coerceAtLeast(0)), p.total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(launch)
            .addAction(0, "暂停", pause)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "backup"
        const val NOTIFICATION_ID = 0x7A12
        const val ACTION_PAUSE = "app.yunxia.core.data.action.PAUSE_BACKUP"
        /** MainActivity opens the 相册备份 page for it. */
        const val ACTION_OPEN_BACKUP = "app.yunxia.action.OPEN_BACKUP"
        private const val REQUEST_PAUSE = 0x7A12
        private const val REQUEST_OPEN = 0x7A13
    }
}

/** Handles the notification's 暂停 action: the same persisted pause as the settings page. */
internal class BackupActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BackupNotifier.ACTION_PAUSE) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                DefaultDataGraph.get(context).backupRepository.pause()
            } finally {
                pending.finish()
            }
        }
    }
}
