package app.yunxia.feature.browser

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import app.yunxia.core.designsystem.component.rememberDevicePhotos
import app.yunxia.core.designsystem.component.printTurn
import app.yunxia.core.designsystem.component.pageGlow
import app.yunxia.core.designsystem.component.BackupFolder
import app.yunxia.core.data.BackupCardUi
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.Location
import app.yunxia.core.data.SortField
import app.yunxia.core.data.SortOrder
import app.yunxia.core.data.TransferTask
import app.yunxia.core.designsystem.LocalAppChrome
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.GalleryTab
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.component.SkeletonRow
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.feature.vault.VaultUnlockPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.lazy.grid.items as gridItems

/** Every callback the browser UI can raise; defaults are no-ops so previews stay trivial. */
class BrowserActions(
    val onBack: () -> Unit = {},
    val onNavigate: (Location) -> Unit = {},
    val onOpenPreview: (FileItem.File) -> Unit = {},
    val onShareLink: (FileItem.File) -> Unit = {},
    val onUpload: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onLoadAll: () -> Unit = {},
    val onSetFilter: (TypeFilter) -> Unit = {},
    val onSetSort: (SortOrder) -> Unit = {},
    val onSetViewMode: (ViewMode) -> Unit = {},
    val onSearch: () -> Unit = {},
    val onSubmitSearch: () -> Unit = {},
    val onManageHistory: () -> Unit = {},
    val onClearHistory: () -> Unit = {},
    val onChooseScope: () -> Unit = {},
    val onOpenRecent: (Location, String) -> Unit = { _, _ -> },
    val onQuery: (String) -> Unit = {},
    val onToggleSelection: (String) -> Unit = {},
    val onSetSelection: (Set<String>) -> Unit = {},
    val onClearSelection: () -> Unit = {},
    val onToggleSelectAll: () -> Unit = {},
    val onOpenDetail: (FileItem.File) -> Unit = {},
    val onCloseDetail: () -> Unit = {},
    val onRetryDetail: () -> Unit = {},
    val onShowNewFolder: () -> Unit = {},
    val onCreateFolder: (String) -> Unit = {},
    val onShowRename: (FileItem) -> Unit = {},
    val onRename: (FileItem, String) -> Unit = { _, _ -> },
    val onDeleteSelection: () -> Unit = {},
    val onDelete: (List<FileItem>) -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onDownloadSelection: () -> Unit = {},
    val onDownload: (FileItem.File) -> Unit = {},
    val onConfirmDownload: (wifiOnly: Boolean) -> Unit = {},
    val onCopyLinksSelection: () -> Unit = {},
    val onCopyLink: (FileItem.File) -> Unit = {},
    val onCopyPath: (FileItem.File) -> Unit = {},
    val onPick: (move: Boolean, items: List<FileItem>) -> Unit = { _, _ -> },
    val onPickSelection: (move: Boolean) -> Unit = {},
    val onTargetPicked: (Location) -> Unit = {},
    val onDismissDialog: () -> Unit = {},
    val onToggleFavorite: (Location) -> Unit = {},
    val onToggleFileFavorite: (String) -> Unit = {},
    val onOpenFavoriteFile: (String) -> Unit = {},
    val onPauseResume: (TransferTask) -> Unit = {},
    val onOpenRamConsole: () -> Unit = {},
    /** 新建加密保险箱 in the 添加 menu; null hides the entry. */
    val onCreateVault: (() -> Unit)? = null,
    /** 设为加密保险箱 on an (empty) ordinary folder; null hides the entry. */
    val onMakeVault: ((FileItem.Folder) -> Unit)? = null,
    /** 作为加密文件夹打开 for an rclone crypt folder; null hides the entry. */
    val onOpenExistingVault: ((FileItem.Folder) -> Unit)? = null,
    val onLockVault: (vaultId: String) -> Unit = {},
)

