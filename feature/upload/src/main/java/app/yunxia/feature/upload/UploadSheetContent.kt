package app.yunxia.feature.upload

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.ConflictPolicy
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.NamingRule
import app.yunxia.core.designsystem.component.ChoiceChipRow
import app.yunxia.core.designsystem.component.ConfirmDialog
import app.yunxia.core.designsystem.component.FileTileKind
import app.yunxia.core.designsystem.component.FileTypeTile
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.component.SwitchRow
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.format.formatCount
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.StorageClass
import coil3.compose.AsyncImage

/** Callbacks of the sheet; the host wires them to launchers and the ViewModel. */
internal class UploadActions(
    val onChangeTarget: () -> Unit = {},
    val onChangeAccount: () -> Unit = {},
    val onChangeSpace: () -> Unit = {},
    val onPickMedia: () -> Unit = {},
    val onPickFiles: () -> Unit = {},
    val onTakePhoto: () -> Unit = {},
    val onNewFolder: () -> Unit = {},
    val onNaming: (NamingRule) -> Unit = {},
    val onConflict: (ConflictPolicy) -> Unit = {},
    val onStorage: (StorageClass) -> Unit = {},
    val onCompress: (Boolean) -> Unit = {},
    val onCopyFormat: (LinkFormat?) -> Unit = {},
    val onToggleIncoming: (String) -> Unit = {},
    val onSubmit: () -> Unit = {},
    val onFolderName: (String) -> Unit = {},
    val onFolderConfirm: () -> Unit = {},
    val onFolderDismiss: () -> Unit = {},
)

private val NamingRules = listOf(NamingRule.Keep, NamingRule.Timestamp, NamingRule.Random)
private val NamingLabels = listOf("保留原名", "时间戳", "随机串")
private val CopyFormats = listOf(LinkFormat.Url, LinkFormat.Markdown, LinkFormat.Html, null)
private val CopyLabels = listOf("URL", "Markdown", "HTML", "不复制")

private class MenuChoice<T>(val value: T, val label: String, val description: String)

private val ConflictChoices = listOf(
    MenuChoice(ConflictPolicy.AutoRename, "自动加序号", "已有同名文件时两个都保留，新文件名后加 (1)"),
    MenuChoice(ConflictPolicy.Overwrite, "覆盖", "直接替换已有文件，替换后无法恢复"),
    MenuChoice(ConflictPolicy.Skip, "跳过", "已有同名文件时不上传这个文件"),
)

private val StorageChoices = listOf(
    MenuChoice(StorageClass.Standard, "标准", "常用文件，随时读取"),
    MenuChoice(StorageClass.IA, "低频访问", "很少读取，存储更便宜，最少计费 30 天"),
    MenuChoice(StorageClass.Archive, "归档", "长期留存，读取前需要先解冻，最少计费 60 天"),
)

