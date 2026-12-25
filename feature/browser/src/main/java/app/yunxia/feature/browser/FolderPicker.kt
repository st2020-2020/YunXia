package app.yunxia.feature.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.AppException
import app.yunxia.core.data.BucketRepository
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.UiError
import app.yunxia.core.data.Vault
import app.yunxia.core.data.VaultRepository
import app.yunxia.core.designsystem.component.Breadcrumbs
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.RegionHeader
import app.yunxia.core.designsystem.component.SkeletonRow
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.feature.vault.VaultUnlockPanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PickerUiState(
    /** Null shows the bucket list. */
    val location: Location? = null,
    val buckets: List<BucketSummary> = emptyList(),
    val bucketsLoading: Boolean = false,
    val folders: List<FileItem.Folder> = emptyList(),
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: UiError? = null,
    val newFolderOpen: Boolean = false,
    val message: String? = null,
    /** Non-null when [location] is inside a locked vault: nothing can be listed or picked until it is unlocked. */
    val lockedVault: Vault? = null,
    val vaultRoots: Set<Location> = emptySet(),
)

class FolderPickerViewModel(
    initial: Location?,
    private val objects: ObjectRepository,
    private val bucketRepo: BucketRepository,
    private val uploadAccountId: String? = null,
    vaults: VaultRepository? = null,
) : ViewModel() {

    private data class Local(
        val location: Location?,
        val spaces: List<BucketSummary> = emptyList(),
        val folders: List<FileItem.Folder> = emptyList(),
        val token: String? = null,
        val loading: Boolean = false,
        val loadingMore: Boolean = false,
        val error: UiError? = null,
        val newFolderOpen: Boolean = false,
        val message: String? = null,
        val lockedVault: Vault? = null,
        val vaultRoots: Set<Location> = emptySet(),
    )

    private val local = MutableStateFlow(Local(initial))
    private var generation = 0

    val uiState: StateFlow<PickerUiState> = combine(
        local, bucketRepo.buckets, bucketRepo.loading, bucketRepo.error,
    ) { l, b, bl, bucketError ->
        PickerUiState(
            location = l.location,
            buckets = if (uploadAccountId == null) b else l.spaces,
            bucketsLoading = if (uploadAccountId == null) bl && b.isEmpty() else l.loading,
            folders = l.folders, hasMore = l.token != null, loading = l.loading, loadingMore = l.loadingMore,
            error = if (l.location == null && uploadAccountId == null && b.isEmpty()) bucketError ?: l.error else l.error,
            newFolderOpen = l.newFolderOpen, message = l.message,
            lockedVault = l.lockedVault, vaultRoots = l.vaultRoots,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PickerUiState(location = initial))

    init {
        if (vaults != null) viewModelScope.launch {
            vaults.vaults.collect { list ->
                val here = local.value.location
                val vault = here?.let { vaultContaining(list, it) }
                val wasLocked = local.value.lockedVault != null
                local.update {
                    it.copy(vaultRoots = list.map { v -> v.root }.toSet(),
                        lockedVault = vault?.takeIf { v -> !v.unlocked } ?: it.lockedVault.takeIf { vault == null })
                }
                // Unlocked from the panel: list the folder now.
                if (here != null && wasLocked && vault?.unlocked == true) load(here)
            }
        }
        if (initial != null) load(initial)
        else if (uploadAccountId != null || (bucketRepo.buckets.value.isEmpty() && !bucketRepo.loading.value)) loadSpaces()
    }

    fun open(location: Location?) {
        generation++
        local.update { it.copy(location = location, folders = emptyList(), token = null, error = null,
            loading = false, loadingMore = false) }
        if (location != null) load(location) else if (uploadAccountId != null) loadSpaces()
    }

    private fun loadSpaces() {
        val accountId = uploadAccountId
        val gen = ++generation
        viewModelScope.launch {
            local.update { it.copy(loading = true, error = null) }
            try {
                val spaces = if (accountId == null) {
                    bucketRepo.refresh()
                    bucketRepo.buckets.value
                } else bucketRepo.spacesForUpload(accountId)
                if (gen == generation) local.update { it.copy(spaces = spaces, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) local.update { it.copy(loading = false, error = e.toUi()) }
            }
        }
    }

    private suspend fun pageAt(loc: Location, token: String? = null) =
        if (uploadAccountId == null) objects.listPage(loc, token) else objects.uploadPage(uploadAccountId, loc, token)

    fun up() {
        val loc = local.value.location ?: return
        open(loc.parent)
    }

    fun retry() { local.value.location?.let { load(it) } ?: loadSpaces() }

    private fun load(location: Location) {
        val gen = ++generation
        viewModelScope.launch {
            local.update { it.copy(loading = true, error = null, folders = emptyList(), token = null, lockedVault = null) }
            try {
                var page = pageAt(location)
                var folders = page.items.filterIsInstance<FileItem.Folder>()
                // A page can hold only files; keep fetching a little so the picker is not misleadingly empty.
                var guard = 0
                while (folders.isEmpty() && page.nextToken != null && guard++ < 5) {
                    page = pageAt(location, page.nextToken)
                    folders = page.items.filterIsInstance<FileItem.Folder>()
                }
                if (gen == generation) local.update {
                    it.copy(folders = folders, token = page.nextToken, loading = false, lockedVault = page.lockedVault)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) local.update { it.copy(loading = false, error = e.toUi()) }
            }
        }
    }

    fun loadMore() {
        val s = local.value
        val loc = s.location ?: return
        val token = s.token ?: return
        if (s.loadingMore || s.loading) return
        val gen = generation
        viewModelScope.launch {
            local.update { it.copy(loadingMore = true) }
            try {
                val page = pageAt(loc, token)
                if (gen == generation) {
                    local.update { current ->
                        val rows = (current.folders + page.items.filterIsInstance<FileItem.Folder>()).distinctBy { it.location }
                        current.copy(folders = rows, token = page.nextToken?.takeUnless { it == token }, loadingMore = false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) local.update { it.copy(loadingMore = false, message = userMessage(e.toUi())) }
            }
        }
    }

    fun showNewFolder(open: Boolean) = local.update { it.copy(newFolderOpen = open) }
    fun messageShown() = local.update { it.copy(message = null) }

    fun createFolder(name: String) {
        val loc = local.value.location ?: return
        local.update { it.copy(newFolderOpen = false) }
        viewModelScope.launch {
            try {
                val created = objects.createFolder(loc, name.trim())
                open(created)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                local.update { it.copy(message = userMessage(e.toUi())) }
            }
        }
    }

    private fun Throwable.toUi(): UiError = (this as? AppException)?.error ?: UiError(
        kind = app.yunxia.core.data.ErrorKind.Unknown, title = "操作失败", message = message ?: "请重试", retryable = true,
    )
}

@Composable
internal fun FolderPickerRoute(
    title: String,
    initial: Location?,
    onPick: (Location) -> Unit,
    onDismiss: () -> Unit,
    searchOnly: Boolean = false,
    uploadAccountId: String? = null,
) {
    val graph = LocalDataGraph.current
    val vm: FolderPickerViewModel = viewModel(viewModelStoreOwner = rememberViewModelStoreOwner()) {
        FolderPickerViewModel(initial, graph.objects, graph.buckets, uploadAccountId, graph.vaults)
    }
    val state by vm.uiState.collectAsStateWithLifecycle()
    FolderPickerContent(
        title = title, state = state, searchOnly = searchOnly, readOnly = uploadAccountId != null,
        onOpen = vm::open, onUp = {
            if (searchOnly && state.location?.parent == null) onDismiss() else vm.up()
        }, onRetry = vm::retry, onLoadMore = vm::loadMore,
        onNewFolder = { vm.showNewFolder(true) }, onNewFolderDismiss = { vm.showNewFolder(false) },
        onCreateFolder = vm::createFolder, onMessageShown = vm::messageShown,
        onPick = onPick, onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderPickerContent(
    title: String,
    state: PickerUiState,
    onOpen: (Location?) -> Unit = {},
    onUp: () -> Unit = {},
    onRetry: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onNewFolder: () -> Unit = {},
    onNewFolderDismiss: () -> Unit = {},
    onCreateFolder: (String) -> Unit = {},
    onMessageShown: () -> Unit = {},
    onPick: (Location) -> Unit = {},
    onDismiss: () -> Unit = {},
    searchOnly: Boolean = false,
    readOnly: Boolean = false,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            val snackbar = remember { SnackbarHostState() }
            LaunchedEffect(state.message) {
                state.message?.let { snackbar.showSnackbar(it); onMessageShown() }
            }
            val loc = state.location
            val wideText = LocalDensity.current.fontScale > 1.2f || LocalWindowInfo.current.containerDpSize.width < 360.dp
            val short = LocalWindowInfo.current.containerDpSize.height < 500.dp
            Scaffold(
                containerColor = MaterialTheme.colorScheme.surface,
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    TopAppBar(
                        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        navigationIcon = {
                            if (loc != null && (!searchOnly || loc.parent != null)) IconButton(onClick = onUp) { Icon(YunxiaIcons.Back, "上一级") }
                            else IconButton(onClick = onDismiss) { Icon(YunxiaIcons.Close, "关闭") }
                        },
                        actions = {
                            if (loc != null && (!searchOnly || loc.parent != null)) IconButton(onClick = onDismiss) { Icon(YunxiaIcons.Close, "关闭") }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                    )
                },
                bottomBar = {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = if (short) 2.dp else 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!short) Text(
                                if (searchOnly) "保留当前搜索词，从所选目录开始匹配。" else loc?.ossPath ?: "先选择一个空间",
                                style = YunxiaTheme.mono, color = YunxiaTheme.colors.mutedText,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (!searchOnly && !readOnly) {
                                    if (wideText) IconButton(onClick = onNewFolder, enabled = loc != null) {
                                        Icon(YunxiaIcons.FolderPlus, "新建文件夹")
                                    } else OutlinedButton(onClick = onNewFolder, enabled = loc != null) {
                                        Icon(YunxiaIcons.FolderPlus, null, Modifier.size(18.dp))
                                        Text("新建文件夹", Modifier.padding(start = 8.dp))
                                    }
                                }
                                Button(onClick = { loc?.let(onPick) }, enabled = loc != null && state.lockedVault == null && (!(searchOnly || readOnly) || state.error == null),
                                    modifier = Modifier.weight(1f)) {
                                    Text(if (searchOnly) "在此目录搜索" else "选择此文件夹")
                                }
                            }
                        }
                    }
                },
            ) { padding ->
                Column(Modifier.padding(padding).fillMaxSize()) {
                    if (loc != null) {
                        val crumbs = loc.crumbs
                        Breadcrumbs(
                            items = crumbs.mapIndexed { i, l -> if (i == 0) l.bucket.name else l.displayName },
                            onClick = { onOpen(crumbs[it]) },
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    PickerList(state, onOpen, onRetry, onLoadMore, onNewFolder, searchOnly, readOnly)
                }
            }
            if (state.newFolderOpen) {
                NameDialog(
                    title = "新建文件夹", initial = "", confirmText = "新建", label = "文件夹名称",
                    selectBaseName = false, current = null,
                    onConfirm = onCreateFolder, onDismiss = onNewFolderDismiss,
                )
            }
        }
    }
}

@Composable
private fun PickerList(
    state: PickerUiState,
    onOpen: (Location?) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onNewFolder: () -> Unit,
    searchOnly: Boolean,
    readOnly: Boolean,
) {
    val loc = state.location
    val listState: LazyListState = rememberLazyListState()
    if (loc == null) {
        if (state.bucketsLoading) { SkeletonRow(count = 5); return }
        if (state.error != null) {
            ErrorPanel(state.error.title, state.error.message, primaryAction = YxAction("重试", onRetry))
            return
        }
        if (state.buckets.isEmpty()) {
            EmptyState(YunxiaIcons.Bucket, "没有可选的 Bucket", "当前账号下没有 Bucket，请先在「存储」页添加或检查权限。")
            return
        }
        val groups = remember(state.buckets) { groupBuckets(state.buckets, BucketSort.Name) }
        LazyColumn(Modifier.fillMaxSize(), state = listState) {
            groups.forEach { g ->
                item(key = "r-" + g.region) { RegionHeader(g.title) }
                items(g.buckets, key = { it.ref.region + "/" + it.ref.name }) { b ->
                    BucketRow(b, onClick = { onOpen(Location(b.ref)) })
                }
            }
        }
        return
    }
    PrefetchOnScroll(
        snapshot = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index to listState.layoutInfo.totalItemsCount },
        enabled = state.hasMore,
        onNearEnd = onLoadMore,
    )
    when {
        state.loading -> SkeletonRow(count = 5)
        // Unlocking reloads through the view model's vault observer; after 「忘记」 leave the vault's folder.
        state.lockedVault != null -> LockedVaultNotice(state.lockedVault, readOnly) { onOpen(state.location?.parent) }
        state.error != null -> ErrorPanel(
            title = state.error.title, message = state.error.message, code = state.error.code,
            requestId = state.error.requestId, icon = YunxiaIcons.Warning,
            primaryAction = YxAction("重试") { onRetry() },
        )
        state.folders.isEmpty() && state.hasMore -> LoadingFooter(state.loadingMore, onLoadMore)
        state.folders.isEmpty() -> EmptyState(
            YunxiaIcons.Folder, "这里还没有子文件夹",
            if (searchOnly) "可直接在此目录搜索，或返回上一级。" else if (readOnly) "可选择此文件夹，或返回上一级。" else "可以直接选择此文件夹，或者新建一个。",
            modifier = Modifier.verticalScroll(rememberScrollState()),
            action = if (searchOnly || readOnly) null else YxAction("新建文件夹") { onNewFolder() },
        )
        else -> LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
            items(state.folders, key = { it.location.prefix }) { f ->
                FolderRow(f, selected = false, selectionMode = false, onClick = { onOpen(f.location) },
                    vaultRoot = f.location in state.vaultRoots)
            }
            if (state.hasMore || state.loadingMore) item(key = "footer") { LoadingFooter(state.loadingMore, onLoadMore) }
        }
    }
}

/** Compact 「已锁定」 state: unlock right here, or (another account's upload target) a hint. */
@Composable
private fun LockedVaultNotice(vault: Vault, readOnly: Boolean, onForgotten: () -> Unit) {
    // The unlock panel scrolls by itself and must not sit in a second scroll container.
    val scroll = if (readOnly) Modifier.verticalScroll(rememberScrollState()) else Modifier
    Column(Modifier.fillMaxSize().then(scroll), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        Row(
            Modifier.padding(top = 24.dp, bottom = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(YunxiaIcons.Lock, null, Modifier.size(18.dp), tint = YunxiaTheme.colors.mutedText)
            Text("已锁定", style = MaterialTheme.typography.titleMedium)
        }
        if (readOnly) {
            Text(
                "「${vault.root.displayName}」是加密保险箱，需要先在云匣中切换到对应账号并解锁，才能选择里面的位置。",
                style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        } else {
            VaultUnlockPanel(vault, onUnlocked = {}, onForgotten = onForgotten)
        }
    }
}
