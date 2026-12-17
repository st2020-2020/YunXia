package app.yunxia.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.yunxia.core.data.Account
import app.yunxia.core.data.AccountRepository
import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupRepository
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.SecurityRepository
import app.yunxia.core.data.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val accountCount: Int = 0,
    val currentAccount: Account? = null,
    /** Last 存储安全体检 result of the current account; null when never checked. */
    val securityReport: SecurityReport? = null,
    val backupConfig: BackupConfig = BackupConfig(),
    val backupStatus: BackupStatus = BackupStatus(),
)

class SettingsViewModel(
    private val settings: SettingsRepository,
    accounts: AccountRepository,
    security: SecurityRepository,
    backup: BackupRepository,
) : ViewModel() {

    val state: StateFlow<SettingsUiState> = combine(
        combine(settings.settings, accounts.accounts, accounts.current, security.report) { s, all, cur, report ->
            SettingsUiState(settings = s, accountCount = all.size, currentAccount = cur, securityReport = report)
        },
        backup.config, backup.status,
    ) { base, config, status ->
        base.copy(backupConfig = config, backupStatus = status)
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000),
        SettingsUiState(
            settings.settings.value, accounts.accounts.value.size, accounts.current.value, security.report.value,
            backup.config.value, backup.status.value,
        ),
    )

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { settings.update(transform) }
    }
}