private fun defaultOrder(field: SortField) = SortOrder(field, ascending = field == SortField.Name)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserContent(
    state: BrowserUiState,
    actions: BrowserActions,
    thumbnails: ThumbnailSource?,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    home: StorageHome? = null,
    peeks: FolderPeeks? = null,
) {
    val chrome = LocalAppChrome.current
    LaunchedEffect(state.selectionMode) { chrome.bottomBarHidden = state.selectionMode }
    DisposableEffect(Unit) { onDispose { chrome.bottomBarHidden = false } }

    BackHandler(enabled = state.selectionMode) { actions.onClearSelection() }

    val listState = key(state.query, state.searchLocation) { rememberLazyListState() }
    val gridState = rememberLazyGridState()
    val dragState = remember { DragSelectState() }
    var pathEditOpen by remember { mutableStateOf(false) }
    val now = remember { System.currentTimeMillis() }

    var shortcuts by rememberSaveable { mutableStateOf(false) }
    val compact = LocalWindowInfo.current.containerDpSize.height < 510.dp
    val density = LocalDensity.current
    val showHome = home != null && !state.searchActive && !state.selectionMode
    val folderPage = home == null && !state.searchActive
    val showingFavorites = showHome && shortcuts
    BackHandler(enabled = showingFavorites) { shortcuts = false }

    if (home != null) {
        var adding by rememberSaveable { mutableStateOf(false) }
        DisposableEffect(chrome) {
            val open = { adding = true }
            chrome.onAdd = open
            // The next space's page may already have taken over while this one slides out.
            onDispose { if (chrome.onAdd === open) chrome.onAdd = null }
        }
        if (adding) AddSheet(actions) { adding = false }
    }

    LaunchedEffect(dragState, state.viewMode) {
        snapshotFlow { dragState.edgeSpeed }.collectLatest { speed ->
            while (speed != 0f) {
                if (state.viewMode == ViewMode.List) listState.scrollBy(speed) else gridState.scrollBy(speed)
                dragState.reselect()
                delay(16)
            }
        }
    }

    val scrolled by remember(state.viewMode) {
        derivedStateOf {
            if (state.viewMode == ViewMode.List) listState.firstVisibleItemIndex > 0 else gridState.firstVisibleItemIndex > 0
        }
    }
    val tint = pageTint(state)
    val covers = if (folderPage) peeks?.known(state.location)?.covers.orEmpty() else emptyList()
    val page = when {
        home != null -> Modifier.pageGlow()
        folderPage -> Modifier.folderBackdrop(tint, covers.firstOrNull())
        else -> Modifier.background(MaterialTheme.colorScheme.background)
    }
    Scaffold(
        modifier = modifier.then(page).then(if (state.searchActive && !state.selectionMode) Modifier.navigationBarsPadding() else Modifier),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            when {
                state.selectionMode -> SelectionTopBar(state, actions)
                state.searchActive -> SearchTopBar(state, actions)
                home != null -> HomeHeader(home, actions, compact)
                else -> FolderTopBar(state, actions, scrolled)
            }
        },
        bottomBar = {
            if (state.selectionMode) SelectionActionBar(state, actions)
            else if (folderPage && state.lockedVault == null) FolderToolbar(state, actions, tint, covers)
        },
        snackbarHost = { SnackbarHost(snackbarHostState, if (showHome) Modifier.padding(bottom = chrome.dockInset) else Modifier) },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        // Content continues behind the floating bars and ends above them.
        val inset = padding.calculateBottomPadding() + (if (showHome) chrome.dockInset else 0.dp) + 16.dp
        Column(Modifier.padding(top = padding.calculateTopPadding()).fillMaxSize()) {
            if (showHome) {
                home.error?.let {
                    InfoBanner(YunxiaIcons.Warning, it, Modifier.padding(horizontal = 18.dp), action = YxAction("重试", home.onRefresh))
                }
                HomeBar(state, actions, showingFavorites) { shortcuts = it }
            }
            if (home != null && !showingFavorites) Notices(state, actions)
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = { peeks?.refresh(); actions.onRefresh(); home?.onRefresh?.invoke() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                if (state.searchActive) {
                    val thumbPx = with(density) { 44.dp.roundToPx() }
                    FileList(state, actions, thumbnails.takeIf { state.showThumbnails }, thumbPx, listState, dragState, inset)
                } else {
                    val heading: (@Composable () -> Unit)? = if (home != null) null else {
                        {
                            Column {
                                FolderHeading(state, actions) { pathEditOpen = true }
                                Notices(state, actions)
                            }
                        }
                    }
                    AnimatedContent(
                        targetState = showingFavorites,
                        transitionSpec = { slidePanes(if (targetState) SlideDirection.Start else SlideDirection.End) },
                        label = "Files and favorites",
                    ) { favorites ->
                        if (favorites && home != null) ShortcutList(home, actions, inset) { shortcuts = false }
                        else BrowserBody(
                            state, actions, thumbnails, peeks, listState, gridState, dragState, now, inset, heading, home,
                        )
                    }
                }
            }
        }
    }

    BrowserOverlays(state, actions, thumbnails)
    if (pathEditOpen) {
        PathEditDialog(
            location = state.location,
            onDismiss = { pathEditOpen = false },
            onGo = { pathEditOpen = false; actions.onNavigate(it) },
        )
    }
}

