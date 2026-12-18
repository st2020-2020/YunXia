package app.yunxia.feature.upload

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.yunxia.core.data.AccountRepository
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ConflictPolicy
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.Location
import app.yunxia.core.data.NamingRule
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.SettingsRepository
import app.yunxia.core.data.TransferRepository
import app.yunxia.core.data.UploadItem
import app.yunxia.core.data.UploadOptions
import app.yunxia.core.data.VaultRepository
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
import kotlinx.coroutines.launch

/** State of the 「新建文件夹」 dialog. */
data class NewFolderState(val name: String = "", val busy: Boolean = false, val error: String? = null)

data class UploadDestination(val accountId: String, val location: Location)

data class UploadUiState(
    val target: Location,
    /** All chosen files stay visible so a deselected item can be included again. */
    val incoming: List<UploadItem> = emptyList(),
    /** Every intake path goes through the same confirmation step. */
    val shareMode: Boolean = false,
    val options: UploadOptions = UploadOptions(),
    val submitting: Boolean = false,
    val newFolder: NewFolderState? = null,
    val excluded: Set<String> = emptySet(),
    val accountName: String = "",
    val switching: Boolean = false,
    val canSwitch: Boolean = false,
    val validDestination: Boolean = true,
    /** The target is inside an encrypted vault (0.7): files are encrypted on this device before upload. */
    val encryptedTarget: Boolean = false,
) {
    val selected: List<UploadItem> get() = incoming.filterNot { it.uri in excluded }
    val incomingBytes: Long get() = selected.sumOf { it.size.coerceAtLeast(0) }
}

/** One-shot results the sheet host turns into a Toast and callbacks. */
sealed interface UploadEvent {
    data class Started(val count: Int, val destination: UploadDestination) : UploadEvent
    data class FolderCreated(val location: Location) : UploadEvent
    data class Failed(val message: String) : UploadEvent
    data object Dismiss : UploadEvent
}

