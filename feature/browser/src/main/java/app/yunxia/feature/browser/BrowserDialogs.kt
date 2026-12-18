package app.yunxia.feature.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.Location
import app.yunxia.core.designsystem.component.ConfirmDialog
import app.yunxia.core.designsystem.component.KeyValueRow
import app.yunxia.core.designsystem.component.rememberCopier
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.format.formatShortDate
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.StorageClass

@Composable
internal fun BrowserOverlays(state: BrowserUiState, actions: BrowserActions, thumbnails: ThumbnailSource?) {
    state.detail?.let { DetailSheet(it, if (state.showThumbnails) thumbnails else null, actions, it.file.key in state.favoriteFiles) }
    when (val d = state.dialog) {
        null -> Unit
        BrowserDialog.NewFolder -> NameDialog(
            title = "新建文件夹", initial = "", confirmText = "新建", label = "文件夹名称",
            selectBaseName = false, current = null,
            onConfirm = actions.onCreateFolder, onDismiss = actions.onDismissDialog,
        )
        is BrowserDialog.Rename -> NameDialog(
            title = "重命名", initial = d.file.name, confirmText = "开始重命名", label = "新名称",
            selectBaseName = d.file is FileItem.File, current = d.file.name,
            onConfirm = { actions.onRename(d.file, it) }, onDismiss = actions.onDismissDialog,
        )
        is BrowserDialog.Delete -> DeleteDialog(d, actions)
        is BrowserDialog.DownloadConfirm -> DownloadConfirmDialog(d, actions)
        is BrowserDialog.PickTarget -> FolderPickerDialog(
            title = if (d.move) "移动到" else "复制到",
            initial = d.items.singleOrNull()?.parentLocation() ?: state.searchLocation,
            onPick = actions.onTargetPicked,
            onDismiss = actions.onDismissDialog,
        )
    }
}

// ---------- Name dialogs ----------

