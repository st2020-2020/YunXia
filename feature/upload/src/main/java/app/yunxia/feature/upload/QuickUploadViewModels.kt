package app.yunxia.feature.upload

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.yunxia.core.data.Account
import app.yunxia.core.data.AccountRepository
import app.yunxia.core.data.AppException
import app.yunxia.core.data.BucketRepository
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.Location
import app.yunxia.core.data.NamingRule
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.SettingsRepository
import app.yunxia.core.data.UiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class QuickUploadUiState(
    val settings: QuickUploadSettings = QuickUploadSettings(),
    /** Display name of the target account; null when none is chosen or it no longer exists. */
    val accountName: String? = null,
    /** An account was chosen earlier but has been removed since. */
    val accountMissing: Boolean = false,
    val accounts: List<Account> = emptyList(),
)

internal fun Account.label(): String = name.ifBlank { accessKeyIdMasked }

/** Persists the quick-upload options; every change is written straight to settings. */
class QuickUploadViewModel(
    private val settings: SettingsRepository,
    accounts: AccountRepository,
) : ViewModel() {

    val state: StateFlow<QuickUploadUiState> = combine(settings.settings, accounts.accounts) { all, list ->
        quickUploadState(all.quickUpload, list)
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000),
        quickUploadState(settings.settings.value.quickUpload, accounts.accounts.value),
    )

    fun setTarget(accountId: String, location: Location) = edit { it.copy(accountId = accountId, location = location) }
    fun setNaming(rule: NamingRule) = edit { it.copy(naming = rule) }
    /** Null stands for 「不复制」. */
    fun setLinkFormat(format: LinkFormat?) = edit { it.copy(linkFormat = format) }
    fun setCompress(enabled: Boolean) = edit { it.copy(compressImages = enabled) }

    private fun edit(transform: (QuickUploadSettings) -> QuickUploadSettings) {
        viewModelScope.launch { settings.update { it.copy(quickUpload = transform(it.quickUpload)) } }
    }
}

internal fun quickUploadState(q: QuickUploadSettings, accounts: List<Account>): QuickUploadUiState {
    val account = q.accountId?.let { id -> accounts.firstOrNull { it.id == id } }
    return QuickUploadUiState(
        settings = q, accountName = account?.label(), accountMissing = q.accountId != null && account == null,
        accounts = accounts,
    )
}

// ---------- Target picker: account -> space -> folder ----------

data class TargetPickerState(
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
class TargetPickerViewModel(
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
