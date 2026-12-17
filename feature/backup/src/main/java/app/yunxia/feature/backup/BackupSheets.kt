package app.yunxia.feature.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.BackupFailure
import app.yunxia.core.data.MediaAlbum
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.format.formatShortDate
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import coil3.compose.AsyncImage

// ---------- Albums ----------

/** Multi-select list of the albums on the phone. [initial] empty means 「选择相册」 for the first time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumSheet(
    albums: List<MediaAlbum>,
    initial: Set<String>,
    includeVideos: Boolean,
    confirmLabel: String,
    onConfirm: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var picked by rememberSaveable { mutableStateOf(ArrayList(initial.ifEmpty { defaultAlbumIds(albums) })) }
    val selected = picked.toSet()
    var touched by rememberSaveable { mutableStateOf(false) }
    // The list can arrive after the sheet opens (right after the permission is granted): tick the camera then.
    LaunchedEffect(albums) {
        if (!touched && picked.isEmpty()) picked = ArrayList(defaultAlbumIds(albums))
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(bottom = 16.dp)) {
            Text("选择要备份的相册", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            if (albums.isEmpty()) {
                EmptyState(
                    YunxiaIcons.Photo, "没有找到相册",
                    "手机上还没有照片，或者没有允许云匣读取照片。",
                )
            } else {
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(albums, key = { it.id }) { album ->
                        AlbumRow(album, album.id in selected, includeVideos) {
                            touched = true
                            picked = ArrayList(if (album.id in selected) selected - album.id else selected + album.id)
                        }
                    }
                }
            }
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (selected.isEmpty()) "至少选择一个相册" else "已选 ${selected.size} 个相册",
                    style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
                )
                Button(
                    onClick = { onConfirm(selected) }, enabled = selected.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(confirmLabel) }
            }
        }
    }
}

@Composable
private fun AlbumRow(album: MediaAlbum, checked: Boolean, includeVideos: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .selectable(selected = checked, role = Role.Checkbox, onClick = onToggle)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(YunxiaIcons.Photo, null, Modifier.size(24.dp), tint = YunxiaTheme.colors.mutedText)
            album.coverUri?.let {
                AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                if (album.isCamera) "${album.name}（相机）" else album.name,
                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(albumSubtitle(album, includeVideos), style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
        }
        Checkbox(checked = checked, onCheckedChange = null)
    }
}

// ---------- Failures ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FailuresSheet(
    failures: List<BackupFailure>,
    nowMillis: Long,
    onRetryAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(bottom = 16.dp)) {
            Text(
                "${failures.size} 个文件失败", Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleLarge,
            )
            if (failures.isEmpty()) {
                Text("没有失败的文件了。", Modifier.padding(horizontal = 24.dp, vertical = 16.dp), style = MaterialTheme.typography.bodyMedium)
            } else {
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(failures, key = { it.mediaId }) { f -> FailureRow(f, nowMillis) }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onRetryAll(); onDismiss() }, enabled = failures.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("全部重试") }
                OutlinedButton(onClick = onDismiss, Modifier.heightIn(min = 48.dp)) { Text("关闭") }
            }
        }
    }
}

@Composable
private fun FailureRow(f: BackupFailure, nowMillis: Long) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(f.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${f.error.title}：${f.error.message}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        Text(
            listOfNotNull(f.error.code, "已尝试 ${f.attempts} 次", formatShortDate(f.lastAttemptMillis, nowMillis)).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall, color = YunxiaTheme.colors.mutedText,
        )
    }
}

// ---------- Scope ----------

/** Last step of turning backup on: only new photos, or the existing ones too. [onChoose] gets true for 「已有的也备份」. */
@Composable
internal fun ScopeDialog(
    estimate: ScopeEstimate,
    onChoose: (includeExisting: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var includeExisting by rememberSaveable { mutableStateOf(false) }
    val ready = estimate as? ScopeEstimate.Ready
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("备份哪些照片？") },
        text = {
            Column(Modifier.selectableGroup()) {
                ScopeOption(NewOnlyLabel, "从现在开始拍的照片和视频", !includeExisting, true) { includeExisting = false }
                ScopeOption(
                    label = when (estimate) {
                        is ScopeEstimate.Ready -> existingScopeLabel(estimate.count, estimate.bytes)
                        ScopeEstimate.Loading -> "同时备份已有的照片"
                        ScopeEstimate.Failed -> "同时备份已有的照片"
                    },
                    detail = when (estimate) {
                        is ScopeEstimate.Ready ->
                            if (estimate.count == 0) "手机上的照片已经都备份过了" else "会用掉一段时间和流量，可随时暂停"
                        ScopeEstimate.Loading -> "正在统计数量和大小…"
                        ScopeEstimate.Failed -> "暂时统计不出数量，仍可选择"
                    },
                    selected = includeExisting, enabled = ready == null || ready.count > 0,
                ) { includeExisting = true }
                if (estimate == ScopeEstimate.Loading) CircularProgressIndicator(Modifier.padding(8.dp).size(20.dp), strokeWidth = 2.dp)
            }
        },
        confirmButton = { TextButton(onClick = { onChoose(includeExisting && ready?.count != 0) }) { Text("开启备份") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ScopeOption(label: String, detail: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
        }
    }
}