/** Vault state and other facts that change how the files below should be read. */
@Composable
private fun Notices(state: BrowserUiState, actions: BrowserActions) {
    vaultStrip(state.vault)?.let { VaultStripBar(it, actions) }
    if (state.lockedVault == null) undecryptableNotice(state.undecryptableCount)?.let {
        InfoBanner(
            icon = YunxiaIcons.Info, text = it, tone = app.yunxia.core.designsystem.component.BadgeTone.Neutral,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
        )
    }
    if (showPartialSortHint(state.sort, state.hasMore) && !state.initialLoading) {
        InfoBanner(
            icon = YunxiaIcons.Info,
            text = partialSortHint(state.sort, state.loadedCount),
            tone = app.yunxia.core.designsystem.component.BadgeTone.Neutral,
            action = YxAction(if (state.loadingAll) "加载中…" else "加载全部") { if (!state.loadingAll) actions.onLoadAll() },
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun BrowserBody(
    state: BrowserUiState,
    actions: BrowserActions,
    thumbnails: ThumbnailSource?,
    peeks: FolderPeeks?,
    listState: LazyListState,
    gridState: LazyGridState,
    dragState: DragSelectState,
    now: Long,
    inset: Dp,
    heading: (@Composable () -> Unit)?,
    home: StorageHome?,
) {
    val density = LocalDensity.current
    val listThumbPx = remember(density) { (44 * density.density).toInt() }
    val thumbs = if (state.showThumbnails) thumbnails else null
    val hero: (@Composable () -> Unit)? = home?.backup?.takeIf { !state.selectionMode }?.let { ui -> { HomeBackup(ui, home.onOpenBackup) } }
    val listed = state.lockedVault == null && !state.initialLoading && (state.items.isNotEmpty() || state.uploads.isNotEmpty())
    if (listed) {
        AnimatedContent(state.viewMode, transitionSpec = { changeLayout() }, label = "File layout") { mode ->
            if (mode == ViewMode.List) FileList(state, actions, thumbs, listThumbPx, listState, dragState, inset, heading ?: hero)
            else FileGrid(state, actions, thumbs, peeks, gridState, dragState, now, inset, heading ?: hero)
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        // A locked vault introduces itself.
        (heading ?: hero)?.takeIf { state.lockedVault == null }?.let { top -> Box(Modifier.padding(horizontal = if (heading == null) 18.dp else 0.dp)) { top() } }
        Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = inset)) { BodyMessage(state, actions) }
    }
}

/** Everything a folder can show instead of files. */
@Composable
private fun BodyMessage(state: BrowserUiState, actions: BrowserActions) {
    when {
        state.lockedVault != null -> {
            // The panel scrolls by itself; a second scroll container around it would crash. The view model
            // reloads when the vault unlocks, so refreshing here too would list twice.
            val locked = state.lockedVault
            VaultUnlockPanel(
                locked, onUnlocked = {}, onForgotten = actions.onBack,
                onOpenExisting = actions.onOpenExistingVault?.let { open ->
                    { open(FileItem.Folder(locked.root.displayName, locked.root, encrypted = true)) }
                },
            )
        }
        state.initialLoading -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { SkeletonRow(count = 9) }
        state.isFavorite && state.missingFolder && state.items.isEmpty() -> ScrollableCenter {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                EmptyState(YunxiaIcons.Folder, "原路径已失效", "文件夹可能已移动或删除。常用记录仍会保留。",
                    action = YxAction("查看上级目录") { actions.onNavigate(state.location.parent ?: Location(state.location.bucket)) })
                TextButton(onClick = { actions.onToggleFavorite(state.location) }) { Text("移出常用") }
            }
        }
        state.error != null && state.items.isEmpty() -> Box(Modifier.fillMaxSize()) {
            val e = state.error
            ErrorPanel(
                title = e.title,
                message = e.message,
                code = e.code,
                requestId = e.requestId,
                codeBlock = e.suggestedPolicy,
                primaryAction = YxAction("重试") { actions.onRefresh() },
                secondaryAction = if (e.kind == ErrorKind.AccessDenied) YxAction("打开 RAM 控制台") { actions.onOpenRamConsole() } else null,
                icon = if (e.kind == ErrorKind.AccessDenied || e.kind == ErrorKind.VaultLocked) YunxiaIcons.Lock else YunxiaIcons.Warning,
            )
        }
        state.hasMore -> ScrollableCenter {
            if (state.loadingMore) LoadingFooter(true, actions.onLoadMore)
            else EmptyState(
                YunxiaIcons.Filter, "已加载的文件中没有匹配项", "当前目录还有文件尚未加载。",
                action = YxAction("加载更多", actions.onLoadMore),
            )
        }
        else -> ScrollableCenter {
            if (state.filter != TypeFilter.All) {
                EmptyState(
                    YunxiaIcons.Filter, "没有${state.filter.label}",
                    "这个文件夹里没有符合条件的文件。",
                    action = YxAction("显示全部") { actions.onSetFilter(TypeFilter.All) },
                )
            } else {
                EmptyState(
                    YunxiaIcons.Folder, "这个文件夹是空的", "上传文件，或新建一个文件夹开始整理。",
                    action = YxAction("上传文件") { actions.onUpload() },
                )
            }
        }
    }
}

@Composable
private fun HomeBackup(ui: BackupCardUi, onOpen: () -> Unit) {
    // On a wide window the folder keeps its size instead of filling the screen.
    BackupFolder(
        "手机备份", ui.stateText, ui.progress, ui.running, rememberDevicePhotos(refresh = ui.running), onOpen,
        Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(bottom = 14.dp), attention = ui.attention,
    )
}

@Composable
internal fun ScrollableCenter(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) { content() }
}

