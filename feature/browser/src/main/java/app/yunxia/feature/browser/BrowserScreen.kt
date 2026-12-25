package app.yunxia.feature.browser

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.designsystem.component.rememberCopier
import app.yunxia.core.oss.BucketRef
import coil3.SingletonImageLoader
import kotlinx.coroutines.launch

/**
 * Optional hook the host app can provide so snackbars like 「已加入下载」 can offer 查看 (opens the
 * transfers tab). When it is null the action is simply not shown.
 */
val LocalOpenTransfers = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun BrowserRoute(
    location: Location,
    onNavigate: (Location) -> Unit,
    onBack: () -> Unit,
    onOpenPreview: (bucket: BucketRef, key: String) -> Unit,
    onShareLink: (bucket: BucketRef, key: String) -> Unit,
    onUpload: (Location) -> Unit,
    onSearch: (Location) -> Unit,
    home: StorageHome? = null,
    searchMode: Boolean = false,
    pickingShare: Boolean = false,
    onManageHistory: () -> Unit = {},
    onCreateVault: ((parent: Location, existingFolder: Location?) -> Unit)? = null,
    onOpenExistingVault: ((folder: Location) -> Unit)? = null,
) {
    val graph = LocalDataGraph.current
    val account = remember { graph.accounts.current.value } ?: return
    val accountId = account.id
    var savedQuery by rememberSaveable { mutableStateOf("") }
    var savedPrefix by rememberSaveable { mutableStateOf(location.prefix) }
    var savedFilter by rememberSaveable { mutableStateOf(TypeFilter.All) }
    var savedView by rememberSaveable { mutableStateOf(BrowserViewModel.lastViewMode) }
    var choosingScope by rememberSaveable { mutableStateOf(false) }
    var clearingSearch by rememberSaveable { mutableStateOf(false) }
    val vm: BrowserViewModel = viewModel(key = "browser:$accountId:$searchMode:" + location.bucket.region + ":" + location.ossPath) {
        BrowserViewModel(location, graph.objects, graph.transfers, graph.settings, graph.buckets,
            searchMode = searchMode, initialQuery = savedQuery, initialFilter = savedFilter,
            initialViewMode = savedView, initialPrefix = savedPrefix, vaults = graph.vaults)
    }
    val state by vm.uiState.collectAsStateWithLifecycle()
    val history = if (searchMode) {
        remember(accountId) { graph.history.observe(accountId) }.collectAsStateWithLifecycle().value
    } else null

    if (!searchMode && home == null && !state.initialLoading && state.error == null && !state.missingFolder) {
        LifecycleResumeEffect(accountId, location) {
            graph.history.openDirectory(accountId, location)
            onPauseOrDispose {}
        }
    }
    fun saveSearch() {
        if (searchMode && searchPrefix(savedQuery).isNotBlank() &&
            graph.vaults.vaultOf(vm.uiState.value.searchLocation) == null) {
            // Searches inside a vault are plaintext names; the history has no location, so skip them all.
            graph.history.rememberQuery(accountId, savedQuery)
        }
    }

    val snackbar = remember { SnackbarHostState() }
    val copy = rememberCopier("yunxia")
    val openTransfers = LocalOpenTransfers.current
    val context = LocalContext.current
    val thumbnails = remember(graph.objects, accountId) {
        ThumbnailSource(
            url = { f, px -> graph.objects.thumbnailUrl(f, px) },
            cacheKey = { f, px -> "$accountId/" + graph.objects.thumbnailCacheKey(f, px) },
        )
    }
    val peeks = remember(thumbnails) { FolderPeeks.shared(context, graph.objects, accountId, thumbnails) }

    LaunchedEffect(vm) {
        vm.effects.collect { effect ->
            snackbar.currentSnackbarData?.dismiss()
            when (effect) {
                is BrowserEffect.Message -> launch {
                    val result = snackbar.showSnackbar(
                        message = effect.text,
                        actionLabel = if (effect.viewTransfers && openTransfers != null) "查看" else null,
                        duration = if (effect.text.length > 24) SnackbarDuration.Long else SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) openTransfers?.invoke()
                }
                is BrowserEffect.CopyText -> {
                    copy(effect.text)
                    launch { snackbar.showSnackbar(effect.message, duration = SnackbarDuration.Short) }
                }
            }
        }
    }

    // Decoded vault thumbnails must not outlive the lock in the in-memory image cache.
    LaunchedEffect(graph) {
        graph.vaults.lockEvents.collect {
            try { SingletonImageLoader.get(context).memoryCache?.clear() } catch (_: Exception) { }
        }
    }

    val actions = remember(vm, location, onCreateVault, onOpenExistingVault) {
        BrowserActions(
            onBack = onBack,
            onNavigate = {
                saveSearch()
                if (searchMode || it != location) onNavigate(it)
            },
            onOpenPreview = {
                saveSearch()
                if (pickingShare) onShareLink(it.bucket, it.key) else onOpenPreview(it.bucket, it.key)
            },
            onShareLink = { onShareLink(it.bucket, it.key) },
            onUpload = { onUpload(location) },
            onRefresh = { vm.refresh() },
            onLoadMore = vm::loadMore,
            onLoadAll = vm::loadAll,
            onSetFilter = { savedFilter = it; vm.setFilter(it) },
            onSetSort = vm::setSort,
            onSetViewMode = { savedView = it; vm.setViewMode(it) },
            onSearch = { onSearch(location) },
            onQuery = { savedQuery = it.take(160); vm.setQuery(savedQuery) },
            onSubmitSearch = { saveSearch() },
            onManageHistory = onManageHistory,
            onChooseScope = { choosingScope = true },
            onClearHistory = { clearingSearch = true },
            onOpenRecent = { parent, key ->
                saveSearch()
                if (pickingShare) onShareLink(parent.bucket, key) else onOpenPreview(parent.bucket, key)
            },
            onToggleSelection = vm::toggleSelection,
            onSetSelection = vm::setSelection,
            onClearSelection = vm::clearSelection,
            onToggleSelectAll = vm::toggleSelectAll,
            onOpenDetail = {
                saveSearch()
                if (pickingShare) onShareLink(it.bucket, it.key) else vm.openDetail(it)
            },
            onCloseDetail = vm::closeDetail,
            onRetryDetail = vm::retryDetail,
            onShowNewFolder = vm::showNewFolder,
            onCreateFolder = vm::createFolder,
            onShowRename = vm::showRename,
            onRename = vm::rename,
            onDeleteSelection = vm::requestDeleteSelection,
            onDelete = vm::requestDelete,
            onConfirmDelete = vm::confirmDelete,
            onDownloadSelection = vm::downloadSelection,
            onDownload = { vm.download(listOf(it)) },
            onConfirmDownload = vm::confirmDownload,
            onCopyLinksSelection = vm::copySelectionLinks,
            onCopyLink = { vm.copyLinks(listOf(it)) },
            onCopyPath = vm::copyPath,
            onPick = vm::showPicker,
            onPickSelection = vm::showPickerForSelection,
            onTargetPicked = vm::onTargetPicked,
            onDismissDialog = vm::dismissDialog,
            onToggleFavorite = vm::toggleFavorite,
            onToggleFileFavorite = vm::toggleFileFavorite,
            onOpenFavoriteFile = { onOpenPreview(location.bucket, it) },
            onPauseResume = vm::pauseOrResume,
            onCreateVault = onCreateVault?.let { create -> { create(location, null) } },
            onMakeVault = onCreateVault?.let { create -> { folder -> create(folder.location.parent ?: Location(folder.location.bucket), folder.location) } },
            onOpenExistingVault = onOpenExistingVault?.let { open -> { folder -> open(folder.location) } },
            onLockVault = { graph.vaults.lock(it) },
            onOpenRamConsole = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, "https://ram.console.aliyun.com".toUri()))
                } catch (_: ActivityNotFoundException) {
                    // No browser installed; nothing else to do.
                }
            },
        )
    }

    val shown = if (pickingShare) state.copy(items = visibleWhenPickingShare(state.items)) else state
    BrowserContent(state = shown.copy(history = history, pickingShare = pickingShare),
        actions = actions, thumbnails = thumbnails, snackbarHostState = snackbar, home = home, peeks = peeks)
    if (choosingScope) {
        FolderPickerRoute(
            title = "更改搜索目录",
            initial = state.searchLocation,
            searchOnly = true,
            onPick = {
                choosingScope = false
                savedPrefix = it.prefix
                vm.setSearchLocation(it)
            },
            onDismiss = { choosingScope = false },
        )
    }
    if (clearingSearch) {
        AlertDialog(
            onDismissRequest = { clearingSearch = false },
            title = { Text("清空搜索历史？") },
            text = { Text("仅清空「${account.name.ifBlank { account.accessKeyIdMasked }}」在此设备上的搜索词。") },
            confirmButton = {
                TextButton(onClick = {
                    graph.history.clear(accountId, searchOnly = true)
                    clearingSearch = false
                }) { Text("确认清空") }
            },
            dismissButton = { TextButton(onClick = { clearingSearch = false }) { Text("取消") } },
        )
    }
}
