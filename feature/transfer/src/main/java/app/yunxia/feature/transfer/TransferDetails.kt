package app.yunxia.feature.transfer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.TransferTask
import app.yunxia.core.designsystem.component.ConfirmDialog
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransferDetails(
    group: TransferGroup,
    actions: TransfersActions,
    onDismiss: () -> Unit,
) {
    val task = group.first
    var confirmDelete by rememberSaveable(group.id) { mutableStateOf<Boolean?>(null) }
    val muted = YunxiaTheme.colors.mutedText
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${group.operation}详情", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onDismiss) { Icon(YunxiaIcons.Close, "关闭详情") }
        }
        LazyColumn(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(group.title, style = MaterialTheme.typography.titleMedium)
                    if (group.encrypted) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(YunxiaIcons.Lock, null, Modifier.size(14.dp), tint = muted)
                        Text(
                            if (group.direction == TransferDirection.Download) "已加密 · 下载时在本机解密" else "已加密 · 上传前在本机加密",
                            style = MaterialTheme.typography.bodySmall, color = muted,
                        )
                    }
                    if (group.active.isNotEmpty()) {
                        GroupProgress(group)
                        if (group.offline) Text("网络恢复后会继续传输，已完成的文件会保留。", style = MaterialTheme.typography.bodyMedium)
                        if (!group.batch && !task.pendingSourceDelete && task.status == TransferStatus.Running) {
                            Text(statusLine(task), style = MaterialTheme.typography.bodySmall, color = muted)
                        }
                    } else {
                        Text(if (group.batch) group.result else group.status, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (group.partial) {
                        Text(group.explanation, style = MaterialTheme.typography.bodyMedium)
                        Text(task.error?.title ?: "请核对原位置和目标位置。", color = muted, style = MaterialTheme.typography.bodyMedium)
                        Text("重试只会核对并清理剩余原文件，不会再次复制。", color = muted, style = MaterialTheme.typography.bodyMedium)
                    } else if (!group.batch && task.status == TransferStatus.Failed) {
                        Text(task.error?.message ?: group.explanation, color = muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (!group.batch && task.status == TransferStatus.Failed) {
                        TextButton({ actions.onShowError(task) }) { Text("查看原因") }
                    }
                }
            }
            items(task.sourceKeys) { source ->
                LocationLine("原位置", "${task.bucket.name}/$source") { actions.onViewSource(task, source) }
            }
            item {
                val path = if (group.batch || task.sourceKeys.size > 1) containingPrefix(task.key) else task.key
                val label = when (task.direction) {
                    TransferDirection.Download -> "云端位置"
                    TransferDirection.Delete -> "原位置"
                    else -> "目标位置"
                }
                LocationLine(label, "${task.bucket.name}/$path") { actions.onViewLocation(task) }
            }
            if (group.batch) {
                items(group.tasks, key = { it.id }) { file -> BatchFile(file, actions) }
            }
            item {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when {
                        group.partial -> {
                            Primary("重试删除原文件") { confirmDelete = true }
                            TextButton({ confirmDelete = false }, Modifier.fillMaxWidth()) { Text("保留两份，结束任务") }
                        }
                        group.active.isNotEmpty() -> {
                            if (group.waitingForWifi) Primary("立即下载") { actions.onDownloadNow(listOf(task.id)) }
                            if (group.paused || !task.pendingSourceDelete) {
                                Primary(if (group.paused) "继续任务" else "暂停任务") { actions.onToggle(group) }
                            }
                        }
                        group.failed.isNotEmpty() -> {
                            Primary(if (group.batch) "仅重试失败项" else "重试") { actions.onRetryFailed(group) }
                        }
                        group.direction == TransferDirection.Download && task.localUri != null -> {
                            Primary("打开文件") { actions.onOpen(task) }
                        }
                        group.direction != TransferDirection.Delete -> Primary("查看目标位置") { actions.onViewLocation(task) }
                    }
                    if (group.completed.isNotEmpty() && group.direction == TransferDirection.Upload && !group.encrypted) {
                        if (group.section != TransferSection.Finished) {
                            TextButton({ actions.onViewLocation(task) }, Modifier.fillMaxWidth()) { Text("查看已上传的文件") }
                        }
                        TextButton({ actions.onCopyLinks(group) }, Modifier.fillMaxWidth()) {
                            Text(if (group.batch) "复制成功项链接" else "复制链接")
                        }
                    }
                    if (group.active.isEmpty() && !group.partial) {
                        TextButton({ actions.onRemove(group) }, Modifier.fillMaxWidth()) { Text("移除记录", color = muted) }
                    }
                }
            }
        }
        if (group.partial) confirmDelete?.let { delete ->
            ConfirmDialog(
                title = if (delete) "删除原文件？" else "保留两份并结束任务？",
                message = if (delete) "仅删除下列位置中已复制且未变更的原文件，保留目标副本。"
                    else "不再删除剩余原文件。已删除的文件不会恢复，此任务也不会再次执行。",
                confirmText = if (delete) "确认删除原文件" else "确认保留",
                dismissText = "返回详情",
                destructive = delete,
                onDismiss = { confirmDelete = null },
                onConfirm = {
                    confirmDelete = null
                    if (delete) actions.onRetryDelete(task.id) else actions.onKeepBoth(task.id)
                },
            ) {
                Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                    task.sourceKeys.forEach { source ->
                        Text("${task.bucket.name}/$source", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun Primary(label: String, action: () -> Unit) {
    Button(action, Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text(label) }
}

@Composable
private fun LocationLine(label: String, path: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClickLabel = "查看$label", onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp, horizontal = 2.dp)) {
            Text(label, color = YunxiaTheme.colors.mutedText, style = MaterialTheme.typography.bodySmall)
            Text(path, style = MaterialTheme.typography.bodyLarge)
        }
        Icon(YunxiaIcons.ChevronRight, null, Modifier.size(18.dp), tint = YunxiaTheme.colors.mutedText)
    }
}

@Composable
private fun BatchFile(file: TransferTask, actions: TransfersActions) {
    val failed = file.status == TransferStatus.Failed
    val label = when (file.status) {
        TransferStatus.Completed -> "已上传"
        TransferStatus.Running -> "上传中 ${progressPercent(file)}%"
        else -> statusLine(file)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(
            enabled = failed, onClickLabel = "查看失败原因",
        ) { actions.onShowError(file) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(file.displayName, Modifier.weight(1.2f), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium)
        Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
            color = if (failed) MaterialTheme.colorScheme.onSurface else YunxiaTheme.colors.mutedText)
        if (failed) Icon(YunxiaIcons.ChevronRight, null, Modifier.size(16.dp))
    }
}