class UploadViewModel(
    private val objects: ObjectRepository,
    private val transfers: TransferRepository,
    private val settings: SettingsRepository,
    private val accounts: AccountRepository,
    target: UploadDestination,
    preselected: List<UploadItem>,
    private val vaults: VaultRepository? = null,
) : ViewModel() {

    private data class Selection(val items: List<UploadItem>, val excluded: Set<String> = emptySet())
    private val targetFlow = MutableStateFlow(target)
    private val incoming = MutableStateFlow(Selection(preselected.distinctBy { it.uri }))
    private val options = MutableStateFlow(settings.settings.value.uploadOptions)
    private val submitting = MutableStateFlow(false)
    private var submitted = false
    private val newFolder = MutableStateFlow<NewFolderState?>(null)
    private var sourceAccount = accounts.current.value?.id
    private val _encryptedTarget = MutableStateFlow(false)
    /** The (resolved) target encrypts uploads: inside a vault and not under a plain folder. */
    val encryptedTarget: StateFlow<Boolean> = _encryptedTarget

    /** Everything created inside a vault is encrypted, whatever the folder it lands in. */
    private fun resolve(destination: UploadDestination): Boolean =
        vaults != null && vaultFor(vaults.vaults.value, accounts.current.value?.id, destination) != null

    private fun refreshEncrypted(destination: UploadDestination) { _encryptedTarget.value = resolve(destination) }

    init { refreshEncrypted(target) }

    val uiState: StateFlow<UploadUiState> = combine(
        targetFlow, incoming, options, submitting, newFolder,
    ) { destination, files, options, busy, folder ->
        UploadUiState(destination.location, files.items, files.items.isNotEmpty(), options, busy, folder, files.excluded)
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000),
        UploadUiState(target.location, incoming.value.items, preselected.isNotEmpty(), options.value),
    )

    private val _events = Channel<UploadEvent>(Channel.BUFFERED)
    val events: Flow<UploadEvent> = _events.receiveAsFlow()

    fun setTarget(destination: UploadDestination) {
        if (!submitting.value) { targetFlow.value = destination; refreshEncrypted(destination) }
    }

    // ----- options (persisted to settings) -----

    private fun updateOptions(transform: (UploadOptions) -> UploadOptions) {
        if (submitting.value) return
        // The confirmation and submit action must agree even while a previous preference write is pending.
        val chosen = transform(options.value)
        options.value = chosen
        viewModelScope.launch {
            try {
                settings.update { it.copy(uploadOptions = chosen) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Persisting is best effort; the choice still applies to this upload through the options below.
            }
        }
    }

    fun setNaming(rule: NamingRule) = updateOptions { it.copy(naming = rule) }
    fun setConflict(policy: ConflictPolicy) = updateOptions { it.copy(conflict = policy) }
    fun setStorageClass(storageClass: StorageClass) = updateOptions { it.copy(storageClass = storageClass) }
    fun setCompressImages(on: Boolean) = updateOptions { it.copy(compressImages = on) }
    fun setCopyLinkFormat(format: LinkFormat?) = updateOptions { it.copy(copyLinkFormat = format) }

    // ----- incoming files -----

    fun select(items: List<UploadItem>) {
        if (items.isNotEmpty() && !submitting.value) incoming.value = Selection(items.distinctBy { it.uri })
    }

    fun toggleIncoming(uri: String) {
        if (submitting.value) return
        val files = incoming.value
        val excluded = files.excluded
        incoming.value = files.copy(excluded = if (uri in excluded) excluded - uri else excluded + uri)
    }

    /** Take a snapshot of the reviewed destination, files and options before any suspend point. */
    fun submit(reviewed: UploadDestination) {
        if (submitted || submitting.value || reviewed != targetFlow.value) return
        val files = incoming.value
        val items = files.items.filterNot { it.uri in files.excluded }
        if (items.isEmpty()) return
        val chosenOptions = options.value
        submitting.value = true
        viewModelScope.launch {
            try {
                val confirmedOptions = optionsForTarget(chosenOptions, resolve(reviewed))
                val account = accounts.accounts.value.firstOrNull { it.id == reviewed.accountId }
                if (account == null || accounts.current.value?.id != sourceAccount ||
                    account.manualBuckets?.contains(reviewed.location.bucket) == false) {
                    _events.send(UploadEvent.Failed("账号或可用空间已变更，请重新选择上传位置"))
                    return@launch
                }
                // Switching is deferred until the user presses the final upload button.
                if (sourceAccount != account.id) {
                    accounts.switchTo(account.id)
                    sourceAccount = account.id
                }
                transfers.enqueueUploads(items, reviewed.location, confirmedOptions, expectedAccountId = account.id)
                submitted = true
                _events.send(UploadEvent.Started(items.size, reviewed))
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppException) {
                _events.send(UploadEvent.Failed("${e.error.title}，${e.error.message}"))
            } catch (e: Exception) {
                _events.send(UploadEvent.Failed("没能开始上传，请稍后重试"))
            } finally {
                submitting.value = false
            }
        }
    }

    // ----- new folder -----

    fun openNewFolder() {
        newFolder.value = NewFolderState()
    }

    fun closeNewFolder() {
        newFolder.value = null
    }

    fun setFolderName(name: String) {
        newFolder.value = NewFolderState(name = name)
    }

    fun createFolder() {
        val dialog = newFolder.value ?: return
        if (dialog.busy) return
        val problem = validateFolderName(dialog.name)
        if (problem != null) {
            newFolder.value = dialog.copy(error = problem)
            return
        }
        newFolder.value = dialog.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                val destination = targetFlow.value
                if (destination.accountId != accounts.current.value?.id) {
                    newFolder.value = dialog.copy(busy = false, error = "当前账号已变更，请重新选择位置")
                    return@launch
                }
                val created = objects.createFolder(destination.location, dialog.name.trim())
                newFolder.value = null
                _events.send(UploadEvent.FolderCreated(created))
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppException) {
                newFolder.value = dialog.copy(busy = false, error = "${e.error.title}：${e.error.message}")
            } catch (e: Exception) {
                newFolder.value = dialog.copy(busy = false, error = "没能创建文件夹，请稍后重试")
            }
        }
    }
}