@Composable
internal fun NameDialog(
    title: String,
    initial: String,
    confirmText: String,
    label: String,
    selectBaseName: Boolean,
    current: String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember {
        mutableStateOf(
            TextFieldValue(
                initial,
                if (selectBaseName) TextRange(renameSelection(initial).first, renameSelection(initial).last + 1) else TextRange(initial.length),
            ),
        )
    }
    var touched by remember { mutableStateOf(false) }
    val error = if (touched || value.text.isNotEmpty()) validateName(value.text, current) else null
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it; touched = true },
                label = { Text(label) },
                singleLine = true,
                isError = error != null && touched,
                supportingText = {
                    if (error != null && touched) Text(error)
                    else if (current != null) Text("任务将在后台处理。完成后，原路径将不再可用。")
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { touched = true; if (validateName(value.text, current) == null) onConfirm(value.text.trim()) },
                enabled = validateName(value.text, current) == null,
            ) { Text(confirmText) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun PathEditDialog(location: Location, onDismiss: () -> Unit, onGo: (Location) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(location.ossPath, TextRange(location.ossPath.length))) }
    val parsed = parseOssPath(value.text, location.bucket)
    val error = (parsed as? PathParse.Invalid)?.message
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(YunxiaIcons.Folder, null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("跳转到路径") },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                textStyle = YunxiaTheme.mono,
                label = { Text("oss:// 路径") },
                isError = error != null,
                supportingText = { Text(error ?: "只能跳转到当前 Bucket 内的文件夹") },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(onClick = { (parsed as? PathParse.Ok)?.let { onGo(it.location) } }, enabled = parsed is PathParse.Ok) { Text("跳转") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

// ---------- Delete ----------

@Composable
internal fun DeleteDialog(d: BrowserDialog.Delete, actions: BrowserActions) {
    var typed by remember(d.items) { mutableStateOf("") }
    val est = d.estimate
    val folders = d.items.count { it is FileItem.Folder }
    val title = when {
        est != null -> "永久删除 ${est.objectCount} 个对象？"
        d.error != null -> "无法统计要删除的内容"
        else -> "永久删除所选项目？"
    }
    val message = when {
        d.error != null -> "${d.error.title}。${d.error.message}"
        est == null -> "正在统计…"
        else -> buildString {
            append("共 ${formatBytes(est.totalBytes)}")
            if (folders > 0) append("，包含 $folders 个文件夹里的所有文件")
            append("。")
            append(
                if (est.versioningEnabled == true) "这个 Bucket 已开启版本控制，删除只会添加删除标记，历史版本仍会保留并继续占用空间。"
                else "删除后无法恢复。",
            )
        }
    }
    ConfirmDialog(
        title = title,
        message = message,
        confirmText = if (d.deleting) "正在删除…" else "删除",
        onConfirm = actions.onConfirmDelete,
        onDismiss = actions.onDismissDialog,
        icon = YunxiaIcons.Trash,
        destructive = true,
        confirmEnabled = !d.deleting && d.error == null && isDeleteConfirmEnabled(est, typed),
    ) {
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            d.items.take(5).forEach {
                Text(
                    if (it is FileItem.Folder) it.name + "/" else it.name,
                    style = YunxiaTheme.mono, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (d.items.size > 5) {
                Text("等共 ${d.items.size} 项", style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
            }
            if (est != null && needsTypedConfirmation(est.objectCount)) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.filter(Char::isDigit).take(12) },
                    label = { Text("输入 ${est.objectCount} 确认删除") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )
            }
        }
    }
}

@Composable
internal fun DownloadConfirmDialog(d: BrowserDialog.DownloadConfirm, actions: BrowserActions) {
    val what = if (d.files.size == 1) "「${d.files.first().name}」" else "${d.files.size} 个文件"
    AlertDialog(
        onDismissRequest = actions.onDismissDialog,
        icon = { Icon(YunxiaIcons.Download, null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("下载 ${formatBytes(d.bytes)}？") },
        text = {
            Text(
                "将产生约 ${formatBytes(d.bytes)} 外网流量（$what）。使用移动网络下载可能产生流量费用，建议连上 Wi-Fi 再下载。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = { TextButton(onClick = { actions.onConfirmDownload(false) }) { Text("继续") } },
        dismissButton = {
            Row {
                TextButton(onClick = actions.onDismissDialog) { Text("取消") }
                TextButton(onClick = { actions.onConfirmDownload(true) }) { Text("仅 Wi-Fi 时下载") }
            }
        },
    )
}

// ---------- Detail sheet ----------

private fun aclLabel(acl: Acl?): String = when (acl) {
    Acl.Private -> "私有"
    Acl.PublicRead -> "公共读"
    Acl.PublicReadWrite -> "公共读写"
    Acl.Default -> "继承 Bucket 设置"
    Acl.Unknown, null -> "未知"
}

private fun storageLabel(c: StorageClass): String = when (c) {
    StorageClass.Standard -> "标准存储"
    StorageClass.IA -> "低频访问"
    StorageClass.Archive -> "归档存储"
    StorageClass.ColdArchive -> "冷归档存储"
    StorageClass.DeepColdArchive -> "深度冷归档存储"
    StorageClass.Unknown -> "未知"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailSheet(detail: DetailState, thumbnails: ThumbnailSource?, actions: BrowserActions, favorite: Boolean = false) {
    val file = detail.file
    val d = detail.details
    val copy = rememberCopier("oss")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var attributes by rememberSaveable(file.key) { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = actions.onCloseDetail, sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                FileThumb(file, thumbnails, px = 144, modifier = Modifier.size(48.dp), tileSize = 48.dp, corner = 12.dp)
                Column(Modifier.weight(1f)) {
                    Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val dims = d?.imageSize?.let { " · ${it.first} × ${it.second}" } ?: ""
                    Text(
                        "${formatBytes(file.size)} · ${fileKindLabel(file.name, d?.contentType)}$dims",
                        style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
                    )
                }
            }
            val parent = file.parentLocation()
            Text("${parent.bucket.name} / ${parent.prefix}", color = YunxiaTheme.colors.mutedText,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = YunxiaTheme.colors.divider)
            SheetRow(YunxiaIcons.Eye, "预览") { actions.onCloseDetail(); actions.onOpenPreview(file) }
            if (!file.encrypted) SheetRow(YunxiaIcons.Share, "分享链接") { actions.onCloseDetail(); actions.onShareLink(file) }
            SheetRow(YunxiaIcons.Star, if (favorite) "移出常用" else "加入常用") {
                actions.onCloseDetail()
                actions.onToggleFileFavorite(file.key)
            }
            SheetRow(YunxiaIcons.Edit, "重命名") { actions.onShowRename(file) }
            SheetRow(YunxiaIcons.FolderMove, "移动到") { actions.onPick(true, listOf(file)) }
            SheetRow(YunxiaIcons.Folder, "在所在目录中查看") {
                actions.onCloseDetail()
                actions.onNavigate(parent)
            }
            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = YunxiaTheme.colors.divider)
            SheetRow(YunxiaIcons.Download, "下载") { actions.onCloseDetail(); actions.onDownload(file) }
            SheetRow(YunxiaIcons.Copy, "复制到") { actions.onPick(false, listOf(file)) }
            if (!file.encrypted) SheetRow(YunxiaIcons.Link, "复制路径") { actions.onCloseDetail(); actions.onCopyPath(file) }
            else Text(
                "加密文件没有可分享的链接：别人打开链接只能得到密文。",
                style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            SheetRow(YunxiaIcons.Trash, "删除") { actions.onDelete(listOf(file)) }
            SheetRow(YunxiaIcons.Info, if (attributes) "收起属性" else "查看属性") { attributes = !attributes }
            if (!attributes) return@Column
            val path = "oss://${file.bucket.name}/${file.key}"
            if (file.encrypted) KeyValueRow("加密", "已加密（保险箱内的文件）")
            KeyValueRow("路径", path, mono = true, onCopy = if (file.encrypted) null else { { copy(path) } })
            when {
                d != null -> {
                    if (!file.encrypted) KeyValueRow("访问权限", aclLabel(d.effectiveAcl))
                    if (!file.encrypted && (d.effectiveAcl == Acl.PublicRead || d.effectiveAcl == Acl.PublicReadWrite)) {
                        Text(
                            "任何人都可以不经签名直接访问这个文件，请确认里面没有敏感内容。",
                            style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.warning,
                            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp),
                        )
                    }
                    d.publicUrl?.takeIf { !file.encrypted }?.let { url -> KeyValueRow("公开地址", url, mono = true, onCopy = { copy(url) }) }
                    KeyValueRow("存储类型", storageLabel(file.storageClass))
                    file.lastModifiedMillis?.let { KeyValueRow("修改时间", fullDateTime(it)) }
                    KeyValueRow("类型", d.contentType ?: fileKindLabel(file.name, null))
                    (d.file.eTag ?: file.eTag)?.let { tag -> KeyValueRow("ETag", tag.trim('"'), mono = true, onCopy = { copy(tag.trim('"')) }) }
                    if (d.userMeta.isNotEmpty()) KeyValueRow(
                        "元数据", d.userMeta.entries.joinToString("\n") { "${it.key}: ${it.value}" }, mono = true,
                    )
                }
                detail.loading -> {
                    KeyValueRow("存储类型", storageLabel(file.storageClass))
                    file.lastModifiedMillis?.let { KeyValueRow("修改时间", formatShortDate(it)) }
                    Text("正在读取更多属性…", style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                else -> {
                    KeyValueRow("存储类型", storageLabel(file.storageClass))
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            detail.error?.let { "${it.title}：${it.message}" } ?: "读取属性失败",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = actions.onRetryDetail) { Text("重试") }
                    }
                }
            }
        }
    }
}
