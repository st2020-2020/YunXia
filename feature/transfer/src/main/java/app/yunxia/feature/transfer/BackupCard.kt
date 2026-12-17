package app.yunxia.feature.transfer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.designsystem.component.TransferProgressBar
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme

/** What the 「相册备份」 summary card at the top of the transfer list shows. */
internal data class BackupCardUi(
    val stateText: String,
    /** Null when there is nothing to measure (not running, or the total is not known yet). */
    val progress: Float?,
    /** Null hides the button (NeedsAttention is fixed on the backup page). */
    val toggle: BackupToggle?,
    val attention: Boolean = false,
)

internal enum class BackupToggle(val label: String) { Pause("暂停"), Resume("继续") }

/** Null when the card should not be shown (backup off, idle, or waiting for a permission). */
internal fun backupCardOf(status: BackupStatus): BackupCardUi? {
    val total = status.runTotal
    val progress = if (total > 0) (status.runDone.toFloat() / total).coerceIn(0f, 1f) else null
    return when (status.state) {
        BackupState.Running -> BackupCardUi(
            stateText = if (total > 0) "正在备份 ${status.runDone} / $total" else "正在备份",
            progress = progress, toggle = BackupToggle.Pause,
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

@Composable
internal fun BackupSummaryCard(
    ui: BackupCardUi,
    onOpen: () -> Unit,
    onToggle: (BackupToggle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = if (ui.attention) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer
    Surface(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp), color = container,
    ) {
        Column(
            Modifier.clickable(onClickLabel = "打开相册备份", role = Role.Button, onClick = onOpen)
                .padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
        ) {
            Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (ui.attention) YunxiaIcons.Warning else YunxiaIcons.Camera, null, Modifier.size(24.dp))
                Column(Modifier.weight(1f)) {
                    Text("相册备份", style = MaterialTheme.typography.titleSmall)
                    Text(
                        ui.stateText, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                ui.toggle?.let { t -> TextButton(onClick = { onToggle(t) }, Modifier.heightIn(min = 48.dp)) { Text(t.label) } }
            }
            ui.progress?.let { TransferProgressBar(it, Modifier.padding(end = 8.dp, bottom = 8.dp)) }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BackupSummaryCardPreview() = YunxiaTheme {
    Column {
        BackupSummaryCard(
            backupCardOf(BackupStatus(BackupState.Running, runDone = 23, runTotal = 120))!!, {}, {},
        )
        BackupSummaryCard(backupCardOf(BackupStatus(BackupState.Paused, pendingCount = 97))!!, {}, {})
    }
}

@Preview(showBackground = true)
@Composable
private fun BackupSummaryCardAttentionDarkPreview() = YunxiaTheme(darkTheme = true) {
    BackupSummaryCard(backupCardOf(BackupStatus(BackupState.NeedsAttention))!!, {}, {})
}
