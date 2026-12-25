package app.yunxia.feature.preview

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.data.ReadingProgress
import app.yunxia.core.designsystem.component.ConfirmDialog
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.FileTileKind
import app.yunxia.core.designsystem.component.FileTypeTile
import app.yunxia.core.designsystem.component.FrostedBar
import app.yunxia.core.designsystem.component.KeyValueRow
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.component.rememberCopier
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.format.formatShortDate
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.designsystem.theme.tint
import app.yunxia.core.oss.Acl
import kotlinx.coroutines.launch

internal class PreviewCallbacks(
    val fileName: String = "",
    val onBack: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onDownload: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onInfo: () -> Unit = {},
    val onDismissInfo: () -> Unit = {},
    val onConfirmDownload: () -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onDismissDialog: () -> Unit = {},
    val onPageChanged: (Int) -> Unit = {},
    val onViewOriginal: (String) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onRetryContent: () -> Unit = {},
    val onTryArchived: () -> Unit = {},
    val onOpenExternal: () -> Unit = {},
    val onShowLocation: () -> Unit = {},
    val isFavorite: Boolean = false,
    val onFavorite: () -> Unit = {},
    val onRename: () -> Unit = {},
    val onConfirmRename: (String) -> Unit = {},
    val onOpened: (String) -> Unit = {},
    val onReading: (ReadingProgress) -> Unit = {},
    val onAcceptVersion: (ReadingProgress) -> Unit = {},
    /** The file is inside an encrypted vault: no share link, no hand-off to other apps. */
    val encrypted: Boolean = false,
)

private val BarContentPadding = PaddingValues(horizontal = 4.dp)

@Composable
internal fun PreviewScreenContent(
    state: PreviewUiState,
    urls: PreviewUrls,
    media: MediaUi?,
    chromeVisible: Boolean,
    onToggleChrome: () -> Unit,
    snackbar: SnackbarHostState,
    callbacks: PreviewCallbacks,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().background(PreviewColors.Background)) {
        when (state.phase) {
            PreviewPhase.Loading -> {
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = PreviewColors.OnBackground, strokeWidth = 2.dp)
                TopBar(title = "", subtitle = null, onBack = callbacks.onBack, onMore = null, modifier = Modifier.align(Alignment.TopCenter))
            }
            PreviewPhase.Failed -> PreviewFailure(state, callbacks)
            PreviewPhase.Ready -> ReadyContent(state, urls, media, chromeVisible, onToggleChrome, callbacks)
        }
        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 88.dp),
        )
        if (state.busy) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)).clickable(enabled = true, onClick = {}), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
    Dialogs(state, callbacks)
    InfoSheet(state, callbacks)
}

@Composable
private fun PreviewFailure(state: PreviewUiState, cb: PreviewCallbacks) {
    val error = state.failure
    val missing = error?.kind == ErrorKind.NotFound
    val vault = vaultFailureText(error?.kind)
    val retry = if (state.phase == PreviewPhase.Failed) cb.onRetry else cb.onRetryContent
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        TopBar(state.file?.name ?: cb.fileName, null, cb.onBack, null)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            ErrorPanel(
                title = vault?.title ?: if (missing) "文件不存在" else error?.title ?: "加载失败",
                message = vault?.message ?: if (missing) "文件可能已被移动或删除。可以到原目录查看。" else error?.message ?: "请稍后重试。",
                icon = if (missing) YunxiaIcons.File else if (error?.kind == ErrorKind.VaultLocked) YunxiaIcons.Lock else YunxiaIcons.Warning,
                code = error?.code.takeUnless { missing || vault != null || error?.kind == ErrorKind.Network },
                requestId = error?.requestId.takeUnless { missing },
                primaryAction = when {
                    vault != null -> YxAction("返回", cb.onBack)
                    missing -> YxAction("查看原目录", cb.onShowLocation)
                    error?.retryable != false || error.kind == ErrorKind.Network -> YxAction("重试", retry)
                    state.file != null && error.kind == ErrorKind.Unknown -> YxAction("下载", cb.onDownload)
                    else -> null
                },
                secondaryAction = when {
                    missing && cb.isFavorite -> YxAction("移出常用", cb.onFavorite)
                    !cb.encrypted && state.kind == PreviewKind.Spreadsheet && error?.kind == ErrorKind.Unknown &&
                        (state.file?.size ?: Long.MAX_VALUE) <= PDF_PREVIEW_LIMIT_BYTES ->
                        YxAction("用其他应用打开", cb.onOpenExternal)
                    else -> null
                },
            )
        }
    }
}

