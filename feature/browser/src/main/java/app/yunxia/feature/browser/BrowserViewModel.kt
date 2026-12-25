package app.yunxia.feature.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.yunxia.core.data.AppException
import app.yunxia.core.data.BucketRepository
import app.yunxia.core.data.DeleteEstimate
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Favorite
import app.yunxia.core.data.FileDetails
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.SettingsRepository
import app.yunxia.core.data.ShareRequest
import app.yunxia.core.data.SortOrder
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferRepository
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.TransferTask
import app.yunxia.core.data.UiError
import app.yunxia.core.data.Vault
import app.yunxia.core.data.VaultRepository
import app.yunxia.core.data.VisitHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DetailState(
    val file: FileItem.File,
    val details: FileDetails? = null,
    val loading: Boolean = true,
    val error: UiError? = null,
)

sealed interface BrowserDialog {
    data object NewFolder : BrowserDialog
    data class Rename(val file: FileItem) : BrowserDialog
    data class Delete(
        val items: List<FileItem>,
        val estimate: DeleteEstimate? = null,
        val error: UiError? = null,
        val deleting: Boolean = false,
    ) : BrowserDialog
    data class DownloadConfirm(val files: List<FileItem.File>, val bytes: Long) : BrowserDialog
    data class PickTarget(val move: Boolean, val items: List<FileItem>) : BrowserDialog
}

sealed interface BrowserEffect {
    data class Message(val text: String, val viewTransfers: Boolean = false) : BrowserEffect
    data class CopyText(val text: String, val message: String) : BrowserEffect
}

data class BrowserUiState(
    val location: Location,
    /** Filtered and sorted rows (search results while searching). */
    val items: List<FileItem> = emptyList(),
    val loadedCount: Int = 0,
    val hasMore: Boolean = false,
    val initialLoading: Boolean = true,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val loadingAll: Boolean = false,
    val error: UiError? = null,
    val filter: TypeFilter = TypeFilter.All,
    val sort: SortOrder = SortOrder(),
    val viewMode: ViewMode = ViewMode.List,
    val gridColumns: Int = 3,
    val showThumbnails: Boolean = true,
    val searchActive: Boolean = false,
    val searchLocation: Location = location,
    val searchExample: String? = null,
    val history: VisitHistory? = null,
    val pickingShare: Boolean = false,
    val shortcuts: List<Favorite> = emptyList(),
    val missingFolder: Boolean = false,
    val query: String = "",
    val searching: Boolean = false,
    val selection: Set<String> = emptySet(),
    val selectedBytes: Long = 0,
    val uploads: List<TransferTask> = emptyList(),
    val detail: DetailState? = null,
    val dialog: BrowserDialog? = null,
    val isFavorite: Boolean = false,
    val favoriteLocations: Set<Location> = emptySet(),
    val favoriteFiles: Set<String> = emptySet(),
    val busy: Boolean = false,
    /** The vault containing [location] (null outside vaults and while searching), with its live lock state. */
    val vault: Vault? = null,
    /** Non-null while [location] is inside a locked vault: show the unlock panel instead of the list. */
    val lockedVault: Vault? = null,
    /** Objects in an unlocked vault whose names could not be decrypted. */
    val undecryptableCount: Int = 0,
    /** Roots of known vaults, to tell a vault root from a folder inside one. */
    val vaultRoots: Set<Location> = emptySet(),
    val unlockedRoots: Set<Location> = emptySet(),
) {
    val selectionMode: Boolean get() = selection.isNotEmpty()
}

