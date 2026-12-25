package app.yunxia.core.data

/** What the backup folder on the home page and in the transfer list says. */
data class BackupCardUi(
    val stateText: String,
    /** Null when there is nothing to measure (not running, or the total is not known yet). */
    val progress: Float?,
    /** Null hides the button (NeedsAttention is fixed on the backup page). */
    val toggle: BackupToggle?,
    val attention: Boolean = false,
    /** Photos are being uploaded right now. */
    val running: Boolean = false,
)

enum class BackupToggle(val label: String) { Pause("暂停"), Resume("继续") }

/** Null when the card should not be shown (backup off, idle, or waiting for a permission). */
fun backupCardOf(status: BackupStatus): BackupCardUi? {
    val total = status.runTotal
    val progress = if (total > 0) (status.runDone.toFloat() / total).coerceIn(0f, 1f) else null
    return when (status.state) {
        BackupState.Running -> BackupCardUi(
            stateText = if (total > 0) "正在备份 ${status.runDone} / $total" else "正在备份",
            progress = progress, toggle = BackupToggle.Pause, running = true,
        )
        BackupState.Scanning -> BackupCardUi("正在检查新照片", null, BackupToggle.Pause)
        BackupState.WaitingForWifi -> BackupCardUi(waiting("等待 Wi-Fi", status), null, BackupToggle.Pause)
        BackupState.WaitingForCharging -> BackupCardUi(waiting("等待充电", status), null, BackupToggle.Pause)
        BackupState.WaitingForNetwork -> BackupCardUi(waiting("等待网络", status), null, BackupToggle.Pause)
        BackupState.Paused -> BackupCardUi(waiting("已暂停", status), null, BackupToggle.Resume)
        BackupState.NeedsAttention -> BackupCardUi("备份已停止，点这里查看原因", null, null, attention = true)
        BackupState.Off, BackupState.Idle, BackupState.NeedsPermission -> null
    }
}

private fun waiting(label: String, status: BackupStatus) =
    if (status.pendingCount > 0) "$label · 待备份 ${status.pendingCount}" else label