private fun isSelectableKey(key: Any?): String? = (key as? String)?.takeIf { it.startsWith("d:") || it.startsWith("f:") }

@Composable
private fun FileList(
    state: BrowserUiState,
    actions: BrowserActions,
    thumbnails: ThumbnailSource?,
    thumbPx: Int,
    listState: LazyListState,
    dragState: DragSelectState,
    inset: Dp,
    heading: (@Composable () -> Unit)? = null,
) {
    PrefetchOnScroll(
        snapshot = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index to listState.layoutInfo.totalItemsCount },
        enabled = state.hasMore && (state.searchActive || state.viewMode == ViewMode.List),
        onNearEnd = actions.onLoadMore,
    )
    val orderedKeys = { state.items.map { it.selectionKey() } }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().dragSelect(
            state = dragState,
            keyAt = { pos ->
                listState.layoutInfo.visibleItemsInfo
                    .firstOrNull { pos.y >= it.offset && pos.y < it.offset + it.size }
                    ?.let { isSelectableKey(it.key) }
            },
            orderedKeys = orderedKeys,
            currentSelection = { state.selection },
            onSelectionChange = actions.onSetSelection,
        ),
        contentPadding = PaddingValues(bottom = inset),
    ) {
        if (state.searchActive) searchSections(state, actions)
        if (heading != null) item(key = "heading") { heading() }
        items(state.uploads, key = { "u:" + it.id }) { task ->
            UploadRow(task, onPauseResume = { actions.onPauseResume(task) })
        }
        items(state.items, key = { it.selectionKey() }) { item ->
            val key = item.selectionKey()
            val selected = key in state.selection
            val click = {
                if (!dragState.suppressClicks) {
                    if (state.selectionMode) actions.onToggleSelection(key)
                    else when (item) {
                        is FileItem.Folder -> actions.onNavigate(item.location)
                        is FileItem.File -> if (isPreviewable(item)) actions.onOpenPreview(item) else actions.onOpenDetail(item)
                    }
                }
            }
            when (item) {
                is FileItem.Folder -> FolderRow(
                    item, selected, state.selectionMode, click,
                    favorite = item.location in state.favoriteLocations,
                    onFavorite = { actions.onToggleFavorite(item.location) },
                    actions = actions,
                    vaultRoot = item.location in state.vaultRoots,
                    vaultMenu = !state.searchActive && !state.pickingShare && state.vault == null,
                    plain = !state.searchActive && isPlainInVault(item, state.vault),
                    subtitle = if (state.searchActive) item.location.prefix.removePrefix(state.searchLocation.prefix).trimEnd('/').substringBeforeLast('/', "").takeIf { it.isNotEmpty() } else null,
                )
                is FileItem.File -> FileRow(
                    file = item, thumbnails = thumbnails, thumbPx = thumbPx,
                    selected = selected, selectionMode = state.selectionMode,
                    onClick = click, onMore = { actions.onOpenDetail(item) },
                    plain = !state.searchActive && isPlainInVault(item, state.vault),
                    parentPath = if (state.searchActive) item.key.removePrefix(state.searchLocation.prefix).substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { "$it/" } else null,
                )
            }
        }
        if (state.loadingMore || state.hasMore) {
            item(key = "footer") { LoadingFooter(state.loadingMore, actions.onLoadMore) }
        }
    }
}