/** Stateless sheet body (spec 5): target, sources or incoming list, options, footnote. */
@Composable
internal fun UploadSheetContent(
    state: UploadUiState,
    actions: UploadActions,
    nowMillis: Long,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val selection = state.selected
    val confirm = state.shareMode
    val scroll = rememberScrollState()
    val compact = LocalWindowInfo.current.containerDpSize.height < 700.dp || LocalDensity.current.fontScale > 1.2f
    val scrolled by remember { derivedStateOf { scroll.value > 0 } }
    Column(modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(scroll)) {
            Text(if (confirm) "确认上传" else "上传文件", style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp))
            if (confirm) IncomingList(state, actions.onToggleIncoming) else SourceTiles(actions)
            Text("上传到", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            DestinationRow(YunxiaIcons.Key, "账号", state.accountName, actions.onChangeAccount,
                enabled = state.canSwitch && confirm && !state.submitting)
            DestinationRow(YunxiaIcons.Bucket, "空间", state.target.bucket.name, actions.onChangeSpace, !state.submitting)
            DestinationRow(YunxiaIcons.Folder, "目录", state.target.prefix.ifEmpty { "根目录" }, actions.onChangeTarget, !state.submitting)
            if (state.encryptedTarget) InfoBanner(YunxiaIcons.Lock, ENCRYPTED_UPLOAD_NOTICE)
            if (state.switching && state.validDestination) {
                InfoBanner(YunxiaIcons.Info, "确认上传后，存储页也会切换到「${state.accountName}」。")
            }
            if (!state.validDestination) {
                InfoBanner(YunxiaIcons.Warning, "上传位置不可用，请重新选择账号和空间。")
            }
            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = YunxiaTheme.colors.divider)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = !state.submitting) { expanded = !expanded }
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("上传选项", style = MaterialTheme.typography.bodyLarge)
                    val policy = when (state.options.conflict) {
                        ConflictPolicy.AutoRename -> "同名文件自动加序号，保留原文件"
                        ConflictPolicy.Overwrite -> "将覆盖同名文件，请确认目标位置"
                        ConflictPolicy.Skip -> "跳过同名文件"
                    }
                    Text(policy, color = if (state.options.conflict == ConflictPolicy.Overwrite) MaterialTheme.colorScheme.onSurface
                        else YunxiaTheme.colors.mutedText, style = MaterialTheme.typography.bodyMedium)
                }
                Icon(if (expanded) YunxiaIcons.ChevronDown else YunxiaIcons.ChevronRight,
                    if (expanded) "收起" else "展开", Modifier.size(19.dp))
            }
            if (expanded && !state.submitting) OptionsSection(state, actions, nowMillis)
        }
        if (confirm) {
            if (compact || expanded || scrolled) {
                // The editable rows can leave the viewport in landscape or with enlarged text.
                val path = "${state.accountName}  ·  ${state.target.bucket.name} / ${state.target.prefix.ifEmpty { "根目录" }}"
                Text(path, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)
                    .horizontalScroll(rememberScrollState()), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1)
            }
            Button(
                onClick = actions.onSubmit,
                enabled = selection.isNotEmpty() && !state.submitting && state.validDestination,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp).heightIn(min = 54.dp),
            ) {
                Text(when {
                    state.submitting -> "正在加入队列…"
                    selection.isEmpty() -> "请选择文件"
                    else -> "上传 ${selection.size} 项"
                })
            }
        }
    }
    state.newFolder?.let { dialog ->
        ConfirmDialog(
            title = "新建文件夹",
            message = "将在 ${state.target.ossPath} 下创建。",
            confirmText = if (dialog.busy) "创建中…" else "创建",
            onConfirm = actions.onFolderConfirm,
            onDismiss = actions.onFolderDismiss,
            icon = YunxiaIcons.FolderPlus,
            confirmEnabled = dialog.name.isNotBlank() && !dialog.busy,
        ) {
            OutlinedTextField(
                value = dialog.name,
                onValueChange = actions.onFolderName,
                label = { Text("文件夹名称") },
                singleLine = true,
                isError = dialog.error != null,
                supportingText = dialog.error?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun DestinationRow(icon: ImageVector, label: String, value: String, onClick: () -> Unit, enabled: Boolean) {
    val stack = LocalDensity.current.fontScale > 1.25f || LocalWindowInfo.current.containerDpSize.width < 350.dp
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClickLabel = "更改$label", onClick = onClick) else Modifier)
            .padding(horizontal = 24.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, null, Modifier.size(21.dp))
        if (stack) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
                Text(value, style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
            Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.End)
        }
        if (enabled) Icon(YunxiaIcons.ChevronRight, "更改$label", Modifier.size(18.dp), tint = YunxiaTheme.colors.mutedText)
    }
}

@Composable
private fun SourceTiles(actions: UploadActions) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SourceTile(YunxiaIcons.Photo, "相册", actions.onPickMedia, Modifier.weight(1f))
        SourceTile(YunxiaIcons.File, "文件", actions.onPickFiles, Modifier.weight(1f))
        SourceTile(YunxiaIcons.Camera, "拍照", actions.onTakePhoto, Modifier.weight(1f))
        SourceTile(YunxiaIcons.FolderPlus, "新建目录", actions.onNewFolder, Modifier.weight(1f))
    }
}

