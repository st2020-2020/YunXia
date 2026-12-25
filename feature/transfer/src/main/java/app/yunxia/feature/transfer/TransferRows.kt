package app.yunxia.feature.transfer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.BackupToggle
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferTask
import app.yunxia.core.designsystem.component.GalleryEase
import app.yunxia.core.designsystem.component.Pocket
import app.yunxia.core.designsystem.component.TransferProgressBar
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.format.formatShortDate
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.designsystem.theme.tint

internal class TransfersActions(
    val onUpload: (() -> Unit)? = null,
    val onTogglePauseAll: () -> Unit = {},
    val onToggle: (TransferGroup) -> Unit = {},
    val onRetryFailed: (TransferGroup) -> Unit = {},
    val onRetryDelete: (String) -> Unit = {},
    val onKeepBoth: (String) -> Unit = {},
    val onDownloadNow: (List<String>) -> Unit = {},
    val onRemove: (TransferGroup) -> Unit = {},
    val onClearFinished: () -> Unit = {},
    val onCopyLinks: (TransferGroup) -> Unit = {},
    val onOpen: (TransferTask) -> Unit = {},
    val onViewLocation: (TransferTask) -> Unit = {},
    val onViewSource: (TransferTask, String) -> Unit = { _, _ -> },
    val onDetails: (TransferGroup) -> Unit = {},
    val onShowError: (TransferTask) -> Unit = {},
    val onOpenBackup: () -> Unit = {},
    val onToggleBackup: (BackupToggle) -> Unit = {},
)

private fun directionIcon(direction: TransferDirection) = when (direction) {
    TransferDirection.Upload -> YunxiaIcons.Upload
    TransferDirection.Download -> YunxiaIcons.Download
    TransferDirection.Delete -> YunxiaIcons.Trash
    TransferDirection.Copy -> YunxiaIcons.Copy
    TransferDirection.Move -> YunxiaIcons.FolderMove
    TransferDirection.Rename -> YunxiaIcons.Edit
}

private fun directionTint(direction: TransferDirection) = when (direction) {
    TransferDirection.Upload -> TintRole.Family
    TransferDirection.Download -> TintRole.Backup
    TransferDirection.Delete -> TintRole.Alert
    TransferDirection.Copy, TransferDirection.Move, TransferDirection.Rename -> TintRole.Docs
}

@Composable
internal fun TransferRow(group: TransferGroup, now: Long, actions: TransfersActions) {
    val colors = MaterialTheme.colorScheme
    val muted = YunxiaTheme.colors.mutedText
    val task = group.first
    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "查看${group.operation}详情") {
        actions.onDetails(group)
    }.padding(horizontal = 24.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pocket((if (group.encrypted) TintRole.Vault else directionTint(group.direction)).tint, directionIcon(group.direction))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(group.title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (group.encrypted) Icon(YunxiaIcons.Lock, "已加密", Modifier.size(14.dp), tint = muted)
                }
                val meta = listOfNotNull(group.operation, "加密".takeIf { group.encrypted }, task.bucket.name, group.total.takeIf { it > 0 }?.let { formatBytes(it) })
                Text(meta.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (group.active.isNotEmpty() && !group.offline && !group.waitingForWifi && !task.pendingSourceDelete) {
                IconButton({ actions.onToggle(group) }) {
                    val label = if (group.paused) "继续" else "暂停"
                    Icon(if (group.paused) YunxiaIcons.Play else YunxiaIcons.Pause, "$label ${group.title}", Modifier.size(20.dp))
                }
            } else {
                Icon(YunxiaIcons.ChevronRight, null, Modifier.padding(horizontal = 12.dp).size(20.dp), tint = muted)
            }
        }
        when (group.section) {
            TransferSection.Running -> GroupProgress(group, Modifier.padding(start = 68.dp, top = 6.dp, bottom = 14.dp))
            TransferSection.Attention -> {
                Column(Modifier.fillMaxWidth().padding(vertical = 14.dp)
                    .clip(MaterialTheme.shapes.medium).background(colors.surfaceContainer).padding(horizontal = 16.dp)) {
                    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(YunxiaIcons.Info, null, Modifier.size(18.dp))
                        Text(group.status, style = MaterialTheme.typography.titleSmall)
                    }
                    Text(group.explanation, Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodyMedium, color = muted)
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("查看并处理", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        Icon(YunxiaIcons.ChevronRight, null, Modifier.size(16.dp), tint = colors.primary)
                    }
                }
            }
            TransferSection.Finished -> {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(YunxiaIcons.Check, null, Modifier.size(18.dp))
                    val whenDone = if (group.batch) "" else " · ${formatShortDate(task.finishedAtMillis ?: task.createdAtMillis, now)}"
                    Text(group.status + whenDone, Modifier.weight(1f).padding(start = 6.dp),
                        color = muted, style = MaterialTheme.typography.bodySmall)
                    if (group.direction != TransferDirection.Delete) {
                        TextButton({ actions.onViewLocation(task) }) { Text("查看位置") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GroupProgress(group: TransferGroup, modifier: Modifier = Modifier) {
    val muted = YunxiaTheme.colors.mutedText
    val progress by animateFloatAsState(group.progress, tween(320, easing = GalleryEase), label = "传输进度")
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val summary = if (group.batch) "  ·  ${group.completed.size} / ${group.tasks.size} 项" else ""
            Text(group.status + summary, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = muted)
            if (!group.first.pendingSourceDelete) Text("${(progress * 100).toInt().coerceIn(0, 99)}%",
                style = MaterialTheme.typography.titleSmall)
        }
        if (!group.first.pendingSourceDelete) {
            TransferProgressBar(
                fraction = progress,
                modifier = Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(group.progress, 0f..1f) },
                color = if (group.paused || group.waitingForWifi || group.offline) muted else MaterialTheme.colorScheme.primary,
            )
        }
    }
}