private val GridSide = 18.dp
private val GridGap = 9.dp

@Composable
private fun FileGrid(
    state: BrowserUiState,
    actions: BrowserActions,
    thumbnails: ThumbnailSource?,
    peeks: FolderPeeks?,
    gridState: LazyGridState,
    dragState: DragSelectState,
    now: Long,
    inset: Dp,
    heading: (@Composable () -> Unit)?,
) {
    PrefetchOnScroll(
        snapshot = { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index to gridState.layoutInfo.totalItemsCount },
        enabled = state.hasMore && state.viewMode == ViewMode.Grid,
        onNearEnd = actions.onLoadMore,
    )
    val sections = remember(state.items, state.sort) { buildSections(state.items, state.sort, now) }
    val largeText = LocalDensity.current.fontScale > 1.25f
    // Where this folder's photos stood before it was opened, so they can fly from there.
    val turns = remember(state.location, peeks?.known(state.location)) {
        val covers = peeks?.known(state.location)?.covers.orEmpty()
        covers.withIndex().associate { (i, cover) -> cover.id to printTurn(i, covers.size) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val units = if (wide) GRID_UNITS * 2 else GRID_UNITS
        val unit = (maxWidth - GridSide * 2 - GridGap * (units - 1)) / units
        fun span(n: Int) = unit * n + GridGap * (n - 1)
        val density = LocalDensity.current
        fun pixels(size: Dp): Int {
            // Round up so neighbouring sizes share one cached thumbnail. The extra covers cropping.
            val px = with(density) { (size * 1.3f).roundToPx() }
            return (((px + 63) / 64) * 64).coerceAtMost(768)
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(units),
            state = gridState,
            modifier = Modifier.fillMaxSize().dragSelect(
                state = dragState,
                keyAt = { pos ->
                    val x = pos.x - with(density) { GridSide.toPx() }
                    gridState.layoutInfo.visibleItemsInfo.firstOrNull { cell ->
                        x >= cell.offset.x && x < cell.offset.x + cell.size.width &&
                            pos.y >= cell.offset.y && pos.y < cell.offset.y + cell.size.height
                    }?.let { isSelectableKey(it.key) }
                },
                orderedKeys = { state.items.map { it.selectionKey() } },
                currentSelection = { state.selection },
                onSelectionChange = actions.onSetSelection,
            ),
            horizontalArrangement = Arrangement.spacedBy(GridGap),
            verticalArrangement = Arrangement.spacedBy(GridGap),
            contentPadding = PaddingValues(start = GridSide, end = GridSide, bottom = inset),
        ) {
            if (heading != null) item(key = "heading", span = { GridItemSpan(maxLineSpan) }) {
                // The page heading brings its own margins; undo the grid's.
                Box(Modifier.layout { measurable, constraints ->
                    val side = GridSide.roundToPx()
                    val placed = measurable.measure(constraints.copy(
                        minWidth = constraints.maxWidth + 2 * side, maxWidth = constraints.maxWidth + 2 * side,
                    ))
                    layout(constraints.maxWidth, placed.height) { placed.place(-side, 0) }
                }.padding(horizontal = if (state.location.prefix.isEmpty()) GridSide else 0.dp)) { heading() }
            }
            gridItems(state.uploads, key = { "u:" + it.id }, span = { GridItemSpan(maxLineSpan) }) { task ->
                UploadRow(task, onPauseResume = { actions.onPauseResume(task) })
            }
            sections.forEach { section ->
                val folders = section.items.firstOrNull() is FileItem.Folder
                if (state.sort.field == SortField.Modified && !folders) item(key = section.key, span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        section.title, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 14.dp, bottom = 4.dp),
                    )
                }
                val sizes = if (folders) emptyList()
                else if (largeText) List(section.items.size) { CellSize.Half }
                else if (wide) List(section.items.size) { CellSize.Square }
                else gridRhythm(section.items)
                gridItemsIndexed(
                    section.items, key = { _, item -> item.selectionKey() },
                    span = { i, _ -> GridItemSpan(if (folders) GRID_UNITS / 2 else sizes[i].span) },
                ) { i, item ->
                    val key = item.selectionKey()
                    val selected = key in state.selection
                    val plain = isPlainInVault(item, state.vault)
                    val click = {
                        if (!dragState.suppressClicks) {
                            if (state.selectionMode) actions.onToggleSelection(key)
                            else when (item) {
                                is FileItem.Folder -> actions.onNavigate(item.location)
                                is FileItem.File -> if (isPreviewable(item)) actions.onOpenPreview(item) else actions.onOpenDetail(item)
                            }
                        }
                    }
                    when (item) {
                        is FileItem.Folder -> {
                            val vaultRoot = item.location in state.vaultRoots
                            FolderCard(
                                item, i, rememberPeek(item, peeks, state.showThumbnails), selected, state.selectionMode, click,
                                // Every second folder hangs a little lower, like tabs in a drawer.
                                Modifier.fillMaxWidth().padding(top = if (i % 2 == 1) 22.dp else 0.dp),
                                vaultRoot = vaultRoot, unlocked = item.location in state.unlockedRoots, plain = plain,
                            ) {
                                FolderMore(
                                    item, item.location in state.favoriteLocations, { actions.onToggleFavorite(item.location) }, actions = actions,
                                    vaultMenu = !state.pickingShare && state.vault == null, ink = folderTint(item, vaultRoot).subInk,
                                )
                            }
                        }
                        is FileItem.File -> {
                            val size = sizes[i]
                            val width = span(size.span)
                            val height = when (size) {
                                CellSize.Square -> width
                                CellSize.Half -> width * .9f
                                CellSize.Large, CellSize.Tall -> span(CellSize.Large.span) * .92f
                            }
                            FileCell(
                                item, size, thumbnails, pixels(maxOf(width, height)), selected, state.selectionMode, plain, click,
                                onMore = { actions.onOpenDetail(item) }, Modifier.fillMaxWidth().height(height),
                                turn = turns[photoKey(item)] ?: 0f,
                            )
                        }
                    }
                }
            }
            if (state.loadingMore || state.hasMore) {
                item(key = "footer", span = { GridItemSpan(maxLineSpan) }) { LoadingFooter(state.loadingMore, actions.onLoadMore) }
            }
        }
    }
}