@Composable
private fun BoxScope.ReadyContent(
    state: PreviewUiState,
    urls: PreviewUrls,
    media: MediaUi?,
    chromeVisible: Boolean,
    onToggleChrome: () -> Unit,
    cb: PreviewCallbacks,
) {
    val file = state.current ?: return
    if (state.failure != null) {
        PreviewFailure(state, cb)
        return
    }
    if (state.kind == PreviewKind.Text || state.kind == PreviewKind.Pdf || state.kind == PreviewKind.Spreadsheet) {
        key(file.key, file.eTag) { ContentBody(state, urls, chromeVisible, onToggleChrome, cb) }
        return
    }
    var options by rememberSaveable(file.key) { mutableStateOf(false) }
    val isImage = state.kind == PreviewKind.Image
    var imageFailed by remember(file.key) { mutableStateOf(false) }
    val unavailable = media?.failed == true || imageFailed
    if (options && !unavailable) FileOptions(file, cb, onDismiss = { options = false })
    val canToggle = isImage || state.kind == PreviewKind.Video
    val showChrome = chromeVisible || !canToggle
    val density = LocalDensity.current
    val statusHeight = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    var topInset by remember(statusHeight) { mutableStateOf(64.dp + statusHeight) }
    val scope = rememberCoroutineScope()
    val pagerState = if (isImage) rememberPagerState(initialPage = state.currentIndex) { state.images.size } else null

    when (state.kind) {
        PreviewKind.Image -> if (pagerState != null) ImagePager(state, pagerState, urls, cb, onToggleChrome) { imageFailed = it }
        PreviewKind.Video -> if (media != null) VideoPane(media, onToggleChrome)
        PreviewKind.Audio -> if (media != null) AudioPane(file.name, media)
        PreviewKind.Text, PreviewKind.Pdf, PreviewKind.Spreadsheet -> Unit
        PreviewKind.Archived -> Box(Modifier.fillMaxSize().padding(top = topInset)) { ArchivedMessage(cb.onTryArchived) }
        PreviewKind.Unsupported -> UnsupportedPane(file, cb.onOpenExternal, cb.onDownload, Modifier.padding(top = topInset), allowExternal = !cb.encrypted)
    }

    AnimatedVisibility(showChrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
        val subtitle = if (isImage) {
            imageSubtitle(state.currentIndex + 1, state.images.size, file.lastModifiedMillis)
        } else {
            listOfNotNull(formatBytes(file.size), file.lastModifiedMillis?.let { formatPreviewDate(it) }).joinToString(" · ")
        }
        TopBar(
            file.name, subtitle, cb.onBack, if (unavailable) null else ({ options = true }),
            Modifier.onSizeChanged { topInset = with(density) { it.height.toDp() } },
        )
    }
    AnimatedVisibility(showChrome && !unavailable, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
        // The front of the folder this file lies in.
        val folder = file.key.substringBeforeLast('/', file.bucket.name).substringAfterLast('/')
        val tint = if (cb.encrypted) TintRole.Vault.tint else YunxiaTheme.tints.of(folder)
        FrostedBar(tint, emptyList(), Modifier.fillMaxWidth()) {
          Column(Modifier.fillMaxWidth().padding(top = 6.dp).windowInsetsPadding(WindowInsets.navigationBars)) {
            if (isImage) {
                OriginalPills(
                    file, showingOriginal = file.key in state.originals,
                    onViewOriginal = { cb.onViewOriginal(file.key) },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                if (state.images.size > 1 && pagerState != null) {
                    Filmstrip(state.images, state.currentIndex, urls, onSelect = { scope.launch { pagerState.animateScrollToPage(it) } })
                }
            }
            if ((state.kind == PreviewKind.Video || state.kind == PreviewKind.Audio) && media != null) {
                MediaControls(media, Modifier.padding(vertical = 4.dp))
            }
            ActionBar(cb)
          }
        }
    }
}

@Composable
private fun ImagePager(
    state: PreviewUiState,
    pagerState: PagerState,
    urls: PreviewUrls,
    cb: PreviewCallbacks,
    onTap: () -> Unit,
    onFailed: (Boolean) -> Unit,
) {
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect {
            zoomed = false
            cb.onPageChanged(it)
        }
    }
    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = !zoomed,
        beyondViewportPageCount = 1,
        key = { state.images.getOrNull(it)?.key ?: it },
    ) { page ->
        val f = state.images[page]
        ImagePage(
            file = f,
            original = f.key in state.originals,
            urls = urls,
            isCurrent = state.currentIndex == page,
            onOpened = cb.onOpened,
            onFailed = onFailed,
            ignoreArchive = state.ignoreArchive,
            onTap = onTap,
            onZoomedChange = { zoomed = it },
            onTryArchived = cb.onTryArchived,
        )
    }
}

