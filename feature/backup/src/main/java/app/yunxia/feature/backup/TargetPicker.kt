package app.yunxia.feature.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.Account
import app.yunxia.core.data.AppException
import app.yunxia.core.data.BucketRepository
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.UiError
import app.yunxia.core.designsystem.component.Breadcrumbs
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.SettingsRow
import app.yunxia.core.designsystem.component.SkeletonRow
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.format.regionDisplayName
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Account -> space -> folder picker. Feature modules must not depend on each other, so this mirrors the
// quick-upload picker of :feature:upload.

internal data class TargetPickerState(
    val accounts: List<Account> = emptyList(),
    /** Null shows the account list. */
    val accountId: String? = null,
    /** Null shows the spaces (buckets) of [accountId]. */
    val location: Location? = null,
    val spaces: List<BucketSummary> = emptyList(),
    val folders: List<FileItem.Folder> = emptyList(),
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: UiError? = null,
) {
    /** True when 「上一级」 stays inside the picker instead of closing it. */
    val canGoUp: Boolean get() = accountId != null && (location != null || accounts.size > 1)
}

/** Read-only directory picker for a target that may belong to a non-current account. */
internal class TargetPickerViewModel(
    accounts: List<Account>,
    initialAccountId: String?,
    initialLocation: Location?,
    private val buckets: BucketRepository,
    private val objects: ObjectRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(TargetPickerState(accounts = accounts))
    val state: StateFlow<TargetPickerState> = _state

    private var token: String? = null
    private var generation = 0

    init {
        val account = accounts.firstOrNull { it.id == initialAccountId } ?: accounts.singleOrNull()
        if (account != null) {
            val location = initialLocation.takeIf { account.id == initialAccountId }
            _state.update { it.copy(accountId = account.id, location = location) }
            if (location != null) loadFolders(account.id, location) else loadSpaces(account.id)
        }
    }

    fun chooseAccount(id: String) {
        _state.update { it.copy(accountId = id, location = null, spaces = emptyList(), folders = emptyList(), error = null) }
        loadSpaces(id)
    }

    fun open(location: Location) {
        val id = _state.value.accountId ?: return
        _state.update { it.copy(location = location, folders = emptyList(), hasMore = false, error = null) }
        loadFolders(id, location)
    }

    /** Folder -> parent folder -> space list -> account list. */
    fun up() {
        val s = _state.value
        val id = s.accountId ?: return
        val location = s.location
        when {
            location?.parent != null -> open(location.parent!!)
            location != null -> {
                generation++
                _state.update { it.copy(location = null, folders = emptyList(), hasMore = false, error = null, loading = false) }
                if (s.spaces.isEmpty()) loadSpaces(id)
            }
            s.accounts.size > 1 -> {
                generation++
                _state.update { it.copy(accountId = null, spaces = emptyList(), error = null, loading = false) }
            }
        }
    }

    fun retry() {
        val s = _state.value
        val id = s.accountId ?: return
        s.location?.let { loadFolders(id, it) } ?: loadSpaces(id)
    }

    fun loadMore() {
        val s = _state.value
        val id = s.accountId ?: return
        val location = s.location ?: return
        val next = token ?: return
        if (s.loading || s.loadingMore) return
        val gen = generation
        viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            try {
                val page = objects.uploadPage(id, location, next)
                if (gen == generation) {
                    token = page.nextToken?.takeUnless { it == next }
                    _state.update { cur ->
                        cur.copy(
                            folders = (cur.folders + page.items.filterIsInstance<FileItem.Folder>()).distinctBy { it.location },
                            hasMore = token != null, loadingMore = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) _state.update { it.copy(loadingMore = false, error = e.toUi()) }
            }
        }
    }

    private fun loadSpaces(accountId: String) {
        val gen = ++generation
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val spaces = buckets.spacesForUpload(accountId)
                if (gen == generation) _state.update { it.copy(spaces = spaces, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) _state.update { it.copy(loading = false, error = e.toUi()) }
            }
        }
    }

    private fun loadFolders(accountId: String, location: Location) {
        val gen = ++generation
        token = null
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                var page = objects.uploadPage(accountId, location, null)
                var folders = page.items.filterIsInstance<FileItem.Folder>()
                // A page can hold only files; keep fetching a little so the picker is not misleadingly empty.
                var guard = 0
                while (folders.isEmpty() && page.nextToken != null && guard++ < 5) {
                    page = objects.uploadPage(accountId, location, page.nextToken)
                    folders = page.items.filterIsInstance<FileItem.Folder>()
                }
                if (gen == generation) {
                    token = page.nextToken
                    _state.update { it.copy(folders = folders, hasMore = token != null, loading = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) _state.update { it.copy(loading = false, error = e.toUi()) }
            }
        }
    }

    private fun Throwable.toUi(): UiError = (this as? AppException)?.error ?: UiError(
        kind = ErrorKind.Unknown, title = "操作失败", message = message ?: "请重试", retryable = true,
    )
}

// ---------- Target picker dialog ----------

