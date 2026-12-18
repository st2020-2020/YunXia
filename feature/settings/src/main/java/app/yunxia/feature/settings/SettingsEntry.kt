package app.yunxia.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.LocalDataGraph

data class SettingsShortcuts(
    val space: String? = null,
    val historyEnabled: Boolean = true,
    val onSpace: () -> Unit = {},
    val onSearch: () -> Unit = {},
    val onManageHistory: () -> Unit = {},
    val onUpload: () -> Unit = {},
    val onTransfers: () -> Unit = {},
    val onShare: () -> Unit = {},
    val updateHint: String? = null,
    val onAppUpdate: () -> Unit = {},
    /** 安全 → 存储安全体检. The row reads its summary from graph.security. */
    val onSecurityCheck: () -> Unit = {},
    /** 传输 → 快速上传 (default target for 快传 / screenshot tile / shortcuts). */
    val onQuickUpload: () -> Unit = {},
    /** 相册备份 (0.6). */
    val onBackup: () -> Unit = {},
    /** 安全 → 加密保险箱 (0.7). */
    val onVaults: () -> Unit = {},
)

/** Settings tab. */
@Composable
fun SettingsScreen(
    onManageAccounts: () -> Unit,
    shortcuts: SettingsShortcuts,
) {
    val graph = LocalDataGraph.current
    val vm = viewModel { SettingsViewModel(graph.settings, graph.accounts, graph.security, graph.backup, graph.vaults) }
    val state by vm.state.collectAsStateWithLifecycle()
    val id = state.currentAccount?.id ?: return
    val history by remember(id) { graph.history.observe(id) }.collectAsStateWithLifecycle()
    SettingsRoute(state, onManageAccounts, vm::update, shortcuts.copy(historyEnabled = history.enabled))
}

/** List of accounts: switch, edit, remove, add. */
@Composable
fun AccountsScreen(
    onBack: () -> Unit,
    onAddAccount: () -> Unit,
    onEditAccount: (accountId: String) -> Unit,
) {
    val graph = LocalDataGraph.current
    val vm = viewModel { AccountsViewModel(graph.accounts) }
    val state by vm.state.collectAsStateWithLifecycle()
    AccountsContent(
        state = state,
        onBack = onBack,
        onAddAccount = onAddAccount,
        onEditAccount = onEditAccount,
        onSwitch = vm::switchTo,
        onRemove = vm::remove,
        onDismissError = vm::dismissError,
    )
}