@Composable
private fun ContentBody(
    state: PreviewUiState,
    urls: PreviewUrls,
    chromeVisible: Boolean,
    onTap: () -> Unit,
    cb: PreviewCallbacks,
) {
    when (val content = state.content) {
        is ContentState.Text -> TextPane(content, state, urls, chromeVisible, onTap, cb)
        is ContentState.WorkbookReady -> SpreadsheetPane(content.book, state, cb)
        is ContentState.PdfReady -> PdfPane(content.path, state, chromeVisible, onTap, cb)
        is ContentState.Failed -> PreviewFailure(state, cb)
        else -> Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            TopBar(state.file?.name.orEmpty(), null, cb.onBack, null)
            if (content is ContentState.DocumentDownloading) {
                val label = if (state.kind == PreviewKind.Spreadsheet) "表格" else "PDF"
                DocumentDownloadingPane(label, content.doneBytes, content.totalBytes)
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(36.dp), color = PreviewColors.OnBackground, strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun UnsupportedPane(
    file: FileItem.File,
    onOpenExternal: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
    allowExternal: Boolean = true,
) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        FileTypeTile(tileKind(file.kind), size = 88.dp, cornerRadius = 24.dp)
        Text(
            file.name, color = PreviewColors.OnBackground, style = MaterialTheme.typography.titleMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        Text(formatBytes(file.size), color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium)
        Text("暂不支持内置预览这种文件", color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium)
        Row(
            Modifier.padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (allowExternal) Button(onClick = onOpenExternal, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(YunxiaIcons.ExternalLink, null, Modifier.size(18.dp))
                Text("用其他应用打开", Modifier.padding(start = 8.dp))
            }
            OutlinedButton(onClick = onDownload, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(YunxiaIcons.Download, null, Modifier.size(18.dp))
                Text("下载", Modifier.padding(start = 8.dp))
            }
        }
    }
}

private fun tileKind(kind: FileKind): FileTileKind = when (kind) {
    FileKind.Folder -> FileTileKind.Folder
    FileKind.Image -> FileTileKind.Image
    FileKind.Video -> FileTileKind.Video
    FileKind.Audio -> FileTileKind.Audio
    FileKind.Pdf -> FileTileKind.Pdf
    FileKind.Spreadsheet -> FileTileKind.Spreadsheet
    FileKind.Text -> FileTileKind.Text
    FileKind.Archive -> FileTileKind.Archive
    FileKind.Other -> FileTileKind.Other
}

@Composable
private fun TopBar(title: String, subtitle: String?, onBack: () -> Unit, onMore: (() -> Unit)?, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(PreviewColors.Scrim)
            .windowInsetsPadding(WindowInsets.statusBars)
            .heightIn(min = 64.dp)
            .padding(BarContentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, Modifier.size(48.dp)) {
            Icon(YunxiaIcons.Back, contentDescription = "返回", tint = PreviewColors.OnBackground)
        }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                title, color = PreviewColors.OnBackground, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle, color = PreviewColors.Muted, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onMore != null) {
            IconButton(onClick = onMore, Modifier.size(48.dp)) {
                Icon(YunxiaIcons.More, contentDescription = "文件选项", tint = PreviewColors.OnBackground)
            }
        }
    }
}

