package app.yunxia.feature.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.TransferTask
import app.yunxia.core.designsystem.component.BadgeTone
import app.yunxia.core.designsystem.component.FileTileKind
import app.yunxia.core.designsystem.component.FileTypeTile
import app.yunxia.core.designsystem.component.MarkdownTile
import app.yunxia.core.designsystem.component.StatusBadge
import app.yunxia.core.designsystem.component.TransferProgressBar
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.StorageClass
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Preview helper: theme following the system dark mode (the design-system one is internal). */
@Composable
internal fun PreviewTheme(content: @Composable () -> Unit) =
    YunxiaTheme(darkTheme = isSystemInDarkTheme(), content = content)

/** Where thumbnails come from; null in previews so tiles render instead. */
@Immutable
class ThumbnailSource(
    val url: (FileItem.File, Int) -> String?,
    val cacheKey: (FileItem.File, Int) -> String,
)

fun FileKind.toTile(): FileTileKind = when (this) {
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

/** Image thumbnail via Coil (stable cache key; presigned URLs change on every call) or a type tile. */
@Composable
internal fun FileThumb(
    file: FileItem.File,
    thumbnails: ThumbnailSource?,
    px: Int,
    modifier: Modifier = Modifier,
    tileSize: Dp = 44.dp,
    corner: Dp = 10.dp,
) {
    val url = if (file.kind == FileKind.Image && thumbnails != null) {
        remember(file.key, file.eTag, px, thumbnails) { thumbnails.url(file, px) }
    } else null
    if (url != null && thumbnails != null) {
        val context = LocalContext.current
        val key = remember(file.key, file.eTag, px, thumbnails) { thumbnails.cacheKey(file, px) }
        val request = remember(key) {
            val request = ImageRequest.Builder(context).data(url).memoryCacheKey(key)
            // Decrypted vault content must not be written to Coil's disk cache.
            if (app.yunxia.core.data.VaultUrls.isDecrypted(url)) request.diskCachePolicy(CachePolicy.DISABLED)
            else request.diskCacheKey(key)
            request.build()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        )
    } else if (file.name.endsWith(".md", true) || file.name.endsWith(".markdown", true)) {
        MarkdownTile(modifier, tileSize)
    } else {
        FileTypeTile(file.kind.toTile(), modifier, size = tileSize, cornerRadius = corner)
    }
}

/** Subtle 「未加密」 tag for plain entries inside an unlocked vault. */
@Composable
internal fun PlainTag() {
    Text(PLAIN_TAG, style = MaterialTheme.typography.labelSmall, color = YunxiaTheme.colors.mutedText, maxLines = 1)
}

/** Storage-class badge, only for exceptions. */
@Composable
internal fun StorageBadge(storageClass: StorageClass) {
    when (storageClass) {
        StorageClass.IA -> StatusBadge("低频", BadgeTone.Neutral)
        StorageClass.Archive, StorageClass.ColdArchive, StorageClass.DeepColdArchive ->
            StatusBadge("归档 · 需解冻", BadgeTone.Archive)
        else -> Unit
    }
}

@Composable
private fun SelectMark(selected: Boolean, modifier: Modifier = Modifier) {
    if (selected) {
        Box(modifier.size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Icon(YunxiaIcons.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
        }
    } else {
        Box(modifier.size(24.dp).clip(CircleShape).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
    }
}

@Composable
private fun Modifier.fileLine(inset: Dp = 71.dp): Modifier {
    val line = YunxiaTheme.colors.divider
    return drawBehind {
        drawLine(line, Offset(inset.toPx(), size.height - .5f), Offset(size.width - 24.dp.toPx(), size.height - .5f))
    }
}

/**
 * Folder icon with a small lock badge for encrypted folders. A vault root gets a filled badge, folders
 * inside a vault a quieter outlined one. Drawn here (not in the design system) to keep the change local.
 */
@Composable
internal fun FolderTile(folder: FileItem.Folder, size: Dp, vaultRoot: Boolean = false, modifier: Modifier = Modifier) {
    if (!folder.encrypted && !vaultRoot) {
        FileTypeTile(FileTileKind.Folder, modifier, size = size)
        return
    }
    val badge = if (vaultRoot) size * .5f else size * .42f
    Box(modifier.size(size)) {
        FileTypeTile(FileTileKind.Folder, size = size)
        Box(
            Modifier.align(Alignment.BottomEnd).size(badge).clip(CircleShape)
                .background(if (vaultRoot) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.surface)
                .then(if (vaultRoot) Modifier else Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                YunxiaIcons.Lock, if (vaultRoot) "加密保险箱" else "已加密",
                tint = if (vaultRoot) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(badge * .66f),
            )
        }
    }
}

@Composable
private fun FolderMore(
    folder: FileItem.Folder, favorite: Boolean, onFavorite: () -> Unit,
    modifier: Modifier = Modifier, actions: BrowserActions? = null, vaultMenu: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }) { Icon(YunxiaIcons.More, "更多操作：${folder.name}", Modifier.size(21.dp)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(if (favorite) "移出常用" else "加入常用") },
                leadingIcon = { Icon(YunxiaIcons.Star, null) },
                onClick = { open = false; onFavorite() },
            )
            if (actions != null && folder.location.prefix.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text("重命名") }, leadingIcon = { Icon(YunxiaIcons.Edit, null) },
                    onClick = { open = false; actions.onShowRename(folder) },
                )
                DropdownMenuItem(
                    text = { Text("移动到") }, leadingIcon = { Icon(YunxiaIcons.FolderMove, null) },
                    onClick = { open = false; actions.onPick(true, listOf(folder)) },
                )
                DropdownMenuItem(
                    text = { Text("复制到") }, leadingIcon = { Icon(YunxiaIcons.Copy, null) },
                    onClick = { open = false; actions.onPick(false, listOf(folder)) },
                )
                DropdownMenuItem(
                    text = { Text("删除") }, leadingIcon = { Icon(YunxiaIcons.Trash, null) },
                    onClick = { open = false; actions.onDelete(listOf(folder)) },
                )
                if (vaultMenu && canConvertToVault(folder, searching = false, pickingShare = false)) {
                    actions.onMakeVault?.let { make ->
                        DropdownMenuItem(
                            text = { Text("设为加密保险箱") }, leadingIcon = { Icon(YunxiaIcons.Lock, null) },
                            onClick = { open = false; make(folder) },
                        )
                    }
                    actions.onOpenExistingVault?.let { openExisting ->
                        DropdownMenuItem(
                            text = { Text("作为加密文件夹打开") }, leadingIcon = { Icon(YunxiaIcons.Lock, null) },
                            onClick = { open = false; openExisting(folder) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun FolderRow(
    folder: FileItem.Folder,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    favorite: Boolean = false,
    onFavorite: (() -> Unit)? = null,
    actions: BrowserActions? = null,
    vaultRoot: Boolean = false,
    vaultMenu: Boolean = false,
    plain: Boolean = false,
) {
    Row(
        modifier.fileLine().fillMaxWidth().heightIn(min = 60.dp)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else androidx.compose.ui.graphics.Color.Transparent)
            .semantics { this.selected = selected }
            .clickable(onClick = onClick).padding(start = 24.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        FolderTile(folder, 32.dp, vaultRoot)
        Column(Modifier.weight(1f)) {
            Text(folder.name, style = MaterialTheme.typography.bodyLarge, letterSpacing = (-.24).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (plain) PlainTag()
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (selectionMode) SelectMark(selected, Modifier.padding(end = 12.dp))
        else if (onFavorite != null) FolderMore(folder, favorite, onFavorite, actions = actions, vaultMenu = vaultMenu)
        else Icon(YunxiaIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(end = 4.dp).size(20.dp))
    }
}

@Composable
internal fun FileRow(
    file: FileItem.File,
    thumbnails: ThumbnailSource?,
    thumbPx: Int,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    parentPath: String? = null,
    plain: Boolean = false,
) {
    val stackMeta = LocalWindowInfo.current.containerDpSize.width < 360.dp || LocalDensity.current.fontScale > 1.18f
    Row(
        modifier.fileLine().fillMaxWidth().heightIn(min = 60.dp)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else androidx.compose.ui.graphics.Color.Transparent)
            .semantics { this.selected = selected }
            .clickable(onClick = onClick).padding(start = 24.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        FileThumb(file, thumbnails, thumbPx, Modifier.size(32.dp), tileSize = 32.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(file.name, style = MaterialTheme.typography.bodyLarge, letterSpacing = (-.24).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (stackMeta) Text(formatBytes(file.size), style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
            StorageBadge(file.storageClass)
            if (plain) PlainTag()
            if (parentPath != null) {
                Text(parentPath, style = YunxiaTheme.mono, color = YunxiaTheme.colors.mutedText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!stackMeta) Text(formatBytes(file.size), style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText, maxLines = 1)
        if (selectionMode) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { SelectMark(selected) }
        } else {
            IconButton(onClick = onMore) {
                Icon(YunxiaIcons.More, "更多操作：${file.name}", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(21.dp))
            }
        }
    }
}

/** Reserve a separate label and action line so controls never obscure a thumbnail. */
@Composable
internal fun GridCell(
    item: FileItem,
    thumbnails: ThumbnailSource?,
    thumbPx: Int,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    actions: BrowserActions,
    favorite: Boolean,
    modifier: Modifier = Modifier,
    vaultRoot: Boolean = false,
    vaultMenu: Boolean = false,
    plain: Boolean = false,
) {
    val scale by androidx.compose.animation.core.animateFloatAsState(
        if (selected) .91f else 1f,
        androidx.compose.animation.core.tween(260, easing = app.yunxia.core.designsystem.component.GalleryEase),
    )
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceContainer else androidx.compose.ui.graphics.Color.Transparent)
            .semantics { this.selected = selected }.clickable(onClick = onClick),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.padding(top = 8.dp).size(56.dp).graphicsLayer { scaleX = scale; scaleY = scale },
                contentAlignment = Alignment.Center) {
                when (item) {
                    is FileItem.Folder -> FolderTile(item, 50.dp, vaultRoot)
                    is FileItem.File -> FileThumb(item, thumbnails, thumbPx, Modifier.size(50.dp), tileSize = 50.dp)
                }
            }
            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item is FileItem.File) Text(formatBytes(item.size), style = MaterialTheme.typography.labelSmall,
                maxLines = 1, color = YunxiaTheme.colors.mutedText)
            if (plain) PlainTag()
        }
        if (selectionMode) SelectMark(selected, Modifier.align(Alignment.TopStart).padding(4.dp))
        else {
            val more = Modifier.align(Alignment.TopEnd).size(48.dp)
            when (item) {
                is FileItem.Folder -> FolderMore(item, favorite, { actions.onToggleFavorite(item.location) }, more, actions, vaultMenu)
                is FileItem.File -> IconButton(onClick = { actions.onOpenDetail(item) }, modifier = more) {
                    Icon(YunxiaIcons.More, "更多操作：${item.name}", Modifier.size(18.dp))
                }
            }
        }
    }
}

/** An in-progress upload into the folder being viewed: name, progress and a pause/resume button. */
@Composable
internal fun UploadRow(task: TransferTask, onPauseResume: () -> Unit, modifier: Modifier = Modifier) {
    val fraction = if (task.totalBytes > 0) task.doneBytes.toFloat() / task.totalBytes else 0f
    val paused = task.status == TransferStatus.Paused
    val statusText = when (task.status) {
        TransferStatus.Paused -> "已暂停 · ${(fraction * 100).toInt()}%"
        TransferStatus.Queued -> "等待上传"
        TransferStatus.WaitingForWifi -> "等待 Wi-Fi"
        TransferStatus.WaitingForNetwork -> "等待网络恢复"
        else -> "${(fraction * 100).toInt()}% · ${formatBytes(task.doneBytes)} / ${formatBytes(task.totalBytes)}"
    }
    Row(
        modifier.fileLine(84.dp).fillMaxWidth().heightIn(min = 67.dp).padding(start = 24.dp, end = 11.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(YunxiaIcons.Upload, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(task.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TransferProgressBar(fraction)
            Text(statusText, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
        }
        IconButton(onClick = onPauseResume) {
            Icon(
                if (paused) YunxiaIcons.Play else YunxiaIcons.Pause,
                if (paused) "继续上传：${task.displayName}" else "暂停上传：${task.displayName}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp),
            )
        }
    }
}

// ---------- Drag to select ----------

@Stable
internal class DragSelectState {
    var base: Set<String> = emptySet()
    var anchor: String? = null
    var pointer: Offset = Offset.Zero
    var dragging by mutableStateOf(false)
    var edgeSpeed by mutableFloatStateOf(0f)
    var suppressClicks by mutableStateOf(false)
    internal var reselect: () -> Unit = {}
}

/**
 * Long-press then drag to select a range of rows (list or grid). [keyAt] maps a pointer position to the
 * selection key of the row under it; [orderedKeys] is every selectable key in visual order.
 * The pointer position near the top/bottom edge drives [DragSelectState.edgeSpeed] for auto-scroll.
 */
@Composable
internal fun Modifier.dragSelect(
    state: DragSelectState,
    keyAt: (Offset) -> String?,
    orderedKeys: () -> List<String>,
    currentSelection: () -> Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
): Modifier {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val keyAtState = rememberUpdatedState(keyAt)
    val orderedState = rememberUpdatedState(orderedKeys)
    val selectionState = rememberUpdatedState(currentSelection)
    val changeState = rememberUpdatedState(onSelectionChange)
    var last by remember { mutableStateOf<String?>(null) }

    fun extend() {
        val anchor = state.anchor ?: return
        val current = keyAtState.value(state.pointer) ?: return
        val range = dragRange(orderedState.value(), anchor, current)
        if (range.isEmpty()) return
        val next = state.base + range
        if (next != selectionState.value()) {
            if (current != last) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            changeState.value(next)
        }
        last = current
    }
    state.reselect = ::extend

    fun end() {
        state.dragging = false
        state.edgeSpeed = 0f
        state.anchor = null
        last = null
        scope.launch {
            delay(300)
            if (!state.dragging) state.suppressClicks = false
        }
    }

    return this.pointerInput(Unit) {
        detectDragGesturesAfterLongPress(
            onDragStart = { offset ->
                val key = keyAtState.value(offset) ?: return@detectDragGesturesAfterLongPress
                state.suppressClicks = true
                state.dragging = true
                state.pointer = offset
                state.anchor = key
                state.base = selectionState.value()
                last = key
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                changeState.value(state.base + key)
            },
            onDrag = { change, _ ->
                if (state.anchor != null) {
                    change.consume()
                    state.pointer = change.position
                    val zone = 72.dp.toPx()
                    val h = size.height.toFloat()
                    state.edgeSpeed = when {
                        change.position.y < zone -> -((zone - change.position.y) / zone).coerceIn(0f, 1f) * 28f
                        change.position.y > h - zone -> ((change.position.y - (h - zone)) / zone).coerceIn(0f, 1f) * 28f
                        else -> 0f
                    }
                    extend()
                }
            },
            onDragEnd = { end() },
            onDragCancel = { end() },
        )
    }
}
