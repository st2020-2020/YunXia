package app.yunxia.feature.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.yunxia.core.data.Account
import app.yunxia.core.data.AccountRepository
import app.yunxia.core.data.AppException
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupFailure
import app.yunxia.core.data.BackupLayout
import app.yunxia.core.data.BackupRepository
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.BucketRepository
import app.yunxia.core.data.Location
import app.yunxia.core.data.MediaAlbum
import app.yunxia.core.oss.StorageClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun Account.label(): String = name.ifBlank { accessKeyIdMasked }

/** What 「同时备份已有的 N 张」 would upload; shown while the user chooses the backup scope. */
internal sealed interface ScopeEstimate {
    data object Loading : ScopeEstimate
    data class Ready(val count: Int, val bytes: Long) : ScopeEstimate
    data object Failed : ScopeEstimate
}

internal data class BackupUiState(
    val config: BackupConfig = BackupConfig(),
    val status: BackupStatus = BackupStatus(),
    val accounts: List<Account> = emptyList(),
    /** Display name of the target account; null when none is chosen or it no longer exists. */
    val accountName: String? = null,
    /** An account was chosen earlier but has been removed since. */
    val accountMissing: Boolean = false,
    val albums: List<MediaAlbum> = emptyList(),
    val failures: List<BackupFailure> = emptyList(),
)

internal fun backupUiState(
    config: BackupConfig,
    status: BackupStatus,
    accounts: List<Account>,
    albums: List<MediaAlbum>,
    failures: List<BackupFailure>,
): BackupUiState {
    val account = config.accountId?.let { id -> accounts.firstOrNull { it.id == id } }
    return BackupUiState(
        config = config, status = status, accounts = accounts, accountName = account?.label(),
        accountMissing = config.accountId != null && account == null, albums = albums, failures = failures,
    )
}

/** Every change is written straight to the backup config; the data layer reschedules the work. */
internal class BackupViewModel(
    private val backup: BackupRepository,
    private val accountRepo: AccountRepository,
    private val buckets: BucketRepository,
) : ViewModel() {

    private val albums = MutableStateFlow<List<MediaAlbum>>(emptyList())

    val state: StateFlow<BackupUiState> = combine(
        backup.config, backup.status, accountRepo.accounts, albums, backup.failures,
    ) { config, status, accounts, albumList, failures ->
        backupUiState(config, status, accounts, albumList, failures)
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000),
        backupUiState(backup.config.value, backup.status.value, accountRepo.accounts.value, emptyList(), emptyList()),
    )

    private val _estimate = MutableStateFlow<ScopeEstimate>(ScopeEstimate.Loading)
    val estimate: StateFlow<ScopeEstimate> = _estimate
    private var estimateGeneration = 0

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    /** Re-reads the album list; empty without the media permission. */
    fun loadAlbums() {
        viewModelScope.launch {
            run { albums.value = sortAlbums(backup.albums()) }
        }
    }

    fun refreshPermissions() = backup.refreshPermissions()

    /** Turns backup off. Turning it on goes through [enable] after the guided steps. */
    fun disable() = edit { it.copy(enabled = false) }

    /** [onlyAfterMillis] null also backs up what is already on the phone. */
    fun enable(onlyAfterMillis: Long?) = edit { it.copy(enabled = true, onlyAfterMillis = onlyAfterMillis) }

    fun setTarget(accountId: String, location: Location) = edit { it.copy(accountId = accountId, location = location) }
    fun setAlbums(ids: Set<String>) = edit { it.copy(albumIds = ids) }
    fun setIncludeVideos(on: Boolean) = edit { it.copy(includeVideos = on) }
    fun setLayout(layout: BackupLayout) = edit { it.copy(layout = layout) }
    fun setStorageClass(storageClass: StorageClass) = edit { it.copy(storageClass = storageClass) }
    fun setWifiOnly(on: Boolean) = edit { it.copy(wifiOnly = on) }
    fun setChargingOnly(on: Boolean) = edit { it.copy(chargingOnly = on) }

    fun backupNow() = backup.backupNow()
    fun pause() = launch { backup.pause() }
    fun resume() = launch { backup.resume() }
    fun retryFailed() = launch { backup.retryFailed() }

    /** Counts what is on the phone and not yet backed up, for 「同时备份已有的 N 张」. */
    fun loadEstimate(config: BackupConfig) {
        val generation = ++estimateGeneration
        _estimate.value = ScopeEstimate.Loading
        viewModelScope.launch {
            val result = try {
                val e = backup.estimate(config.copy(onlyAfterMillis = null))
                ScopeEstimate.Ready(e.count, e.bytes)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ScopeEstimate.Failed
            }
            if (generation == estimateGeneration) _estimate.value = result
        }
    }

    /**
     * Where the folder picker starts when nothing is chosen yet: the current account, its first space and
     * [folder]. Null when the spaces cannot be listed; the picker then starts from the account list.
     */
    suspend fun defaultTarget(folder: String): Pair<String, Location>? {
        val account = accountRepo.current.value ?: accountRepo.accounts.value.firstOrNull() ?: return null
        return try {
            buckets.spacesForUpload(account.id).firstOrNull()?.let { account.id to Location(it.ref, folder) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun edit(transform: (BackupConfig) -> BackupConfig) = launch { backup.updateConfig(transform) }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { run(block) }
    }

    private suspend fun run(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _messages.trySend((e as? AppException)?.error?.title ?: "操作没有成功，请重试")
        }
    }
}
