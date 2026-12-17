package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.UiError

/** Everything [BackupStatusDeriver] looks at; each field comes from its own flow. */
internal data class StatusInputs(
    val config: BackupConfig,
    val permissions: MediaPermissions,
    /** Set when a run stopped on a problem the user must fix. */
    val attention: UiError?,
    val paused: Boolean,
    /** WorkManager reports the backup run as RUNNING. */
    val workRunning: Boolean,
    val counts: BackupCounts,
    val progress: RunProgress,
    /** The UI-side index refresh (MediaStore → backup.db) is in progress. */
    val indexing: Boolean,
    val device: DeviceConditions,
    val lastCompletedAtMillis: Long?,
)

/**
 * Turns the inputs into the one [BackupStatus] the UI shows.
 * Precedence: Off > NeedsPermission > NeedsAttention > Paused > Running/Scanning > Waiting… > Idle.
 */
internal object BackupStatusDeriver {

    val INCOMPLETE_CONFIG = UiError(
        kind = ErrorKind.NotFound,
        title = "备份设置不完整",
        message = "请选择要备份的相册，以及备份到的账号和文件夹。",
    )

    fun derive(i: StatusInputs): BackupStatus {
        val base = BackupStatus(
            backedUpCount = i.counts.done,
            pendingCount = i.counts.pending,
            pendingBytes = i.counts.pendingBytes,
            failedCount = i.counts.failed,
            lastCompletedAtMillis = i.lastCompletedAtMillis,
            partialMediaAccess = i.permissions.partial,
            locationRedacted = i.permissions.locationRedacted,
        )
        val c = i.config
        val running = i.workRunning || i.progress.active
        return when {
            // Off may still carry why it was turned off (target account deleted).
            !c.enabled -> base.copy(state = BackupState.Off, error = i.attention)
            !i.permissions.canRead -> base.copy(state = BackupState.NeedsPermission)
            i.attention != null -> base.copy(state = BackupState.NeedsAttention, error = i.attention)
            !c.configured -> base.copy(state = BackupState.NeedsAttention, error = INCOMPLETE_CONFIG)
            i.paused -> base.copy(state = BackupState.Paused)
            running && i.progress.scanning && i.progress.total == 0 -> base.copy(state = BackupState.Scanning)
            running -> base.copy(
                state = BackupState.Running,
                runDone = i.progress.done,
                runTotal = i.progress.total,
                currentName = i.progress.currentName,
            )
            i.indexing && i.counts.isEmpty -> base.copy(state = BackupState.Scanning)
            i.counts.pending > 0 -> base.copy(state = waitingState(c, i.device))
            else -> base.copy(state = BackupState.Idle)
        }
    }

    /** Best-effort reason why pending items are not uploading; Idle when every constraint looks met. */
    fun waitingState(config: BackupConfig, device: DeviceConditions): BackupState = when {
        config.wifiOnly && (!device.online || !device.unmetered) -> BackupState.WaitingForWifi
        !device.online -> BackupState.WaitingForNetwork
        config.chargingOnly && !device.charging -> BackupState.WaitingForCharging
        else -> BackupState.Idle
    }
}
