package app.yunxia.feature.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.BackupCardUi
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.Favorite
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKinds
import app.yunxia.core.designsystem.component.*
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.format.formatCount
import app.yunxia.core.designsystem.format.regionDisplayName
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.Acl
import kotlin.math.abs

internal class StorageHome(
    val spaces: List<BucketSummary>,
    val index: Int,
    val favorites: List<Favorite>,
    val onSwitch: (index: Int, slideLeft: Boolean) -> Unit,
    val onChoose: () -> Unit,
    val onRefresh: () -> Unit,
    val error: String?,
    val backup: BackupCardUi? = null,
    val onOpenBackup: () -> Unit = {},
)

internal fun spaceIndex(spaces: List<BucketSummary>, name: String?) =
    spaces.indexOfFirst { it.ref.name == name }.coerceAtLeast(0)

/** Distances and velocities are density-independent. Do not cycle on a tap or an aborted drag. */
internal fun spaceAfterDrag(index: Int, count: Int, distance: Float, velocity: Float): Int {
    if (count < 2 || abs(distance) < 20 || (abs(distance) < 47 && abs(velocity) < 440)) return index
    val delta = if (distance < 0) 1 else -1
    return (index + delta + count) % count
}

internal fun spaceCaption(bucket: BucketSummary): String {
    val stats = bucket.stat?.let { "已用 ${formatBytes(it.storageBytes)}  ·  ${formatCount(it.objectCount)} 个文件" }
        ?: regionDisplayName(bucket.ref.region)
    return when (bucket.acl) {
        Acl.PublicRead -> "公共读  ·  $stats"
        Acl.PublicReadWrite -> "公共读写  ·  $stats"
        else -> stats
    }
}

/** What the round add button of the home page offers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddSheet(actions: BrowserActions, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("添加", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        SheetRow(YunxiaIcons.Upload, "上传文件") { onDismiss(); actions.onUpload() }
        SheetRow(YunxiaIcons.FolderPlus, "新建文件夹") { onDismiss(); actions.onShowNewFolder() }
        actions.onCreateVault?.let { create -> SheetRow(YunxiaIcons.Lock, "新建加密保险箱") { onDismiss(); create() } }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
internal fun ShortcutList(home: StorageHome, actions: BrowserActions, inset: Dp, onRoot: () -> Unit) {
    if (home.favorites.isEmpty()) {
        ScrollableCenter {
            EmptyState(YunxiaIcons.Star, "暂无常用位置", "轻点文件或文件夹右侧的更多按钮，加入常用。", action = YxAction("浏览全部文件", onRoot))
        }
    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = inset)) {
        items(home.favorites, key = { it.fileKey?.let { key -> "f:$key" } ?: "d:${it.location.ossPath}" }) { favorite ->
            val target = favorite.location
            val fileKey = favorite.fileKey
            if (fileKey != null) {
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
                    .clickable { actions.onOpenFavoriteFile(fileKey) }.padding(start = 24.dp, end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
                    if (fileKey.endsWith(".md", true)) MarkdownTile(size = 40.dp)
                    else FileTypeTile(FileKinds.of(fileKey).toTile(), size = 40.dp)
                    Column(Modifier.weight(1f)) {
                        Text(favorite.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (target.prefix.isNotEmpty()) Text(target.prefix, style = MaterialTheme.typography.bodySmall,
                            color = YunxiaTheme.colors.mutedText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { actions.onToggleFileFavorite(fileKey) }) {
                        Icon(YunxiaIcons.Star, "移出常用", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            } else FolderRow(
                FileItem.Folder(favorite.label, target), false, false,
                onClick = { if (target.prefix.isEmpty()) onRoot() else actions.onNavigate(target) },
                subtitle = target.prefix.trimEnd('/').substringBeforeLast('/', "").ifEmpty { null },
                onFavorite = { actions.onToggleFavorite(target) }, favorite = true, actions = actions,
            )
        }
    }
}