@Composable
private fun SourceTile(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.heightIn(min = 88.dp).clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(23.dp)).background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface) }
        Text(
            label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun IncomingList(state: UploadUiState, onToggle: (String) -> Unit) {
    val selected = state.selected
    val short = LocalWindowInfo.current.containerDpSize.height < 480.dp
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val label = if (selected.isNotEmpty() && selected.all { tileKindFor(it.mimeType, it.displayName) == FileTileKind.Image })
            "张照片" else "个文件"
        Text("${formatCount(selected.size.toLong())} $label", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (selected.isNotEmpty() && selected.all { it.size >= 0 }) {
            Text(formatBytes(state.incomingBytes), style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
        }
    }
    LazyRow(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(state.incoming, key = { it.uri }) { file ->
            val checked = file.uri !in state.excluded
            val kind = tileKindFor(file.mimeType, file.displayName)
            Column(
                Modifier.width(104.dp).clip(RoundedCornerShape(12.dp))
                    .toggleable(checked, enabled = !state.submitting, role = Role.Checkbox, onValueChange = { onToggle(file.uri) }),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth().height(if (short) 52.dp else 104.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center) {
                    FileTypeTile(kind, size = 46.dp)
                    if (kind == FileTileKind.Image) AsyncImage(
                        model = file.uri, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(if (short) 52.dp else 104.dp),
                    )
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(if (checked) YunxiaIcons.CheckCircle else YunxiaIcons.Plus, null, Modifier.size(18.dp),
                        tint = if (checked) MaterialTheme.colorScheme.primary else YunxiaTheme.colors.mutedText)
                    Text(file.displayName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                }
            }
        }
    }
}

@Composable
private fun OptionsSection(state: UploadUiState, actions: UploadActions, nowMillis: Long) {
    val o = state.options
    val sample = state.incoming.firstOrNull()?.displayName ?: SAMPLE_FILE_NAME
    Column(Modifier.padding(top = 12.dp)) {
        Text(
            "文件命名", style = MaterialTheme.typography.labelLarge, color = YunxiaTheme.colors.mutedText,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        ChoiceChipRow(NamingLabels, NamingRules.indexOf(o.naming).coerceAtLeast(0), { actions.onNaming(NamingRules[it]) })
        Text(
            namingPreviewLine(sample, o.naming, nowMillis),
            style = YunxiaTheme.mono, color = YunxiaTheme.colors.mutedText,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        )
        MenuRow(YunxiaIcons.Copy, "同名文件", ConflictChoices, o.conflict, actions.onConflict)
        MenuRow(YunxiaIcons.Archive, "存储类型", StorageChoices, o.storageClass, actions.onStorage)
        SwitchRow(
            icon = YunxiaIcons.Image, title = "上传前压缩图片", checked = o.compressImages,
            onCheckedChange = actions.onCompress, subtitle = "压缩后再上传，节省流量；手机里的原图不受影响",
        )
        if (state.encryptedTarget) {
            Text(
                ENCRYPTED_NO_LINK_NOTICE, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        } else {
            Text(
                "上传完成后复制链接", style = MaterialTheme.typography.labelLarge, color = YunxiaTheme.colors.mutedText,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            )
            ChoiceChipRow(CopyLabels, CopyFormats.indexOf(o.copyLinkFormat), { actions.onCopyFormat(CopyFormats[it]) })
        }
    }
}

@Composable
private fun <T> MenuRow(
    icon: ImageVector,
    title: String,
    choices: List<MenuChoice<T>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = choices.firstOrNull { it.value == selected } ?: choices.last()
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.DropdownList) { expanded = true }
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(current.description, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText, maxLines = 2)
            }
            Text(current.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            Icon(YunxiaIcons.ChevronDown, null, Modifier.size(18.dp), tint = YunxiaTheme.colors.mutedText)
        }
        DropdownMenu(expanded, { expanded = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(choice.label, style = MaterialTheme.typography.bodyLarge)
                            Text(choice.description, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
                        }
                    },
                    leadingIcon = {
                        if (choice.value == selected) Icon(YunxiaIcons.Check, "已选", Modifier.size(18.dp))
                        else Box(Modifier.size(18.dp))
                    },
                    onClick = {
                        expanded = false
                        onSelect(choice.value)
                    },
                )
            }
        }
    }
}