@Composable
private fun ActionBar(cb: PreviewCallbacks) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        if (!cb.encrypted) ActionItem(YunxiaIcons.Link, "分享链接", PreviewColors.OnBackground, cb.onShare)
        ActionItem(YunxiaIcons.Download, "下载", PreviewColors.OnBackground, cb.onDownload)
        ActionItem(YunxiaIcons.Trash, "删除", PreviewColors.Danger, cb.onDelete)
    }
}

@Composable
private fun ActionItem(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Column(
        Modifier
            .widthIn(min = 72.dp)
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Text(label, color = tint, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Dialogs(state: PreviewUiState, cb: PreviewCallbacks) {
    when (val d = state.dialog) {
        is PreviewDialog.Rename -> RenameFile(d.file.name, cb.onConfirmRename, cb.onDismissDialog)
        is PreviewDialog.ConfirmDelete -> ConfirmDialog(
            title = "永久删除“${d.file.name}”？",
            message = "删除后无法恢复。",
            confirmText = "删除", onConfirm = cb.onConfirmDelete, onDismiss = cb.onDismissDialog,
            icon = YunxiaIcons.Trash, destructive = true,
        )
        is PreviewDialog.ConfirmDownload -> ConfirmDialog(
            title = "现在下载吗？",
            message = "“${d.file.name}”共 ${formatBytes(d.file.size)}，下载会消耗较多流量。",
            confirmText = "下载", onConfirm = cb.onConfirmDownload, onDismiss = cb.onDismissDialog,
            icon = YunxiaIcons.Download,
        )
        null -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoSheet(state: PreviewUiState, cb: PreviewCallbacks) {
    val info = state.info ?: return
    val copy = rememberCopier("文本")
    ModalBottomSheet(onDismissRequest = cb.onDismissInfo) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text(
                info.file.name, style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            val f = info.file
            val d = info.details
            val path = "oss://${f.bucket.name}/${f.key}"
            if (f.encrypted) KeyValueRow("加密", "已加密（保险箱内的文件）")
            KeyValueRow("路径", path, mono = true, onCopy = if (f.encrypted) null else { { copy(path) } })
            KeyValueRow("大小", formatBytes(f.size))
            f.lastModifiedMillis?.let { KeyValueRow("修改时间", formatShortDate(it)) }
            KeyValueRow("存储类型", storageClassLabel(f.storageClass))
            when {
                d != null -> {
                    d.contentType?.let { KeyValueRow("类型", it) }
                    d.imageSize?.let { KeyValueRow("尺寸", "${it.first} × ${it.second}") }
                    d.effectiveAcl?.takeIf { !f.encrypted }?.let { KeyValueRow("访问权限", aclLabel(it)) }
                    (d.file.eTag ?: f.eTag)?.let { tag -> KeyValueRow("ETag", tag, mono = true, onCopy = { copy(tag) }) }
                    d.crc64?.let { KeyValueRow("CRC64", it, mono = true) }
                    d.publicUrl?.takeIf { !f.encrypted }?.let { u -> KeyValueRow("公开地址", u, mono = true, onCopy = { copy(u) }) }
                    d.userMeta.forEach { (k, v) -> KeyValueRow("元数据 $k", v) }
                }
                info.error != null -> Text(
                    "${info.error.title}：${info.error.message}",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                else -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

private fun aclLabel(acl: Acl): String = when (acl) {
    Acl.Private -> "私有"
    Acl.PublicRead -> "公共读"
    Acl.PublicReadWrite -> "公共读写"
    Acl.Default -> "继承 Bucket"
    Acl.Unknown -> "未知"
}