@Composable
internal fun TargetPickerDialog(
    accounts: List<app.yunxia.core.data.Account>,
    initialAccountId: String?,
    initialLocation: Location?,
    onPick: (accountId: String, Location) -> Unit,
    onDismiss: () -> Unit,
) {
    val graph = LocalDataGraph.current
    val vaults by graph.vaults.vaults.collectAsStateWithLifecycle()
    val active by graph.accounts.current.collectAsStateWithLifecycle()
    val vm: TargetPickerViewModel = viewModel(viewModelStoreOwner = rememberViewModelStoreOwner()) {
        TargetPickerViewModel(accounts, initialAccountId, initialLocation, graph.buckets, graph.objects)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    TargetPickerContent(
        state, vm::chooseAccount, vm::open, vm::up, vm::retry, vm::loadMore,
        onPick = { location -> state.accountId?.let { onPick(it, location) } },
        onDismiss = onDismiss,
        inVault = locationInVault(vaults, active?.id, state.accountId, state.location),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TargetPickerContent(
    state: TargetPickerState,
    onAccount: (String) -> Unit = {},
    onOpen: (Location) -> Unit = {},
    onUp: () -> Unit = {},
    onRetry: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onPick: (Location) -> Unit = {},
    onDismiss: () -> Unit = {},
    inVault: Boolean = false,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            val location = state.location
            Scaffold(
                containerColor = MaterialTheme.colorScheme.surface,
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                when {
                                    state.accountId == null -> "选择账号"
                                    location == null -> "选择空间"
                                    else -> "选择文件夹"
                                },
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        },
                        navigationIcon = {
                            if (state.canGoUp) IconButton(onClick = onUp) { Icon(YunxiaIcons.Back, "上一级") }
                            else IconButton(onClick = onDismiss) { Icon(YunxiaIcons.Close, "关闭") }
                        },
                        actions = { if (state.canGoUp) IconButton(onClick = onDismiss) { Icon(YunxiaIcons.Close, "关闭") } },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                    )
                },
                bottomBar = {
                    if (location != null) Surface(color = MaterialTheme.colorScheme.surface) {
                        Column(
                            Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                location.ossPath, style = YunxiaTheme.mono, color = YunxiaTheme.colors.mutedText,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (inVault) Text(
                                BACKUP_VAULT_REASON, color = YunxiaTheme.colors.mutedText,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(
                                onClick = { onPick(location) }, enabled = state.error == null && !inVault,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("选择此文件夹") }
                        }
                    }
                },
            ) { padding ->
                Column(Modifier.padding(padding).fillMaxSize()) {
                    if (location != null) {
                        val crumbs = location.crumbs
                        Breadcrumbs(
                            items = crumbs.mapIndexed { i, l -> if (i == 0) l.bucket.name else l.displayName },
                            onClick = { onOpen(crumbs[it]) },
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    TargetPickerList(state, onAccount, onOpen, onRetry, onLoadMore)
                }
            }
        }
    }
}

@Composable
private fun TargetPickerList(
    state: TargetPickerState,
    onAccount: (String) -> Unit,
    onOpen: (Location) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
) {
    val location = state.location
    when {
        state.accountId == null -> Column(Modifier.verticalScroll(rememberScrollState())) {
            state.accounts.forEach { SettingsRow(YunxiaIcons.Key, it.label(), { onAccount(it.id) }, subtitle = it.accessKeyIdMasked) }
        }
        state.loading -> SkeletonRow(count = 5)
        state.error != null -> ErrorPanel(
            title = state.error.title, message = state.error.message, code = state.error.code,
            requestId = state.error.requestId, icon = YunxiaIcons.Warning,
            primaryAction = YxAction("重试", onRetry),
        )
        location == null -> if (state.spaces.isEmpty()) {
            EmptyState(YunxiaIcons.Bucket, "没有可选的空间", "这个账号下没有 Bucket，请检查账号权限。")
        } else Column(Modifier.verticalScroll(rememberScrollState())) {
            state.spaces.forEach { space ->
                SettingsRow(
                    YunxiaIcons.Bucket, space.ref.name, { onOpen(Location(space.ref)) },
                    subtitle = regionDisplayName(space.ref.region),
                )
            }
        }
        state.folders.isEmpty() && !state.hasMore -> EmptyState(
            YunxiaIcons.Folder, "这里还没有子文件夹", "可以直接选择此文件夹，或返回上一级。",
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
        else -> Column(Modifier.verticalScroll(rememberScrollState())) {
            state.folders.forEach {
                if (it.encrypted) LockedFolderRow(it.name, BACKUP_VAULT_REASON)
                else SettingsRow(YunxiaIcons.Folder, it.name, { onOpen(it.location) })
            }
            if (state.hasMore) TextButton(
                onClick = onLoadMore, enabled = !state.loadingMore,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) { Text(if (state.loadingMore) "正在加载…" else "加载更多") }
        }
    }
}


/** A folder that cannot be chosen: dimmed, with the reason underneath. */
@Composable
private fun LockedFolderRow(name: String, reason: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 8.dp).alpha(.6f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(YunxiaIcons.Lock, null, tint = MaterialTheme.colorScheme.onSurface)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(reason, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
        }
    }
}
