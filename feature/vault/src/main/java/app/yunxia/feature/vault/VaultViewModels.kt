package app.yunxia.feature.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.PasswordStrength
import app.yunxia.core.data.AppException
import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.SettingsRepository
import app.yunxia.core.data.Vault
import app.yunxia.core.data.VaultOptions
import app.yunxia.core.data.VaultRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * View models hold passwords in memory only: nothing here goes through SavedStateHandle or rememberSaveable, so a
 * process death simply restarts the flow. Passwords are blanked as soon as they are no longer needed.
 */

// ---------- Create ----------

internal data class CreateUiState(
    val hasNameStep: Boolean,
    val parentPath: String,
    val step: CreateStep,
    val name: String = "",
    val useGenerated: Boolean = true,
    val generated: String = "",
    val custom: String = "",
    val confirm: String = "",
    val customStrength: PasswordStrength? = null,
    val showPassword: Boolean = false,
    val advancedOpen: Boolean = false,
    val nameEncryption: NameEncryption = NameEncryption.Standard,
    val encryptDirectoryNames: Boolean = true,
    val remember: Boolean = true,
    val acknowledged: Boolean = false,
    val working: Boolean = false,
    val error: String? = null,
    val vault: Vault? = null,
    /** Null when the card could not be generated after creating. */
    val recoveryText: String? = null,
    /** The recovery text was copied or saved. */
    val recoveryKept: Boolean = false,
) {
    val password: String get() = if (useGenerated) generated else custom

    val passwordUsable: Boolean
        get() = if (useGenerated) generated.isNotEmpty() else isCustomPasswordUsable(custom, confirm, customStrength)

    val canCreate: Boolean get() = passwordUsable && acknowledged && !working

    /** Something worth asking about before leaving. */
    val dirty: Boolean
        get() = name.isNotBlank() || custom.isNotEmpty() || confirm.isNotEmpty() || acknowledged ||
            (hasNameStep && step != CreateStep.Name)
}

internal class CreateViewModel(
    private val vaults: VaultRepository,
    private val parent: Location,
    private val existingFolder: Location?,
) : ViewModel() {
    private val hasNameStep = existingFolder == null

    private val _state = MutableStateFlow(
        CreateUiState(
            hasNameStep = hasNameStep,
            parentPath = parent.ossPath,
            step = if (hasNameStep) CreateStep.Name else CreateStep.Password,
            generated = vaults.generatePassword(),
        ),
    )
    val state: StateFlow<CreateUiState> = _state

    fun setName(v: String) = _state.update { it.copy(name = v, error = null) }

    /** Name → Password. Returns false (and keeps the step) when the name is invalid. */
    fun next(): Boolean {
        val s = _state.value
        if (s.step != CreateStep.Name || validateVaultName(s.name) != null) return false
        _state.update { it.copy(step = CreateStep.Password, error = null) }
        return true
    }

    fun backToName() = _state.update { if (it.hasNameStep && !it.working) it.copy(step = CreateStep.Name, error = null) else it }

    fun useGenerated(generated: Boolean) = _state.update { it.copy(useGenerated = generated, error = null) }
    fun regenerate() = _state.update { it.copy(generated = vaults.generatePassword()) }

    fun setCustom(v: String) = _state.update {
        it.copy(custom = v, customStrength = if (v.isEmpty()) null else vaults.passwordStrength(v), error = null)
    }

    fun setConfirm(v: String) = _state.update { it.copy(confirm = v, error = null) }
    fun toggleShowPassword() = _state.update { it.copy(showPassword = !it.showPassword) }
    fun toggleAdvanced() = _state.update { it.copy(advancedOpen = !it.advancedOpen) }
    fun setNameEncryption(v: NameEncryption) = _state.update { it.copy(nameEncryption = v) }
    fun setEncryptDirectoryNames(v: Boolean) = _state.update { it.copy(encryptDirectoryNames = v) }
    fun setRemember(v: Boolean) = _state.update { it.copy(remember = v) }
    fun setAcknowledged(v: Boolean) = _state.update { it.copy(acknowledged = v) }
    fun markKept() = _state.update { it.copy(recoveryKept = true) }

    fun create() {
        val s = _state.value
        if (!s.canCreate || s.step != CreateStep.Password) return
        val password = s.password
        val root = vaultRoot(parent, existingFolder, s.name)
        val options = VaultOptions(
            nameEncryption = s.nameEncryption,
            encryptDirectoryNames = s.encryptDirectoryNames && s.nameEncryption == NameEncryption.Standard,
            remember = s.remember,
        )
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                val vault = vaults.create(root, password, options)
                val text = try {
                    vaults.recoveryText(vault.id, password)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                _state.update {
                    it.copy(
                        step = CreateStep.Recovery, vault = vault, recoveryText = text, working = false,
                        generated = "", custom = "", confirm = "", customStrength = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = vaultErrorMessage(e)) }
            }
        }
    }

    override fun onCleared() {
        _state.update { it.copy(generated = "", custom = "", confirm = "", recoveryText = null) }
    }
}

