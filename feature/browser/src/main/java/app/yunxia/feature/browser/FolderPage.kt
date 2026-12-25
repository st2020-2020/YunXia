package app.yunxia.feature.browser

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.Location
import app.yunxia.core.designsystem.component.FolderCover
import app.yunxia.core.designsystem.component.FrostedBar
import app.yunxia.core.designsystem.component.GalleryEase
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.sharedFront
import app.yunxia.core.designsystem.theme.FolderTint
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.designsystem.theme.tint

/** The page behind an opened folder: its own light colour, with the first photo's light at the top. */
internal fun Modifier.folderBackdrop(tint: FolderTint, cover: FolderCover?): Modifier = drawWithCache {
    val reach = 330.dp.toPx().coerceAtMost(size.height)
    val fade = Brush.verticalGradient(0f to tint.wash.copy(alpha = .38f), 1f to tint.wash, endY = reach)
    val glow = Brush.radialGradient(
        listOf(tint.glow.copy(alpha = .75f), Color.Transparent), Offset(size.width * .86f, 0f), size.width * .95f,
    )
    onDrawBehind {
        drawRect(tint.wash)
        if (cover != null) clipRect(bottom = reach) {
            drawImage(
                cover.soft, dstOffset = IntOffset((-size.width * .3f).toInt(), (-reach * .55f).toInt()),
                dstSize = IntSize((size.width * 1.6f).toInt(), (reach * 1.75f).toInt()), alpha = .8f,
                colorFilter = Vivid, filterQuality = FilterQuality.High,
            )
        } else drawRect(glow, size = Size(size.width, reach))
        drawRect(fade, size = Size(size.width, reach))
    }
}

private val Vivid = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.35f) })

@Composable
internal fun pageTint(state: BrowserUiState): FolderTint =
    if (state.vault != null || state.lockedVault != null) TintRole.Vault.tint else YunxiaTheme.tints.of(state.location.displayName)

/** Back, search and the rarely used actions. The title moves here once the large one has scrolled away. */
@Composable
internal fun FolderTopBar(state: BrowserUiState, actions: BrowserActions, scrolled: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val title by animateFloatAsState(if (scrolled) 1f else 0f, tween(180, easing = GalleryEase), label = "Small title")
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = actions.onBack) { Icon(YunxiaIcons.Back, "返回") }
        Text(
            state.location.displayName, Modifier.weight(1f).padding(horizontal = 4.dp).graphicsLayer { alpha = title },
            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = { actions.onSearch() }) { Icon(YunxiaIcons.Search, "在文件夹内搜索") }
        if (state.pickingShare || state.lockedVault != null) return@Row
        Box {
            IconButton(onClick = { menu = true }) { Icon(YunxiaIcons.More, "更多") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("新建文件夹") }, leadingIcon = { Icon(YunxiaIcons.FolderPlus, null) },
                    onClick = { menu = false; actions.onShowNewFolder() },
                )
                val create = actions.onCreateVault
                if (create != null && canCreateVaultHere(state.vault != null, state.searchActive, state.pickingShare)) DropdownMenuItem(
                    text = { Text("新建加密保险箱") }, leadingIcon = { Icon(YunxiaIcons.Lock, null) },
                    onClick = { menu = false; create() },
                )
                DropdownMenuItem(
                    text = { Text(if (state.isFavorite) "取消常用" else "收藏此文件夹") }, leadingIcon = { Icon(YunxiaIcons.Star, null) },
                    onClick = { menu = false; actions.onToggleFavorite(state.location) },
                )
                DropdownMenuItem(
                    text = { Text("刷新") }, leadingIcon = { Icon(YunxiaIcons.Refresh, null) },
                    onClick = { menu = false; actions.onRefresh() },
                )
            }
        }
    }
}

/** Path above, large name, and how much is loaded. Part of the scrolling content. */
@Composable
internal fun FolderHeading(state: BrowserUiState, actions: BrowserActions, onEditPath: () -> Unit) {
    val crumbs = state.location.crumbs
    Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, bottom = 14.dp)) {
        if (crumbs.size > 1) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState(Int.MAX_VALUE)), verticalAlignment = Alignment.CenterVertically,
        ) {
            crumbs.dropLast(1).forEachIndexed { i, parent: Location ->
                Text(
                    if (i == 0) parent.bucket.name else parent.displayName,
                    Modifier.clickable(onClickLabel = "打开") { actions.onNavigate(parent) }.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText, maxLines = 1,
                )
                Text("  /  ", style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
            }
        }
        Text(
            if (state.pickingShare) "选择要分享的文件" else state.location.displayName,
            Modifier.clickable(onClickLabel = "输入路径", onClick = onEditPath).semantics { heading() },
            style = MaterialTheme.typography.displayMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        val count = when {
            state.lockedVault != null -> null
            state.filter != TypeFilter.All -> state.filter.label + "  ×"
            state.initialLoading || state.error != null -> null
            state.hasMore -> "已加载 ${state.loadedCount} 项"
            else -> "${state.loadedCount} 项"
        }
        if (count != null) Text(
            count,
            if (state.filter == TypeFilter.All) Modifier.padding(vertical = 4.dp)
            else Modifier.clickable(onClickLabel = "清除筛选") { actions.onSetFilter(TypeFilter.All) }.padding(vertical = 12.dp),
            style = MaterialTheme.typography.bodyLarge, color = YunxiaTheme.colors.mutedText,
        )
    }
}

/** The folder's own front, now holding what one does with an open folder. */
@Composable
internal fun FolderToolbar(state: BrowserUiState, actions: BrowserActions, tint: FolderTint, covers: List<FolderCover>) {
    FrostedBar(tint, covers, Modifier.fillMaxWidth().sharedFront(state.location.ossPath)) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 10.dp, end = 14.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SortButton(state, actions, tint.ink)
            ViewButton(state, actions, tint.ink)
            Spacer(Modifier.weight(1f))
            if (!state.pickingShare) Button(
                actions.onUpload, Modifier.heightIn(min = 52.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (tint.ink == Color.White) Color.White else MaterialTheme.colorScheme.primary,
                    contentColor = if (tint.ink == Color.White) Color(0xFF1B1E27) else MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(YunxiaIcons.Upload, null, Modifier.size(20.dp))
                Text("上传到这里", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
            }
        }
    }
}
