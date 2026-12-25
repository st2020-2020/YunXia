package app.yunxia.feature.transfer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.AppException
import app.yunxia.core.data.BackupToggle
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.ShareRequest
import app.yunxia.core.data.TransferTask
import app.yunxia.core.data.backupCardOf
import app.yunxia.core.designsystem.component.rememberCopier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Transfers tab: running / finished / failed, pause, resume, retry, error explanations. */
@Composable
fun TransfersScreen(
    onOpenLocation: (Location) -> Unit,
    onUpload: (() -> Unit)? = null,
    /** Opens 设置 → 相册备份 from the summary card at the top of the list. */
    onOpenBackup: () -> Unit = {},
) {
    val graph = LocalDataGraph.current
    val vm: TransfersViewModel = viewModel { TransfersViewModel(graph.transfers, graph.settings) }
    val snapshot by vm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val copy = rememberCopier("link")
    val snackbar = remember { SnackbarHostState() }
    val backupStatus by graph.backup.status.collectAsStateWithLifecycle()
    val account by graph.accounts.current.collectAsStateWithLifecycle()
    // A retained ViewModel can still contain the last account while the new Room flow starts.
    val owner = snapshot.groups.firstOrNull()?.first?.accountId
    val state = if (owner == null || owner == account?.id) snapshot else TransfersUiState()
    val scope = rememberCoroutineScope()
    var selectedId by rememberSaveable(account?.id) { mutableStateOf<String?>(null) }
    var errorTaskId by rememberSaveable(account?.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(vm) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }

    fun closeDetails() {
        selectedId = null
        errorTaskId = null
    }

    val actions = TransfersActions(
        onUpload = onUpload,
        onTogglePauseAll = vm::togglePauseAll,
        onToggle = vm::toggle,
        onRetryFailed = { vm.retryFailed(it); closeDetails() },
        onRetryDelete = { vm.retrySourceDelete(it); closeDetails() },
        onKeepBoth = { vm.keepBoth(it); closeDetails() },
        onDownloadNow = vm::downloadNow,
        onRemove = { vm.remove(it); closeDetails() },
        onClearFinished = vm::clearFinished,
        onCopyLinks = { group ->
            // Stored signed URLs may already have expired. Generate fresh, scoped links in selection order.
            val accountId = account?.id
            scope.launch {
                try {
                    val settings = graph.settings.settings.value
                    val links = linkableFiles(group.completed).map { file ->
                        if (accountId == null || graph.accounts.current.value?.id != accountId) return@launch
                        val request = ShareRequest(
                            settings.defaultShareExpiry.seconds,
                            file.uploadLinkFormat ?: settings.defaultLinkFormat,
                            settings.customDomain,
                        )
                        graph.objects.shareLink(file.bucket, file.key, request).formatted
                    }
                    if (graph.accounts.current.value?.id != accountId || links.isEmpty()) return@launch
                    copy(links.joinToString("\n"))
                    closeDetails()
                    vm.showMessage("已复制 ${links.size} 个链接")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    closeDetails()
                    vm.showMessage((e as? AppException)?.error?.title ?: "未能生成链接，请稍后重试")
                }
            }
        },
        onOpen = { task ->
            closeDetails()
            if (!openLocalFile(context, task)) vm.showMessage("没有可以打开这个文件的应用")
        },
        onViewLocation = { task -> closeDetails(); onOpenLocation(containingLocation(task)) },
        onViewSource = { task, key -> closeDetails(); onOpenLocation(Location(task.bucket, containingPrefix(key))) },
        onDetails = { selectedId = it.id },
        onShowError = { errorTaskId = it.id },
        onOpenBackup = onOpenBackup,
        onToggleBackup = { toggle ->
            scope.launch {
                when (toggle) {
                    BackupToggle.Pause -> graph.backup.pause()
                    BackupToggle.Resume -> graph.backup.resume()
                }
            }
        },
    )
    TransfersContent(
        state = state, actions = actions, snackbarHostState = snackbar, now = System.currentTimeMillis(),
        backup = backupCardOf(backupStatus),
    )
    val selected = state.groups.firstOrNull { it.id == selectedId }
    val errorTask = selected?.failed?.firstOrNull { it.id == errorTaskId }
    if (errorTask != null) {
        TransferErrorSheet(
            task = errorTask,
            onDismiss = { errorTaskId = null },
            onRetry = {
                if (!errorTask.pendingSourceDelete) vm.retry(errorTask.id)
                closeDetails()
            },
            onOpenRam = {
                runCatching { uriHandler.openUri(RAM_CONSOLE_URL) }.onFailure {
                    closeDetails()
                    vm.showMessage("没有可以打开控制台的应用")
                }
            },
        )
    } else if (selected != null) {
        TransferDetails(selected, actions, ::closeDetails)
    }
}

/** ACTION_VIEW on the saved file with a read grant; false when nothing can handle it. */
private fun openLocalFile(context: Context, task: TransferTask): Boolean {
    val uri = task.localUri?.toUri() ?: return false
    val ext = task.displayName.substringAfterLast('.', "").lowercase()
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