// ---------- Open existing ----------

internal data class OpenExistingUiState(
    val folderPath: String,
    val password: String = "",
    val salt: String = "",
    val showPassword: Boolean = false,
    val nameEncryption: NameEncryption = NameEncryption.Standard,
    val encryptDirectoryNames: Boolean = true,
    val remember: Boolean = true,
    val working: Boolean = false,
    val error: String? = null,
    /** Set once the folder opened; the screen navigates and then calls [OpenExistingViewModel.consumeOpened]. */
    val opened: Vault? = null,
) {
    val canOpen: Boolean get() = password.isNotEmpty() && !working
    val dirty: Boolean get() = password.isNotEmpty() || salt.isNotEmpty()
}

internal class OpenExistingViewModel(
    private val vaults: VaultRepository,
    private val folder: Location,
) : ViewModel() {
    private val _state = MutableStateFlow(OpenExistingUiState(folderPath = folder.ossPath))
    val state: StateFlow<OpenExistingUiState> = _state

    fun setPassword(v: String) = _state.update { it.copy(password = v, error = null) }
    fun setSalt(v: String) = _state.update { it.copy(salt = v.trim(), error = null) }
    fun toggleShowPassword() = _state.update { it.copy(showPassword = !it.showPassword) }
    fun setNameEncryption(v: NameEncryption) = _state.update { it.copy(nameEncryption = v, error = null) }
    fun setEncryptDirectoryNames(v: Boolean) = _state.update { it.copy(encryptDirectoryNames = v, error = null) }
    fun setRemember(v: Boolean) = _state.update { it.copy(remember = v) }

    /**
     * Opens the folder. The result goes to [OpenExistingUiState.opened] rather than to a callback: the view model
     * outlives a configuration change during the slow key derivation, a callback captured before it would not.
     */
    fun open() {
        val s = _state.value
        if (!s.canOpen) return
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                val options = VaultOptions(
                    nameEncryption = s.nameEncryption,
                    encryptDirectoryNames = s.encryptDirectoryNames && s.nameEncryption == NameEncryption.Standard,
                    remember = s.remember,
                )
                val root = folder.copy(prefix = if (folder.prefix.endsWith('/')) folder.prefix else folder.prefix + "/")
                val vault = vaults.openExisting(root, s.password, s.salt, options)
                _state.update { it.copy(working = false, password = "", salt = "", opened = vault) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = vaultErrorMessage(e, openingExisting = true)) }
            }
        }
    }

    fun consumeOpened() = _state.update { it.copy(opened = null) }

    override fun onCleared() {
        _state.update { it.copy(password = "", salt = "") }
    }
}

// ---------- Unlock ----------

internal data class UnlockUiState(
    val vaultName: String,
    val vaultPath: String,
    val remembered: Boolean,
    /** Password form is visible (always for vaults that are not remembered). */
    val passwordForm: Boolean,
    val password: String = "",
    val showPassword: Boolean = false,
    val remember: Boolean = true,
    val working: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val confirmForget: Boolean = false,
    val showForgotInfo: Boolean = false,
    /** The vault was forgotten on this device; the host leaves the vault (see [UnlockViewModel.consumeForgotten]). */
    val forgotten: Boolean = false,
    /** The marker can't be trusted (e.g. no password check): the vault must be re-opened with its settings. */
    val needsOpenExisting: Boolean = false,
) {
    val canSubmit: Boolean get() = password.isNotEmpty() && !working
}

internal class UnlockViewModel(
    private val vaults: VaultRepository,
    private val vault: Vault,
) : ViewModel() {
    private val _state = MutableStateFlow(initialUnlockState(vault))
    val state: StateFlow<UnlockUiState> = _state

    /**
     * The prompt opens by itself once each time the vault is shown locked (not again on recomposition or
     * rotation); later opens are by tap. Reset by a successful unlock, so the next lock prompts again.
     */
    var autoPromptDone = false

    /** Back to a fresh panel after unlocking: the next lock (e.g. auto-lock) starts like the first one. */
    private fun unlocked(v: Vault) {
        autoPromptDone = false
        _state.value = initialUnlockState(v)
    }

    fun setPassword(v: String) = _state.update { it.copy(password = v, error = null) }
    fun setRemember(v: Boolean) = _state.update { it.copy(remember = v) }
    fun toggleShowPassword() = _state.update { it.copy(showPassword = !it.showPassword) }
    fun showPasswordForm(notice: String? = null) = _state.update { it.copy(passwordForm = true, notice = notice ?: it.notice, error = null) }
    fun showForgotInfo(v: Boolean) = _state.update { it.copy(showForgotInfo = v) }
    fun confirmForget(v: Boolean) = _state.update { it.copy(confirmForget = v, showForgotInfo = false) }
    fun promptFailed(message: String?) = _state.update { it.copy(working = false, error = message) }

    /** After the system prompt succeeded. */
    fun unlockRemembered(onUnlocked: (Vault) -> Unit) {
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                val v = vaults.unlockRemembered(vault.id)
                unlocked(v)
                onUnlocked(v)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? AppException)?.error?.kind == ErrorKind.VaultLocked) {
                    _state.update {
                        it.copy(working = false, passwordForm = true, notice = "这台设备上保存的密钥已失效，请输入密码重新解锁")
                    }
                } else {
                    _state.update { it.copy(working = false, error = vaultErrorMessage(e)) }
                }
            }
        }
    }

    fun unlock(onUnlocked: (Vault) -> Unit) {
        val s = _state.value
        if (!s.canSubmit) return
        _state.update { it.copy(working = true, error = null) }
        viewModelScope.launch {
            try {
                val v = vaults.unlock(vault.id, s.password, s.remember)
                unlocked(v)
                onUnlocked(v)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val incomplete = (e as? AppException)?.error?.kind == ErrorKind.NotSupported
                _state.update { it.copy(working = false, error = vaultErrorMessage(e), needsOpenExisting = incomplete) }
            }
        }
    }

    fun forget() {
        _state.update { it.copy(confirmForget = false, working = true) }
        viewModelScope.launch {
            try {
                vaults.forget(vault.id)
                _state.value = initialUnlockState(vault).copy(forgotten = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(working = false, error = vaultErrorMessage(e)) }
            }
        }
    }

    fun consumeForgotten() = _state.update { it.copy(forgotten = false) }

    override fun onCleared() {
        _state.update { it.copy(password = "") }
    }
}

