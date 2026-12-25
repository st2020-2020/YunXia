package app.yunxia.feature.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.BackupCardUi
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.TransferTask
import app.yunxia.core.designsystem.LocalAppChrome
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.GalleryHeader
import app.yunxia.core.designsystem.component.GlassButton
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.component.pageGlow
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.designsystem.theme.tint

@Composable
internal fun TransfersContent(
    state: TransfersUiState,
    actions: TransfersActions,
    snackbarHostState: SnackbarHostState,
    now: Long,
    modifier: Modifier = Modifier,
    backup: BackupCardUi? = null,
) {
    val dock = LocalAppChrome.current.dockInset
    Scaffold(
        modifier = modifier.pageGlow(TintRole.Family.tint.base),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        contentWindowInsets = WindowInsets.statusBars,
        snackbarHost = { SnackbarHost(snackbarHostState, Modifier.padding(bottom = dock)) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            GalleryHeader("传输") {
                if (state.groups.any { it.section == TransferSection.Running }) {
                    GlassButton(if (state.allPaused) "全部继续" else "全部暂停", actions.onTogglePauseAll)
                }
            }
            if (state.groups.isEmpty()) {
                backup?.let { BackupSummaryCard(it, actions.onOpenBackup, actions.onToggleBackup) }
                Box(Modifier.fillMaxSize().padding(bottom = dock), contentAlignment = Alignment.Center) {
                    EmptyState(
                        YunxiaIcons.Transfer, if (state.loaded) "暂无传输任务" else "正在读取传输记录",
                        "上传、下载、移动和重命名进度会显示在这里。",
                        action = actions.onUpload?.let { YxAction("上传文件", it) },
                    )
                }
                return@Column
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + dock)) {
                backup?.let { card ->
                    item(key = "backup-card") { BackupSummaryCard(card, actions.onOpenBackup, actions.onToggleBackup) }
                }
                for (section in TransferSection.entries) {
                    val groups = state.groups.filter { it.section == section }
                    if (groups.isEmpty()) continue
                    item(key = section.name) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 24.dp, end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${section.label}  ${groups.size}", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium, color = YunxiaTheme.colors.mutedText)
                            when (section) {
                                TransferSection.Finished -> TextButton(actions.onClearFinished) { Text("清空记录") }
                                TransferSection.Running, TransferSection.Attention -> Unit
                            }
                        }
                    }
                    if (section == TransferSection.Running && state.waitingForWifi.isNotEmpty()) {
                        item(key = "wifi-banner") {
                            InfoBanner(
                                icon = YunxiaIcons.Wifi,
                                text = "${state.waitingForWifi.size} 个下载等待 Wi-Fi",
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                                action = YxAction("现在下载") { actions.onDownloadNow(state.waitingForWifi.map { it.id }) },
                            )
                        }
                    }
                    items(groups, key = { it.id }) { group ->
                        // A horizontal swipe changes tabs. Removal stays an explicit action in transfer details.
                        TransferRow(group, now, actions)
                    }
                }
            }
        }
    }
}

internal const val RAM_CONSOLE_URL = "https://ram.console.aliyun.com/"

/** Body of the failure-reason sheet (spec 9): [ErrorPanel] filled from the task's UiError. */
@Composable
internal fun TransferErrorContent(
    task: TransferTask,
    onRetry: () -> Unit,
    onOpenRam: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val error = task.error
    if (error == null) {
        ErrorPanel(
            title = "传输失败", message = "没有记录到具体原因，可以重试一次。",
            icon = YunxiaIcons.Warning, modifier = modifier,
            primaryAction = if (task.pendingSourceDelete) null else YxAction("重试", onRetry), secondaryAction = YxAction("关闭", onClose),
        )
        return
    }
    val icon = when (error.kind) {
        ErrorKind.AccessDenied, ErrorKind.InvalidCredentials, ErrorKind.CredentialsExpired,
        ErrorKind.VaultLocked, ErrorKind.WrongPassword -> YunxiaIcons.Lock
        ErrorKind.Network -> YunxiaIcons.Wifi
        else -> YunxiaIcons.Warning
    }
    val ramRelevant = error.kind == ErrorKind.AccessDenied || error.suggestedPolicy != null
    ErrorPanel(
        title = vaultErrorTitle(error),
        message = listOfNotNull(error.message.takeIf { it.isNotBlank() && vaultErrorHint(error.kind) == null }, vaultErrorHint(error.kind))
            .joinToString("\n"),
        modifier = modifier,
        icon = icon,
        code = error.code,
        requestId = error.requestId,
        codeBlock = error.suggestedPolicy,
        primaryAction = if ((error.retryable || error.kind == ErrorKind.VaultLocked) && !task.pendingSourceDelete) YxAction("重试", onRetry) else null,
        secondaryAction = if (ramRelevant) YxAction("打开 RAM 控制台", onOpenRam) else YxAction("关闭", onClose),
    )
}

/** Large bottom sheet hosting [TransferErrorContent]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransferErrorSheet(
    task: TransferTask,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onOpenRam: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Top) {
            TransferErrorContent(task, onRetry = onRetry, onOpenRam = onOpenRam, onClose = onDismiss)
        }
    }
}
