package app.yunxia.feature.vault

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.Vault
import app.yunxia.core.designsystem.component.ConfirmDialog
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.component.SectionHeader
import app.yunxia.core.designsystem.component.StatusBadge
import app.yunxia.core.designsystem.component.BadgeTone
import app.yunxia.core.designsystem.component.SwitchRow
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

internal class VaultSettingsActions(
    val onBack: () -> Unit = {},
    val onAutoLock: (Int) -> Unit = {},
    val onClearThumbnails: (Boolean) -> Unit = {},
    val onLock: (Vault) -> Unit = {},
    val onLockAll: () -> Unit = {},
    val onAskRecovery: (Vault) -> Unit = {},
    val onRecoveryPassword: (String) -> Unit = {},
    val onSubmitRecovery: () -> Unit = {},
    val onCancelRecovery: () -> Unit = {},
    val onCloseRecovery: () -> Unit = {},
    val onAskForget: (Vault?) -> Unit = {},
    val onForget: () -> Unit = {},
    /** Recovery sheet actions, created by the stateful wrapper. */
    val recovery: RecoveryActions = RecoveryActions({}, {}),
)

@Composable
internal fun VaultSettingsContent(state: VaultSettingsUiState, actions: VaultSettingsActions, snackbar: SnackbarHostState) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { VaultTopBar("加密保险箱", actions.onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            SectionHeader("自动锁定")
            Text(
                "离开云匣超过这段时间后，自动锁定所有保险箱。",
                Gutter.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
            )
            AutoLockOptions.forEach { option ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(state.autoLockMinutes == option.minutes, role = Role.RadioButton) { actions.onAutoLock(option.minutes) }
                        .padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected = state.autoLockMinutes == option.minutes, onClick = null)
                    Text(option.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
            SwitchRow(
                YunxiaIcons.Image, "锁定时清除缩略图", state.clearThumbnails, actions.onClearThumbnails,
                modifier = Modifier.padding(top = 8.dp),
                subtitle = "删除本机为保险箱图片生成的缩略图缓存",
            )

            SectionHeader(
                "已知的保险箱",
                action = if (state.vaults.any { it.unlocked }) YxAction("全部锁定", actions.onLockAll) else null,
            )
            if (state.vaults.isEmpty()) {
                EmptyState(
                    YunxiaIcons.Lock, "还没有保险箱",
                    "在浏览页点「新建」→「新建加密保险箱」，就能创建一个加密文件夹。",
                )
            } else {
                state.vaults.forEach { VaultItem(it, actions) }
            }

            SectionHeader("保险箱能防什么", Modifier.padding(top = 8.dp))
            ThreatModelCard()
        }
    }

    state.askRecovery?.let { RecoveryPasswordDialog(it, actions) }
    state.forgetting?.let { v ->
        ConfirmDialog(
            title = "在此设备忘记「${displayName(v)}」？",
            message = "只会删除这台设备上保存的密钥和这条记录，云端文件原样保留。下次想打开它，需要重新输入密码；密码丢了就永远打不开。",
            confirmText = "忘记",
            icon = YunxiaIcons.Warning,
            destructive = true,
            onConfirm = actions.onForget,
            onDismiss = { actions.onAskForget(null) },
        )
    }
    state.recovery?.let { RecoverySheet(it, actions) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VaultItem(vault: Vault, actions: VaultSettingsActions) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(YunxiaIcons.Lock, null, Modifier.size(24.dp))
            Column(Modifier.weight(1f)) {
                Text(displayName(vault), style = MaterialTheme.typography.bodyLarge)
                Text(vaultPath(vault), style = YunxiaTheme.mono, color = YunxiaTheme.colors.mutedText)
            }
        }
        Row(
            Modifier.padding(start = 36.dp, top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusBadge(if (vault.unlocked) "已解锁" else "已锁定", if (vault.unlocked) BadgeTone.Warning else BadgeTone.Neutral)
            if (vault.remembered) StatusBadge("已在此设备记住")
        }
        FlowRow(Modifier.padding(start = 24.dp)) {
            if (vault.unlocked) TextButton({ actions.onLock(vault) }, Modifier.heightIn(min = 48.dp)) { Text("锁定") }
            TextButton({ actions.onAskRecovery(vault) }, Modifier.heightIn(min = 48.dp)) { Text("查看恢复信息") }
            TextButton({ actions.onAskForget(vault) }, Modifier.heightIn(min = 48.dp)) {
                Text("在此设备忘记", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun RecoveryPasswordDialog(ask: RecoveryAsk, actions: VaultSettingsActions) {
    var show by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!ask.working) actions.onCancelRecovery() },
        // The dialog is a window of its own: FLAG_SECURE on the activity does not cover it.
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        icon = { Icon(YunxiaIcons.Key, null) },
        title = { Text("查看恢复信息") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("输入「${displayName(ask.vault)}」的密码来核对并显示恢复信息。", style = MaterialTheme.typography.bodyMedium)
                SecureWindow()
                PasswordField(
                    ask.password, actions.onRecoveryPassword, "保险箱密码", show, { show = !show },
                    enabled = !ask.working, isError = ask.error != null, supporting = ask.error,
                )
            }
        },
        confirmButton = {
            TextButton(actions.onSubmitRecovery, enabled = ask.password.isNotEmpty() && !ask.working) {
                if (ask.working) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("显示")
            }
        },
        dismissButton = { TextButton(actions.onCancelRecovery, enabled = !ask.working) { Text("取消") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecoverySheet(view: RecoveryView, actions: VaultSettingsActions) {
    SecureWindow()
    ModalBottomSheet(
        onDismissRequest = actions.onCloseRecovery,
        containerColor = MaterialTheme.colorScheme.surface,
        // The sheet is a window of its own: FLAG_SECURE on the activity does not cover the recovery text.
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("「${view.vaultName}」的恢复信息", Gutter, style = MaterialTheme.typography.titleLarge)
            Text(
                "任何拿到这些内容的人都能解密保险箱。请只保存在密码管理器或安全的地方。",
                Gutter, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
            )
            RecoveryCard(view.text, Gutter)
            Row(Gutter, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(actions.recovery.copy, Modifier.heightIn(min = 48.dp)) {
                    Icon(YunxiaIcons.Copy, null, Modifier.size(18.dp))
                    Text("复制到剪贴板", Modifier.padding(start = 8.dp))
                }
                OutlinedButton(actions.recovery.save, Modifier.heightIn(min = 48.dp)) {
                    Icon(YunxiaIcons.Download, null, Modifier.size(18.dp))
                    Text("保存为文件", Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
internal fun ThreatModelCard(modifier: Modifier = Modifier) {
    Column(
        modifier.padding(horizontal = 24.dp).fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ThreatGroup("能防", YunxiaTheme.colors.riskOk, YunxiaIcons.CheckCircle, ThreatProtects)
        ThreatGroup("防不了", YunxiaTheme.colors.riskMedium, YunxiaIcons.Warning, ThreatLimits)
    }
}

@Composable
private fun ThreatGroup(title: String, tint: androidx.compose.ui.graphics.Color, icon: androidx.compose.ui.graphics.vector.ImageVector, lines: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = tint)
            Text(title, style = MaterialTheme.typography.titleSmall, color = tint)
        }
        lines.forEach { Text("· $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 26.dp)) }
    }
}

internal val ThreatProtects = listOf(
    "AccessKey 泄露、Bucket 被误设为公共读、云端数据被拷走：别人看不到内容和文件名",
    "服务商侧被调取或越权查看",
)

internal val ThreatLimits = listOf(
    "删除和覆盖：拿到 AccessKey 的人仍能删文件，建议开启版本控制",
    "文件数量、大小、修改时间和目录层级仍然可见",
    "手机已被 root 或装了恶意软件",
    "弱密码：可被离线暴力破解，所以不允许使用",
    "忘记密码：任何人（包括云匣）都无法恢复",
)
