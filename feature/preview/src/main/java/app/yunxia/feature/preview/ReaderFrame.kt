package app.yunxia.feature.preview

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.ReadingProgress
import app.yunxia.core.designsystem.component.GalleryEase
import app.yunxia.core.designsystem.icon.YunxiaIcons

/** Keep document layout and gesture handling separate from the controls. */
@Composable
internal fun ReaderFrame(
    state: PreviewUiState,
    cb: PreviewCallbacks,
    chromeVisible: Boolean,
    onRestart: () -> Unit,
    onKeep: () -> Unit,
    navigate: (() -> Unit)? = null,
    navigateLabel: String = "章节目录",
    copyAll: (() -> Unit)? = null,
    opened: Boolean = true,
    headerAction: (@Composable () -> Unit)? = null,
    tools: (@Composable () -> Unit)? = null,
    footer: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val file = state.current ?: return
    var options by rememberSaveable { mutableStateOf(false) }
    if (options) {
        FileOptions(file, cb, onDismiss = { options = false }, navigate, navigateLabel, copyAll)
    }
    val update = state.initialProgress?.takeIf { state.versionPending && opened }
    val show = chromeVisible || update != null
    val enter = fadeIn(tween(210, easing = GalleryEase))
    val exit = fadeOut(tween(150, easing = GalleryEase))
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        val compact = maxHeight < 440.dp || LocalDensity.current.fontScale > 1.5f
        val sideTools = tools != null && maxWidth >= 640.dp && maxHeight < 440.dp
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(show, enter = enter, exit = exit) {
                Column {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(cb.onBack, Modifier.size(48.dp)) {
                            Icon(YunxiaIcons.Back, "返回")
                        }
                        Text(
                            file.name, Modifier.weight(1f).padding(horizontal = 6.dp),
                            style = MaterialTheme.typography.titleMedium,
                            color = PreviewColors.OnBackground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (sideTools) Box(Modifier.fillMaxWidth(.48f)) { tools?.invoke() }
                        if (headerAction != null) headerAction()
                        else if (!cb.encrypted) IconButton(cb.onShare, Modifier.size(48.dp)) {
                            Icon(YunxiaIcons.Share, "分享链接", Modifier.size(22.dp))
                        }
                        IconButton({ options = true }, Modifier.size(48.dp)) {
                            Icon(YunxiaIcons.More, "文件选项", Modifier.size(22.dp))
                        }
                    }
                    if (update != null) VersionNotice(update, state.kind == PreviewKind.Pdf, compact, onRestart, onKeep, cb.onBack)
                    if (!sideTools) tools?.invoke()
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()) { content() }
            AnimatedVisibility(show, enter = enter, exit = exit) { footer() }
        }
    }
}

@Composable
private fun VersionNotice(
    progress: ReadingProgress,
    pdf: Boolean,
    compact: Boolean,
    onRestart: () -> Unit,
    onKeep: () -> Unit,
    onBack: () -> Unit,
) {
    val old = if (pdf) "第 ${progress.page} 页" else progress.fraction.percent()
    val message = "上次读到$old，内容位置可能有变化。"
    if (compact) {
        AlertDialog(
            onDismissRequest = onBack,
            title = { Text("文件已有新版本") },
            text = { Text(message) },
            confirmButton = { TextButton(onKeep) { Text("留在此处") } },
            dismissButton = { TextButton(onRestart) { Text("从头阅读") } },
        )
    } else {
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(start = 24.dp, end = 24.dp, top = 12.dp),
        ) {
            Text("文件已有新版本", style = MaterialTheme.typography.titleMedium, color = PreviewColors.OnBackground)
            Text(message, style = MaterialTheme.typography.bodyMedium, color = PreviewColors.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onRestart) { Text("从头阅读") }
                TextButton(onKeep) { Text("留在此处", color = PreviewColors.OnBackground) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileOptions(
    file: FileItem.File,
    cb: PreviewCallbacks,
    onDismiss: () -> Unit,
    navigate: (() -> Unit)? = null,
    navigateLabel: String = "章节目录",
    copyAll: (() -> Unit)? = null,
) {
    fun action(callback: () -> Unit): () -> Unit = {
        onDismiss()
        callback()
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = PreviewColors.Background,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(
                "文件选项", Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                color = PreviewColors.OnBackground, style = MaterialTheme.typography.titleLarge,
            )
            if (navigate != null) Option(YunxiaIcons.List, navigateLabel, action(navigate))
            Option(
                YunxiaIcons.Folder, "在所在目录中查看", action(cb.onShowLocation),
                subtitle = "${file.bucket.name}/${parentPrefix(file.key)}",
            )
            Option(YunxiaIcons.Star, if (cb.isFavorite) "移出常用" else "加入常用", action(cb.onFavorite))
            Option(YunxiaIcons.Edit, "重命名", action(cb.onRename))
            if (!file.encrypted) Option(YunxiaIcons.Share, "分享链接", action(cb.onShare))
            if (copyAll != null) Option(YunxiaIcons.Copy, "复制全文", action(copyAll))
            Option(YunxiaIcons.Download, "下载", action(cb.onDownload))
            if (!file.encrypted) Option(YunxiaIcons.ExternalLink, "用其他应用打开", action(cb.onOpenExternal))
            Option(YunxiaIcons.Info, "文件信息", action(cb.onInfo))
            HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Option(YunxiaIcons.Trash, "删除", action(cb.onDelete), destructive = true)
        }
    }
}

@Composable
private fun Option(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    subtitle: String? = null,
    destructive: Boolean = false,
) {
    val color = if (destructive) PreviewColors.Danger else PreviewColors.OnBackground
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, Modifier.size(21.dp), tint = color)
        Column(Modifier.weight(1f)) {
            Text(title, color = color, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    subtitle, style = MaterialTheme.typography.bodySmall, color = PreviewColors.Muted,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun RenameFile(name: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val end = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    var input by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(name, TextRange(0, end)))
    }
    val value = input.text.trim()
    val error = when {
        value.isEmpty() -> "名称不能为空"
        '/' in value -> "名称不能包含 /"
        value == "." || value == ".." -> "名称不能是 . 或 .."
        else -> null
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名") },
        text = {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, label = { Text("文件名") },
                singleLine = true, isError = error != null, supportingText = { if (error != null) Text(error) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton({ onConfirm(value) }, enabled = error == null && value != name) { Text("重命名") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}