internal fun initialUnlockState(vault: Vault) = UnlockUiState(
    vaultName = displayName(vault),
    vaultPath = vaultPath(vault),
    remembered = vault.remembered,
    passwordForm = !vault.remembered,
    remember = true,
)

// ---------- Settings ----------

/** Asking for the password before showing a vault's recovery text. */
internal data class RecoveryAsk(
    val vault: Vault,
    val password: String = "",
    val working: Boolean = false,
    val error: String? = null,
)

internal data class RecoveryView(val vaultName: String, val text: String)

internal data class VaultSettingsUiState(
    val vaults: List<Vault> = emptyList(),
    val autoLockMinutes: Int = 5,
    val clearThumbnails: Boolean = true,
    val askRecovery: RecoveryAsk? = null,
    val recovery: RecoveryView? = null,
    val forgetting: Vault? = null,
    val message: String? = null,
)

internal class VaultSettingsViewModel(
    private val vaults: VaultRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val local = MutableStateFlow(VaultSettingsUiState())

    val state: StateFlow<VaultSettingsUiState> = combine(vaults.vaults, settings.settings, local) { list, s: AppSettings, l ->
        l.copy(vaults = list, autoLockMinutes = s.vaultAutoLockMinutes, clearThumbnails = s.vaultClearThumbnailsOnLock)
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000),
        VaultSettingsUiState(
            vaults = vaults.vaults.value,
            autoLockMinutes = settings.settings.value.vaultAutoLockMinutes,
            clearThumbnails = settings.settings.value.vaultClearThumbnailsOnLock,
        ),
    )

    fun setAutoLock(minutes: Int) {
        viewModelScope.launch { settings.update { it.copy(vaultAutoLockMinutes = minutes) } }
    }

    fun setClearThumbnails(v: Boolean) {
        viewModelScope.launch { settings.update { it.copy(vaultClearThumbnailsOnLock = v) } }
    }

    fun lock(vault: Vault) = vaults.lock(vault.id)
    fun lockAll() = vaults.lockAll()

    fun askForget(vault: Vault?) = local.update { it.copy(forgetting = vault) }

    fun forget() {
        val v = local.value.forgetting ?: return
        local.update { it.copy(forgetting = null) }
        viewModelScope.launch {
            try {
                vaults.forget(v.id)
                local.update { it.copy(message = "已在此设备忘记「${displayName(v)}」") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                local.update { it.copy(message = vaultErrorMessage(e)) }
            }
        }
    }

    fun askRecovery(vault: Vault) = local.update { it.copy(askRecovery = RecoveryAsk(vault)) }
    fun cancelRecovery() = local.update { it.copy(askRecovery = null) }
    fun setRecoveryPassword(v: String) = local.update { s -> s.copy(askRecovery = s.askRecovery?.copy(password = v, error = null)) }
    fun closeRecovery() = local.update { it.copy(recovery = null) }
    fun consumeMessage() = local.update { it.copy(message = null) }

    fun loadRecovery() {
        val ask = local.value.askRecovery ?: return
        if (ask.password.isEmpty() || ask.working) return
        local.update { it.copy(askRecovery = ask.copy(working = true, error = null)) }
        viewModelScope.launch {
            try {
                val text = vaults.recoveryText(ask.vault.id, ask.password)
                local.update { it.copy(askRecovery = null, recovery = RecoveryView(displayName(ask.vault), text)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                local.update { s -> s.copy(askRecovery = s.askRecovery?.copy(working = false, error = vaultErrorMessage(e))) }
            }
        }
    }

    override fun onCleared() {
        local.update { it.copy(askRecovery = null, recovery = null) }
    }
}