@Composable
internal fun PrefetchOnScroll(snapshot: () -> Pair<Int?, Int>, enabled: Boolean, onNearEnd: () -> Unit) {
    if (!enabled) return
    LaunchedEffect(enabled) {
        snapshotFlow(snapshot).collect { (last, total) ->
            if (last != null && total > 0 && last >= total - 12) onNearEnd()
        }
    }
}

@Composable
internal fun LoadingFooter(loading: Boolean, onLoadMore: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
        if (loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        else TextButton(onClick = onLoadMore) { Text("加载更多") }
    }
}

internal fun isPreviewable(file: FileItem.File): Boolean = when (file.kind) {
    app.yunxia.core.data.FileKind.Image, app.yunxia.core.data.FileKind.Video, app.yunxia.core.data.FileKind.Audio,
    app.yunxia.core.data.FileKind.Spreadsheet, app.yunxia.core.data.FileKind.Pdf, app.yunxia.core.data.FileKind.Text -> true
    else -> false
}

// ---------- Bars ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionTopBar(state: BrowserUiState, actions: BrowserActions) {
    val allSelected = state.items.isNotEmpty() && state.selection.containsAll(state.items.map { it.selectionKey() })
    TopAppBar(
        title = {
            Column {
                Text("已选 ${state.selection.size} 项", style = MaterialTheme.typography.titleMedium)
                Text("共 ${formatBytes(state.selectedBytes)}", style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
            }
        },
        navigationIcon = { IconButton(onClick = actions.onClearSelection) { Icon(YunxiaIcons.Close, "退出多选") } },
        actions = {
            IconButton(onClick = actions.onToggleSelectAll) {
                Icon(YunxiaIcons.SelectAll, if (allSelected) "取消全选" else "全选")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchTopBar(state: BrowserUiState, actions: BrowserActions) {
    Box(Modifier.windowInsetsPaddingTop().padding(horizontal = 8.dp, vertical = 8.dp)) {
        PillSearchField(
            value = state.query,
            onValueChange = actions.onQuery,
            placeholder = "搜索文件或路径",
            autoFocus = false,
            onSubmit = actions.onSubmitSearch,
            onClose = actions.onBack,
            trailing = {
                IconButton(onClick = actions.onManageHistory) {
                    Icon(YunxiaIcons.Settings, "管理本机记录", Modifier.size(21.dp))
                }
            },
        )
    }
}

@Composable
private fun Modifier.windowInsetsPaddingTop(): Modifier =
    this.windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))

/** All files or favourites, and how the files are shown. */
@Composable
private fun HomeBar(state: BrowserUiState, actions: BrowserActions, shortcuts: Boolean, onTab: (Boolean) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            GalleryTab(if (state.filter == TypeFilter.All) "全部文件" else state.filter.label, !shortcuts) {
                if (!shortcuts && state.filter != TypeFilter.All) actions.onSetFilter(TypeFilter.All)
                onTab(false)
            }
            GalleryTab("常用", shortcuts) { onTab(true) }
        }
        if (!shortcuts) {
            SortButton(state, actions, ink)
            ViewButton(state, actions, ink)
        }
    }
}

