package app.yunxia.core.data.internal.backup

import android.content.Context
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.internal.DefaultDataGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Uploads pending media; all logic lives in [BackupEngine]. */
internal class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = DefaultDataGraph.get(applicationContext).backupRepository.engine.run(this)

    override suspend fun getForegroundInfo() =
        DefaultDataGraph.get(applicationContext).backupRepository.notifier.foregroundInfo(RunProgress(active = true, scanning = true))
}

/**
 * Wakes the backup up: either a media-library change (content URI trigger, re-registered on every run,
 * the standard WorkManager pattern) or the 6-hour safety net. It only enqueues [BackupWorker], which
 * carries the Wi-Fi / charging / battery constraints.
 */
internal class BackupTriggerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = DefaultDataGraph.get(applicationContext).backupRepository
        if (repo.isActive()) {
            // The observer re-registers itself (queued after this run). The periodic safety net also makes sure
            // an observer exists (KEEP), in case a previous chain was lost.
            repo.scheduler.observeMediaChanges(afterCurrent = inputData.getBoolean(KEY_OBSERVER, false))
        }
        // Never fail: a failed observer would also fail the observer queued after it, and media changes would go
        // unnoticed until the next app start. The periodic run catches up on anything missed here.
        try {
            repo.onTrigger()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        return Result.success()
    }

    companion object {
        const val KEY_OBSERVER = "observer"
    }
}

/** Owns the unique work names and constraints of the backup. */
internal class BackupScheduler(private val context: Context) {
    private val workManager by lazy { WorkManager.getInstance(context) }

    /** Ensures the triggers exist and optionally enqueues a run. */
    fun activate(config: BackupConfig, run: ExistingWorkPolicy?) {
        observeMediaChanges(afterCurrent = false)
        workManager.enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BackupTriggerWorker>(6, TimeUnit.HOURS).addTag(TAG).build(),
        )
        if (run != null) enqueueRun(config, run)
    }

    /**
     * A media change or the periodic check wants a run. A waiting run (constraints, retry backoff) is kept.
     * A run that is already uploading is kept too, but a follow-up is queued after it: its last rescan may
     * have happened before this change, and KEEP alone would drop the new photo until the next 6-hour check.
     */
    suspend fun requestRun(config: BackupConfig) {
        val states = workManager.getWorkInfosForUniqueWorkFlow(RUN).first().map { it.state }
        enqueueRun(config, triggerPolicy(states))
    }

    /** KEEP leaves a running run (it rescans before finishing) or its retry backoff alone; REPLACE restarts now. */
    fun enqueueRun(config: BackupConfig, policy: ExistingWorkPolicy) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (config.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(config.chargingOnly)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(RUN, policy, request)
    }

    /**
     * Content URI triggers fire once; the trigger worker registers the next one. Called from inside that
     * worker, APPEND_OR_REPLACE queues the new observer after the one that is finishing.
     */
    fun observeMediaChanges(afterCurrent: Boolean) {
        val constraints = Constraints.Builder()
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            // Batch bursts (a series of shots) but still start well within a minute.
            .setTriggerContentUpdateDelay(Duration.ofSeconds(5))
            .setTriggerContentMaxDelay(Duration.ofSeconds(30))
            .build()
        val request = OneTimeWorkRequestBuilder<BackupTriggerWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(BackupTriggerWorker.KEY_OBSERVER to true))
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(
            OBSERVER, if (afterCurrent) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, request,
        )
    }

    fun cancelRun() {
        workManager.cancelUniqueWork(RUN)
    }

    fun cancelAll() {
        workManager.cancelUniqueWork(RUN)
        workManager.cancelUniqueWork(OBSERVER)
        workManager.cancelUniqueWork(PERIODIC)
    }

    fun runRunning(): Flow<Boolean> =
        workManager.getWorkInfosForUniqueWorkFlow(RUN).map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }

    companion object {
        /** See [requestRun]: append one follow-up behind a running run, otherwise keep what is queued. */
        fun triggerPolicy(states: List<WorkInfo.State>): ExistingWorkPolicy {
            val running = states.any { it == WorkInfo.State.RUNNING }
            val queued = states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
            return if (running && !queued) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP
        }

        const val TAG = "yunxia-backup"
        const val RUN = "backup-run"
        const val OBSERVER = "backup-observer"
        const val PERIODIC = "backup-periodic"
    }
}