class BrowserViewModel(
    val location: Location,
    private val objects: ObjectRepository,
    private val transfers: TransferRepository,
    private val settings: SettingsRepository,
    private val buckets: BucketRepository,
    private val clock: () -> Long = System::currentTimeMillis,
    private val searchMode: Boolean = false,
    initialQuery: String = "",
    initialFilter: TypeFilter = TypeFilter.All,
    initialViewMode: ViewMode = lastViewMode,
    initialPrefix: String = location.prefix,
    private val vaults: VaultRepository? = null,
) : ViewModel() {

    private data class Core(
        val raw: List<FileItem> = emptyList(),
        val nextToken: String? = null,
        val initialLoading: Boolean = true,
        val refreshing: Boolean = false,
        val syncing: Boolean = false,
        val loadingMore: Boolean = false,
        val loadingAll: Boolean = false,
        val error: UiError? = null,
        val filter: TypeFilter = TypeFilter.All,
        val viewMode: ViewMode = lastViewMode,
        val searchActive: Boolean = false,
        val searchLocation: Location,
        val missingFolder: Boolean = false,
        val query: String = "",
        val searching: Boolean = false,
        val searchRaw: List<FileItem> = emptyList(),
        val searchToken: String? = null,
        val selection: Set<String> = emptySet(),
        val detail: DetailState? = null,
        val dialog: BrowserDialog? = null,
        val busy: Boolean = false,
        val lockedVault: Vault? = null,
        val undecryptableCount: Int = 0,
    )

    private val core = MutableStateFlow(
        Core(
            searchActive = searchMode,
            searchLocation = location.copy(prefix = initialPrefix),
            query = initialQuery,
            filter = initialFilter,
            viewMode = if (searchMode) ViewMode.List else initialViewMode,
            initialLoading = !searchMode,
        ),
    )
    private val uploadTasks = MutableStateFlow<List<TransferTask>>(emptyList())
    private val effectChannel = Channel<BrowserEffect>(Channel.BUFFERED)
    val effects = effectChannel.receiveAsFlow()

    private var refreshJob: Job? = null
    private var moreJob: Job? = null
    private var requestGeneration = 0
    private var searchJob: Job? = null
    private var allJob: Job? = null

    private val vaultList: StateFlow<List<Vault>> = vaults?.vaults ?: MutableStateFlow(emptyList())

    val uiState: StateFlow<BrowserUiState> = combine(
        core, settings.settings, uploadTasks, buckets.favorites, vaultList,
    ) { c, s, uploads, favorites, vaultsNow ->
        val vault = if (searchMode) null else vaultContaining(vaultsNow, location)
        // The live lock state wins over the last listing: a lock must hide decrypted rows at once.
        val locked = if (searchMode) null else vault?.takeIf { !it.unlocked } ?: c.lockedVault.takeIf { vault == null }
        val source = if (locked != null) emptyList() else if (c.searchActive) c.searchRaw else c.raw
        val items = arrangeItems(source, c.filter, s.sortOrder)
        BrowserUiState(
            location = location,
            items = items,
            loadedCount = source.size,
            hasMore = if (c.searchActive) c.searchToken != null else !c.syncing && c.nextToken != null,
            initialLoading = c.initialLoading,
            refreshing = c.refreshing,
            loadingMore = c.loadingMore,
            loadingAll = c.loadingAll,
            error = c.error,
            filter = c.filter,
            sort = s.sortOrder,
            viewMode = c.viewMode,
            gridColumns = s.gridColumns.coerceIn(2, 5),
            showThumbnails = s.showThumbnails,
            searchActive = c.searchActive,
            searchLocation = c.searchLocation,
            searchExample = if (searchMode && c.searchLocation == location) pathExample(c.raw) else null,
            shortcuts = if (searchMode) favorites else emptyList(),
            missingFolder = c.missingFolder,
            query = c.query,
            searching = c.searching,
            selection = if (locked != null) emptySet() else c.selection,
            selectedBytes = selectedBytes(source, c.selection),
            uploads = if (searchMode) emptyList() else uploads,
            detail = if (locked != null) null else c.detail,
            dialog = if (locked != null) null else c.dialog,
            isFavorite = favorites.any { it.fileKey == null && it.location == location },
            favoriteLocations = favorites.filter { it.fileKey == null }.map { it.location }.toSet(),
            favoriteFiles = favorites.filter { it.location.bucket == location.bucket }.mapNotNull { it.fileKey }.toSet(),
            busy = c.busy,
            vault = vault,
            lockedVault = locked,
            undecryptableCount = if (locked != null) 0 else c.undecryptableCount,
            vaultRoots = vaultsNow.map { it.root }.toSet(),
            unlockedRoots = vaultsNow.filter { it.unlocked }.map { it.root }.toSet(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BrowserUiState(
        location, searchActive = searchMode, searchLocation = core.value.searchLocation,
        query = initialQuery, initialLoading = !searchMode,
        filter = initialFilter, viewMode = core.value.viewMode,
    ))

    init {
        if (searchMode && initialQuery.isNotEmpty()) setQuery(initialQuery)
        observeVaults()
        viewModelScope.launch {
            val insideLockedVault = !searchMode && vaultContaining(vaultList.value, location)?.unlocked == false
            val cached = if (insideLockedVault) null
                else try { objects.cachedPage(location) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (!searchMode && requestGeneration != 0) return@launch
            if (cached != null) {
                core.update { it.copy(raw = cached.items, nextToken = cached.nextToken, initialLoading = false) }
            }
            if (!searchMode) refresh(silent = cached != null)
        }
        viewModelScope.launch {
            var previous: Set<Pair<String, Long?>>? = null
            transfers.tasks.collect { all ->
                uploadTasks.value = all.filter { it.isUploadHere() && it.status.isActive() }
                // Room may coalesce a short task's queued and completed states. Observe new results
                // directly, including partially completed moves that changed the target directory.
                val results = all.asSequence().filter { task ->
                    task.bucket == location.bucket && task.direction != TransferDirection.Download &&
                        (task.status == TransferStatus.Completed || task.status == TransferStatus.Failed) &&
                        (task.key.startsWith(location.prefix) || task.sourceKeys.any { it.startsWith(location.prefix) })
                }.map { it.id to it.finishedAtMillis }.toSet()
                previous?.let { seen -> if (results.any { it !in seen }) refresh(silent = true) }
                previous = results
            }
        }
    }

    /**
     * Drops everything decrypted (rows, selection, detail, dialogs, search results) as soon as the vault that
     * holds this screen's content locks, and reloads when it unlocks again.
     */
    private fun observeVaults() {
        val repo = vaults ?: return
        // The vault this screen was last seen in. A forgotten vault leaves the list before its lock event arrives,
        // so the event is matched against this rather than against "any vault that is gone" (which would wipe and
        // reload every ordinary folder on the back stack, losing its rows when offline).
        var seenVaultId: String? = null
        viewModelScope.launch {
            var wasLocked = false
            repo.vaults.map { vaultContaining(it, location) }.distinctUntilChanged().collect { v ->
                if (v != null) seenVaultId = v.id
                if (searchMode) return@collect
                val locked = v != null && !v.unlocked
                if (locked) dropDecrypted(v)
                else if (wasLocked && v != null) refresh()
                wasLocked = locked
            }
        }
        viewModelScope.launch {
            repo.lockEvents.collect { id ->
                if (searchMode) {
                    // Results may hold names from the vault that just locked; run the search again.
                    if (core.value.query.isNotBlank()) search(core.value.query, core.value.searchLocation, immediate = true)
                } else if (vaultContaining(vaultList.value, location)?.id == id || seenVaultId == id ||
                    core.value.lockedVault?.id == id
                ) {
                    dropDecrypted(vaultContaining(vaultList.value, location))
                    refresh(silent = true)
                }
            }
        }
    }

    private fun dropDecrypted(vault: Vault?) {
        requestGeneration++
        refreshJob?.cancel()
        moreJob?.cancel()
        allJob?.cancel()
        core.update {
            it.copy(raw = emptyList(), nextToken = null, selection = emptySet(), detail = null, dialog = null,
                lockedVault = vault, undecryptableCount = 0, initialLoading = false, refreshing = false, syncing = false,
                loadingMore = false, loadingAll = false, error = null, missingFolder = false, busy = false)
        }
    }

    private fun TransferTask.isUploadHere(): Boolean =
        direction == TransferDirection.Upload && bucket == location.bucket &&
            key.startsWith(location.prefix) && !key.removePrefix(location.prefix).contains('/')

    private fun TransferStatus.isActive() = when (this) {
        TransferStatus.Queued, TransferStatus.Running, TransferStatus.Paused, TransferStatus.WaitingForWifi, TransferStatus.WaitingForNetwork -> true
        else -> false
    }

    // ---------- Loading ----------

    fun refresh(silent: Boolean = false) {
        if (searchMode) {
            search(core.value.query, core.value.searchLocation, immediate = true)
            return
        }
        val generation = ++requestGeneration
        refreshJob?.cancel()
        moreJob?.cancel()
        allJob?.cancel()
        refreshJob = viewModelScope.launch {
            core.update { it.copy(syncing = true, refreshing = !silent && !it.initialLoading,
                loadingMore = false, loadingAll = false, initialLoading = it.initialLoading && it.raw.isEmpty()) }
            try {
                val page = objects.listPage(location)
                if (generation != requestGeneration) return@launch
                val lockedPage = page.lockedVault
                core.update { it.copy(raw = page.items, nextToken = page.nextToken, error = null,
                    initialLoading = false, refreshing = false, syncing = false,
                    lockedVault = lockedPage, undecryptableCount = page.undecryptableCount,
                    missingFolder = lockedPage == null && location.prefix.isNotEmpty() && !page.hasFolderMarker &&
                        page.items.isEmpty() && page.nextToken == null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != requestGeneration) return@launch
                val err = e.toUiError()
                core.update { it.copy(error = err.takeIf { _ -> it.raw.isEmpty() }, initialLoading = false,
                    syncing = false, refreshing = false, missingFolder = err.kind == ErrorKind.NotFound) }
                if (core.value.raw.isNotEmpty()) message(userMessage(err))
            }
        }
    }

    fun loadMore() {
        val c = core.value
        if (moreJob?.isActive == true || c.initialLoading || c.syncing) return
        val token = (if (c.searchActive) c.searchToken else c.nextToken) ?: return
        val generation = requestGeneration
        moreJob = viewModelScope.launch {
            core.update { it.copy(loadingMore = true) }
            try {
                val page = if (c.searchActive) objects.search(c.searchLocation, searchPrefix(c.query), token)
                    else objects.listPage(location, token)
                if (generation != requestGeneration) return@launch
                val next = page.nextToken?.takeUnless { it == token }
                core.update { current ->
                    val old = if (c.searchActive) current.searchRaw else current.raw
                    val merged = (old + page.items).distinctBy { it.selectionKey() }
                    if (c.searchActive) current.copy(searchRaw = merged, searchToken = next, loadingMore = false)
                    else current.copy(raw = merged, nextToken = next, loadingMore = false,
                        undecryptableCount = current.undecryptableCount + page.undecryptableCount)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != requestGeneration) return@launch
                core.update { it.copy(loadingMore = false) }
                message(userMessage(e.toUiError()))
            }
        }
    }

    /** 加载全部: keeps paging until the listing ends. */
    fun loadAll() {
        if (allJob?.isActive == true) return
        allJob = viewModelScope.launch {
            core.update { it.copy(loadingAll = true) }
            try {
                fun token(c: Core) = if (c.searchActive) c.searchToken else c.nextToken
                var guard = 0
                while (guard++ < 10_000) {
                    val before = token(core.value) ?: break
                    moreJob?.join()
                    loadMore()
                    moreJob?.join()
                    if (token(core.value) == before) break
                }
            } finally {
                core.update { it.copy(loadingAll = false) }
            }
        }
    }

    // ---------- View options ----------

    fun setFilter(filter: TypeFilter) = core.update { it.copy(filter = filter) }

    fun setViewMode(mode: ViewMode) {
        lastViewMode = mode
        core.update { it.copy(viewMode = mode) }
    }

    fun setSort(order: SortOrder) {
        viewModelScope.launch { settings.update { it.copy(sortOrder = order) } }
    }

    // ---------- Search ----------

    fun setQuery(query: String) = search(query.take(160), core.value.searchLocation)

    fun setSearchLocation(target: Location) {
        if (target.bucket != location.bucket) return
        search(core.value.query, target, immediate = true)
    }

    private fun search(query: String, target: Location, immediate: Boolean = false) {
        val prefix = searchPrefix(query)
        val generation = ++requestGeneration
        searchJob?.cancel()
        moreJob?.cancel()
        allJob?.cancel()
        core.update {
            it.copy(query = query, searchLocation = target, searching = prefix.isNotBlank(),
                searchRaw = emptyList(), searchToken = null, loadingMore = false, loadingAll = false,
                selection = emptySet(), error = null)
        }
        if (prefix.isBlank()) return
        searchJob = viewModelScope.launch {
            if (!immediate) delay(300)
            try {
                val page = objects.search(target, prefix)
                if (generation == requestGeneration) core.update {
                    it.copy(searchRaw = page.items, searchToken = page.nextToken, searching = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == requestGeneration) core.update { it.copy(searching = false, error = e.toUiError()) }
            }
        }
    }

    // ---------- Selection ----------

    fun enterSelection(key: String) = core.update { it.copy(selection = setOf(key)) }

    fun toggleSelection(key: String) = core.update {
        it.copy(selection = if (key in it.selection) it.selection - key else it.selection + key)
    }

    fun setSelection(keys: Set<String>) = core.update { it.copy(selection = keys) }

    fun clearSelection() = core.update { it.copy(selection = emptySet()) }

    fun toggleSelectAll() {
        val visible = uiState.value.items.map { it.selectionKey() }.toSet()
        core.update { it.copy(selection = if (it.selection.containsAll(visible)) emptySet() else visible) }
    }

    private fun currentSelected(): List<FileItem> {
        val c = core.value
        val source = if (c.searchActive) c.searchRaw else c.raw
        return selectedItems(source, c.selection)
    }

    // ---------- Detail ----------

    fun openDetail(file: FileItem.File) {
        core.update { it.copy(detail = DetailState(file)) }
        loadDetails(file)
    }

    fun retryDetail() {
        val d = core.value.detail ?: return
        core.update { it.copy(detail = d.copy(loading = true, error = null)) }
        loadDetails(d.file)
    }

    private fun loadDetails(file: FileItem.File) {
        viewModelScope.launch {
            try {
                val details = objects.details(file.bucket, file.key)
                core.update { c ->
                    if (c.detail?.file == file) c.copy(detail = c.detail.copy(details = details, loading = false)) else c
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                core.update { c ->
                    if (c.detail?.file == file) c.copy(detail = c.detail.copy(loading = false, error = e.toUiError())) else c
                }
            }
        }
    }

    fun closeDetail() = core.update { it.copy(detail = null) }

    // ---------- Dialog entry points ----------

    fun dismissDialog() = core.update { it.copy(dialog = null) }

    fun showNewFolder() = core.update { it.copy(dialog = BrowserDialog.NewFolder) }

    fun showRename(file: FileItem) = core.update { it.copy(detail = null, dialog = BrowserDialog.Rename(file)) }

    fun showPicker(move: Boolean, items: List<FileItem>) =
        core.update { it.copy(detail = null, dialog = BrowserDialog.PickTarget(move, items)) }

    fun showPickerForSelection(move: Boolean) = showPicker(move, currentSelected())

    fun requestDeleteSelection() = requestDelete(currentSelected())

    fun requestDelete(items: List<FileItem>) {
        if (items.isEmpty()) return
        core.update { it.copy(detail = null, dialog = BrowserDialog.Delete(items)) }
        viewModelScope.launch {
            val keys = items.filterIsInstance<FileItem.File>().map { it.key }
            val prefixes = items.filterIsInstance<FileItem.Folder>().map { it.location.prefix }
            try {
                val estimate = objects.estimateDelete(location.bucket, keys, prefixes)
                core.update { c ->
                    val d = c.dialog as? BrowserDialog.Delete
                    if (d?.items == items) c.copy(dialog = d.copy(estimate = estimate)) else c
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                core.update { c ->
                    val d = c.dialog as? BrowserDialog.Delete
                    if (d?.items == items) c.copy(dialog = d.copy(error = e.toUiError())) else c
                }
            }
        }
    }

    // ---------- Actions ----------

    fun createFolder(name: String) {
        core.update { it.copy(dialog = null) }
        viewModelScope.launch {
            try {
                objects.createFolder(location, name.trim())
                message("已新建文件夹「${name.trim()}」")
                refresh(silent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(userMessage(e.toUiError()))
            }
        }
    }

    fun rename(file: FileItem, newName: String) {
        core.update { it.copy(dialog = null) }
        viewModelScope.launch {
            try {
                val result = when (file) {
                    is FileItem.File -> objects.rename(file.bucket, file.key, newName.trim())
                    is FileItem.Folder -> objects.rename(file.location.bucket, file.location.prefix, newName.trim())
                }
                clearSelection()
                if (result.taskId != null) {
                    message("已加入重命名队列，可在「传输」中查看进度", viewTransfers = true)
                } else {
                    message("已重命名为「${newName.trim()}」")
                    refresh(silent = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(userMessage(e.toUiError()))
            }
        }
    }

    fun confirmDelete() {
        val d = core.value.dialog as? BrowserDialog.Delete ?: return
        val estimate = d.estimate ?: return
        core.update { it.copy(dialog = d.copy(deleting = true)) }
        viewModelScope.launch {
            val keys = d.items.filterIsInstance<FileItem.File>().map { it.key }
            val prefixes = d.items.filterIsInstance<FileItem.Folder>().map { it.location.prefix }
            try {
                val taskId = objects.delete(location.bucket, keys, prefixes)
                core.update { it.copy(dialog = null, selection = emptySet()) }
                if (taskId != null) message("删除已转入后台，可在「传输」中查看进度", viewTransfers = true)
                else message("已删除 ${estimate.objectCount} 个对象")
                refresh(silent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                core.update { it.copy(dialog = null) }
                message(userMessage(e.toUiError()))
            }
        }
    }

    /** Downloads files from the selection; folders cannot be downloaded and are skipped with a note. */
    fun downloadSelection() {
        val items = currentSelected()
        val files = items.filterIsInstance<FileItem.File>()
        val skipped = items.size - files.size
        download(files, skipped)
    }

    fun download(files: List<FileItem.File>, skippedFolders: Int = 0) {
        if (files.isEmpty()) {
            message("文件夹暂不支持下载，请进入文件夹后选择文件")
            return
        }
        val bytes = files.sumOf { it.size }
        if (transfers.shouldConfirmDownload(bytes)) {
            core.update { it.copy(detail = null, dialog = BrowserDialog.DownloadConfirm(files, bytes)) }
        } else {
            enqueueDownloads(files, skippedFolders, wifiOnly = false)
        }
    }

    fun confirmDownload(wifiOnly: Boolean) {
        val d = core.value.dialog as? BrowserDialog.DownloadConfirm ?: return
        core.update { it.copy(dialog = null) }
        enqueueDownloads(d.files, 0, wifiOnly)
    }

    private fun enqueueDownloads(files: List<FileItem.File>, skippedFolders: Int, wifiOnly: Boolean) {
        core.update { it.copy(detail = null, selection = emptySet()) }
        viewModelScope.launch {
            try {
                if (wifiOnly) settings.update { it.copy(bigDownloadWifiOnly = true) }
                files.forEach { transfers.enqueueDownload(it) }
                val extra = if (skippedFolders > 0) "，已跳过 $skippedFolders 个文件夹" else ""
                message("已加入下载$extra", viewTransfers = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(userMessage(e.toUiError()))
            }
        }
    }

    /** Copies default-format share links of the selected files (newline separated). */
    fun copySelectionLinks() = copyLinks(currentSelected().filterIsInstance<FileItem.File>(), clearSelection = true)

    fun copyLinks(files: List<FileItem.File>, clearSelection: Boolean = false) {
        if (files.isEmpty()) {
            message("请选择文件，文件夹没有链接")
            return
        }
        if (files.any { it.encrypted }) {
            message(linkBlockedReason(LinkAvailability.Encrypted, mixed = files.any { !it.encrypted }) ?: "加密文件不能复制链接")
            return
        }
        viewModelScope.launch {
            core.update { it.copy(busy = true) }
            try {
                val s = settings.settings.value
                val expiry = initialExpiry(s.defaultShareExpiry.seconds, objects.maxShareExpirySeconds())
                val request = ShareRequest(expiry, s.defaultLinkFormat, s.customDomain)
                val links = files.map { objects.shareLink(it.bucket, it.key, request).formatted }
                if (clearSelection) core.update { it.copy(selection = emptySet()) }
                val msg = if (files.size == 1) "链接已复制" else "已复制 ${files.size} 个链接"
                effectChannel.send(BrowserEffect.CopyText(links.joinToString("\n"), msg))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(userMessage(e.toUiError()))
            } finally {
                core.update { it.copy(busy = false) }
            }
        }
    }

    fun copyPath(file: FileItem.File) {
        viewModelScope.launch {
            effectChannel.send(BrowserEffect.CopyText("oss://${file.bucket.name}/${file.key}", "路径已复制"))
        }
    }

    fun onTargetPicked(target: Location) {
        val d = core.value.dialog as? BrowserDialog.PickTarget ?: return
        core.update { it.copy(dialog = null) }
        val files = d.items.filterIsInstance<FileItem.File>()
        val folders = d.items.filterIsInstance<FileItem.Folder>()
        if (target.bucket != location.bucket) {
            message("暂不支持跨 Bucket 操作，请选择当前 Bucket 内的文件夹")
            return
        }
        if (folders.any { isMoveIntoSelf(it.location.prefix, target, location) }) {
            message("不能把文件夹移动到它自己里面")
            return
        }
        if (vaults != null && crossesVaultBoundary(vaultList.value, d.items.firstOrNull()?.parentLocation() ?: location, target)) {
            message(CROSS_VAULT_MESSAGE)
            return
        }
        if (d.items.any { it.parentLocation() == target }) {
            message("所选项目已在此目录中，请选择其他目录")
            return
        }
        viewModelScope.launch {
            core.update { it.copy(busy = true) }
            try {
                val keys = files.map { it.key }
                val taskId = if (d.move) {
                    objects.move(location.bucket, keys, folders.map { it.location.prefix }, target)
                } else {
                    // Folder prefixes (ending in "/") are copied recursively by the repository.
                    objects.copy(location.bucket, keys + folders.map { it.location.prefix }, target)
                }
                core.update { it.copy(selection = emptySet()) }
                val verb = if (d.move) "移动" else "复制"
                if (taskId != null) message("已加入${verb}队列，可在「传输」中查看进度", viewTransfers = true)
                else message("已${verb} ${d.items.size} 项到「${target.displayName}」")
                refresh(silent = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(userMessage(e.toUiError()))
            } finally {
                core.update { it.copy(busy = false) }
            }
        }
    }

    fun toggleFileFavorite(key: String) {
        viewModelScope.launch {
            try {
                val add = key !in uiState.value.favoriteFiles
                buckets.setFileFavorite(location.bucket, key, add)
                message(if (add) "已加入常用" else "已移出常用")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(userMessage(e.toUiError()))
            }
        }
    }

    fun toggleFavorite(target: Location = location) {
        viewModelScope.launch {
            try {
                if (buckets.favorites.value.any { it.fileKey == null && it.location == target }) {
                    buckets.removeFavorite(target)
                    message("已取消常用")
                } else {
                    buckets.addFavorite(target)
                    message("已收藏「${target.displayName}」到常用位置")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(userMessage(e.toUiError()))
            }
        }
    }

    fun pauseOrResume(task: TransferTask) {
        viewModelScope.launch {
            try {
                if (task.status == TransferStatus.Paused) transfers.resume(task.id) else transfers.pause(task.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(userMessage(e.toUiError()))
            }
        }
    }

    // ---------- Helpers ----------

    private fun message(text: String, viewTransfers: Boolean = false) {
        effectChannel.trySend(BrowserEffect.Message(text, viewTransfers))
    }

    private fun Throwable.toUiError(): UiError = (this as? AppException)?.error ?: UiError(
        kind = ErrorKind.Unknown,
        title = "操作失败",
        message = this.message ?: "发生了未知错误，请重试",
        retryable = true,
    )

    companion object {
        /** List/grid choice is remembered across folders for the life of the process. */
        @Volatile
        var lastViewMode: ViewMode = ViewMode.Grid

    }
}