@Composable
internal fun SortButton(state: BrowserUiState, actions: BrowserActions, ink: Color) {
    var sortMenu by remember { mutableStateOf(false) }
    Box {
        val dir = if (state.sort.ascending) "升序" else "降序"
        IconButton(onClick = { sortMenu = true }) {
            Icon(YunxiaIcons.Sort, "筛选与排序：${sortFieldLabel(state.sort.field)}，$dir", tint = ink)
        }
        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
            TypeFilter.entries.forEach { type ->
                DropdownMenuItem(
                    text = { Text(if (type == TypeFilter.All) "全部文件" else type.label) },
                    trailingIcon = { if (state.filter == type) Icon(YunxiaIcons.Check, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = { sortMenu = false; actions.onSetFilter(type) },
                )
            }
            HorizontalDivider()
            SortField.entries.forEach { field ->
                val on = state.sort.field == field
                DropdownMenuItem(
                    text = { Text(sortFieldLabel(field)) },
                    leadingIcon = { if (on) Icon(YunxiaIcons.Check, null, tint = MaterialTheme.colorScheme.primary) else Box(Modifier.size(24.dp)) },
                    trailingIcon = if (on) {
                        { Text(dir, style = MaterialTheme.typography.labelMedium, color = YunxiaTheme.colors.mutedText) }
                    } else null,
                    onClick = {
                        sortMenu = false
                        actions.onSetSort(if (on) state.sort.copy(ascending = !state.sort.ascending) else defaultOrder(field))
                    },
                )
            }
        }
    }
}

@Composable
internal fun ViewButton(state: BrowserUiState, actions: BrowserActions, ink: Color) {
    val grid = state.viewMode == ViewMode.Grid
    IconButton(onClick = { actions.onSetViewMode(if (grid) ViewMode.List else ViewMode.Grid) }) {
        Icon(if (grid) YunxiaIcons.List else YunxiaIcons.Grid, if (grid) "切换为列表" else "切换为网格", tint = ink)
    }
}

@Composable
private fun SelectionActionBar(state: BrowserUiState, actions: BrowserActions) {
    var more by remember { mutableStateOf(false) }
    val selected = remember(state.items, state.selection) { selectedItems(state.items, state.selection) }
    val hasFile = selected.any { it is FileItem.File }
    val onlyFiles = selected.isNotEmpty() && selected.all { it is FileItem.File }
    val singleFolder = selected.singleOrNull() as? FileItem.Folder
    val links = linkAvailability(selected)
    val blocked = linkBlockedReason(links, mixed = selected.any { !it.isEncrypted() })
    Surface(
        color = YunxiaTheme.colors.card, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), shadowElevation = 14.dp,
    ) {
      Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
        if (blocked != null) Text(
            blocked, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
        )
        Row(Modifier.height(64.dp).fillMaxWidth()) {
            BarAction(YunxiaIcons.Download, "下载", enabled = hasFile, onClick = actions.onDownloadSelection, modifier = Modifier.weight(1f))
            BarAction(YunxiaIcons.Link, if (LocalDensity.current.fontScale > 1.18f) "链接" else "复制链接", enabled = links == LinkAvailability.Available, onClick = actions.onCopyLinksSelection, modifier = Modifier.weight(1f))
            BarAction(YunxiaIcons.FolderMove, "移动到", enabled = !state.busy, onClick = { actions.onPickSelection(true) }, modifier = Modifier.weight(1f))
            BarAction(YunxiaIcons.Trash, "删除", enabled = true, tint = MaterialTheme.colorScheme.error, onClick = actions.onDeleteSelection, modifier = Modifier.weight(1f))
            Box(Modifier.weight(1f)) {
                BarAction(YunxiaIcons.More, "更多", enabled = true, onClick = { more = true }, modifier = Modifier.fillMaxWidth())
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    DropdownMenuItem(
                        text = { Text("复制到") },
                        leadingIcon = { Icon(YunxiaIcons.Copy, null) },
                        enabled = onlyFiles,
                        onClick = { more = false; actions.onPickSelection(false) },
                    )
                    (selected.singleOrNull() as? FileItem.File)?.let { file ->
                        DropdownMenuItem(
                            text = { Text("属性") },
                            leadingIcon = { Icon(YunxiaIcons.Info, null) },
                            onClick = { more = false; actions.onClearSelection(); actions.onOpenDetail(file) },
                        )
                    }
                    selected.singleOrNull()?.let { item ->
                        DropdownMenuItem(
                            text = { Text("重命名") },
                            leadingIcon = { Icon(YunxiaIcons.Edit, null) },
                            onClick = { more = false; actions.onShowRename(item) },
                        )
                    }
                    if (singleFolder != null) {
                        val fav = singleFolder.location in state.favoriteLocations
                        DropdownMenuItem(
                            text = { Text(if (fav) "取消常用" else "收藏此文件夹") },
                            leadingIcon = { Icon(YunxiaIcons.Star, null) },
                            onClick = { more = false; actions.onToggleFavorite(singleFolder.location) },
                        )
                        if (canConvertToVault(singleFolder, state.searchActive || state.vault != null, state.pickingShare)) {
                            actions.onMakeVault?.let { make ->
                                DropdownMenuItem(
                                    text = { Text("设为加密保险箱") },
                                    leadingIcon = { Icon(YunxiaIcons.Lock, null) },
                                    onClick = { more = false; make(singleFolder) },
                                )
                            }
                            actions.onOpenExistingVault?.let { open ->
                                DropdownMenuItem(
                                    text = { Text("作为加密文件夹打开") },
                                    leadingIcon = { Icon(YunxiaIcons.Lock, null) },
                                    onClick = { more = false; open(singleFolder) },
                                )
                            }
                        }
                    }
                }
            }
        }
      }
    }
}

/** 「已加密 · 已解锁」 strip with a 锁定 action, shown on top of an unlocked vault's contents. */
@Composable
private fun VaultStripBar(strip: VaultStrip, actions: BrowserActions) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(YunxiaIcons.Lock, null, Modifier.padding(start = 8.dp).size(16.dp), tint = YunxiaTheme.colors.mutedText)
        Text(strip.title, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText, modifier = Modifier.weight(1f))
        TextButton(onClick = { actions.onLockVault(strip.vaultId) }) { Text(strip.actionLabel) }
    }
}

@Composable
private fun BarAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val color = if (enabled) tint else tint.copy(alpha = 0.38f)
    Column(
        modifier.height(64.dp).clickable(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
    }
}
