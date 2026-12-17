package app.yunxia.feature.security

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.designsystem.component.rememberCopier
import kotlinx.coroutines.launch

/**
 * Storage security checkup of the current account (settings → 安全 → 存储安全体检).
 * Starts a check automatically when the account has never been checked.
 */
@Composable
fun SecurityCheckScreen(onBack: () -> Unit) {
    val graph = LocalDataGraph.current
    val vm = viewModel { SecurityViewModel(graph.security) }
    val state by vm.state.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    val copy = rememberCopier("policy")
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Consume first, then show from the screen scope: clearing the message must not cancel the snackbar.
    LaunchedEffect(state.message) {
        val text = state.message ?: return@LaunchedEffect
        vm.consumeMessage()
        scope.launch { snackbar.showSnackbar(text) }
    }

    SecurityContent(
        state = state,
        snackbarHostState = snackbar,
        actions = SecurityActions(
            onBack = onBack,
            onRecheck = vm::runCheck,
            onApplyFix = vm::applyFix,
            onOpenUrl = { url ->
                try {
                    uriHandler.openUri(url)
                } catch (_: IllegalArgumentException) {
                    scope.launch { snackbar.showSnackbar("无法打开浏览器，请手动访问控制台") }
                }
            },
            onCopyPolicy = { policy ->
                copy(policy)
                scope.launch { snackbar.showSnackbar("已复制权限策略") }
            },
        ),
    )
}
