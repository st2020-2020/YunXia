package app.yunxia.feature.vault

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.designsystem.component.BadgeTone
import app.yunxia.core.designsystem.component.ConfirmDialog
import app.yunxia.core.designsystem.component.FrostedFolder
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.component.SegmentedChoice
import app.yunxia.core.designsystem.component.SwitchRow
import app.yunxia.core.designsystem.component.VaultDial
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.designsystem.theme.tint

// ---------- Open an existing rclone crypt folder ----------

internal class OpenExistingActions(
    val onBack: () -> Unit = {},
    val onPassword: (String) -> Unit = {},
    val onSalt: (String) -> Unit = {},
    val onToggleShow: () -> Unit = {},
    val onNameEncryption: (NameEncryption) -> Unit = {},
    val onEncryptDirs: (Boolean) -> Unit = {},
    val onRemember: (Boolean) -> Unit = {},
    val onOpen: () -> Unit = {},
)

@Composable
internal fun OpenExistingContent(state: OpenExistingUiState, actions: OpenExistingActions) {
    val nameEncryption = state.nameEncryption
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { VaultTopBar("手动打开保险箱", actions.onBack) },
        bottomBar = { PrimaryBar("打开", state.canOpen, actions.onOpen, state.working, "正在验证密码…") },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Column(Gutter.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("打开已加密的文件夹", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "${state.folderPath} 里的文件看起来是 rclone crypt 加密的，但没有找到云匣的标记文件" +
                        "（可能被删了，或是在电脑上用 rclone 创建的）。输入当时的密码就能打开，并重新写入标记文件。",
                    style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
                )
            }
            Column(Gutter, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PasswordField(
                    state.password, actions.onPassword, "密码（password）", state.showPassword, actions.onToggleShow,
                    enabled = !state.working,
                )
                OutlinedTextField(
                    value = state.salt,
                    onValueChange = actions.onSalt,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !state.working,
                    singleLine = true,
                    label = { Text("盐（password2，可选）") },
                    supportingText = { Text("rclone 未设置 password2 时留空") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { actions.onOpen() }),
                    shape = RoundedCornerShape(12.dp),
                )
                Text("文件名加密", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp))
                SegmentedChoice(
                    listOf("标准", "关闭"), if (nameEncryption == NameEncryption.Standard) 0 else 1,
                    { actions.onNameEncryption(if (it == 0) NameEncryption.Standard else NameEncryption.Off) },
                )
                Text(
                    "与 rclone 配置里的 filename_encryption 一致：standard 选「标准」，off 选「关闭」。",
                    style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
                )
            }
            SwitchRow(
                YunxiaIcons.Folder, "加密文件夹名",
                state.encryptDirectoryNames && nameEncryption == NameEncryption.Standard, actions.onEncryptDirs,
                enabled = nameEncryption == NameEncryption.Standard,
                subtitle = "与 rclone 的 directory_name_encryption 一致，默认开启",
            )
            SwitchRow(
                YunxiaIcons.Fingerprint, "在此设备记住", state.remember, actions.onRemember,
                subtitle = "后台上传无需输入；用指纹或锁屏密码解锁",
            )
            state.error?.let { InfoBanner(YunxiaIcons.Warning, it, Gutter.padding(top = 12.dp), BadgeTone.Error) }
        }
    }
}

// ---------- Unlock panel ----------

internal class UnlockActions(
    val onPrompt: () -> Unit = {},
    val onUsePassword: () -> Unit = {},
    val onPassword: (String) -> Unit = {},
    val onToggleShow: () -> Unit = {},
    val onRemember: (Boolean) -> Unit = {},
    val onUnlock: () -> Unit = {},
    val onForgot: () -> Unit = {},
    val onDismissForgot: () -> Unit = {},
    val onAskForget: () -> Unit = {},
    val onCancelForget: () -> Unit = {},
    val onForget: () -> Unit = {},
    /** Null hides 「作为加密文件夹打开」 (shown only when the marker can't be trusted). */
    val onOpenExisting: (() -> Unit)? = null,
)

@Composable
internal fun UnlockContent(state: UnlockUiState, actions: UnlockActions, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LockedVault(state.working)
            Text(
                state.vaultName, Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center,
            )
            Text("已加密的保险箱", style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
            Text(state.vaultPath, style = YunxiaTheme.mono, color = YunxiaTheme.colors.mutedText, textAlign = TextAlign.Center)

            state.notice?.let { InfoBanner(YunxiaIcons.Info, it, Modifier.padding(top = 12.dp), BadgeTone.Neutral) }

            Column(
                Modifier.padding(top = 16.dp).widthIn(max = 420.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.remembered && !state.passwordForm) {
                    Button(actions.onPrompt, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !state.working) {
                        if (state.working) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        } else {
                            Icon(YunxiaIcons.Fingerprint, null, Modifier.size(20.dp))
                        }
                        Text("使用指纹或锁屏密码解锁", Modifier.padding(start = 8.dp))
                    }
                    TextButton(actions.onUsePassword, Modifier.heightIn(min = 48.dp)) { Text("改用保险箱密码") }
                } else {
                    PasswordField(
                        state.password, actions.onPassword, "保险箱密码", state.showPassword, actions.onToggleShow,
                        enabled = !state.working, isError = state.error != null,
                        modifier = Modifier,
                    )
                    CheckRowCompact(state.remember, actions.onRemember, "在此设备记住")
                    Button(
                        actions.onUnlock, Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        enabled = state.canSubmit,
                    ) {
                        if (state.working) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Text("正在解锁…", Modifier.padding(start = 12.dp))
                        } else {
                            Text("解锁")
                        }
                    }
                }
                state.error?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                }
                val openExisting = actions.onOpenExisting
                if (state.needsOpenExisting && openExisting != null) {
                    OutlinedButton(openExisting, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("作为加密文件夹打开") }
                }
                TextButton(actions.onForgot, Modifier.heightIn(min = 48.dp)) { Text("忘记密码？") }
            }
        }
    }

    if (state.showForgotInfo) {
        ConfirmDialog(
            title = "忘记密码无法找回",
            message = "保险箱用你的密码在手机上加密，云匣没有保存它，也无法重置。没有密码，没有人能打开里面的文件。\n\n" +
                "如果你存过恢复信息，请到密码管理器或保存的文件里找。找不到的话，可以在此设备上忘记这个保险箱；云端文件不会被删除，也不会变得可读。",
            confirmText = "在此设备忘记这个保险箱",
            dismissText = "返回",
            icon = YunxiaIcons.Key,
            destructive = true,
            onConfirm = actions.onAskForget,
            onDismiss = actions.onDismissForgot,
        )
    }
    if (state.confirmForget) {
        ConfirmDialog(
            title = "在此设备忘记「${state.vaultName}」？",
            message = "只会删除这台设备上保存的密钥和这条记录，云端文件原样保留。之后想再打开，需要重新输入密码；密码丢了就永远打不开。",
            confirmText = "忘记",
            icon = YunxiaIcons.Warning,
            destructive = true,
            onConfirm = actions.onForget,
            onDismiss = actions.onCancelForget,
        )
    }
}

/** The closed vault. Its dial turns while the key is being derived. */
@Composable
private fun LockedVault(working: Boolean) {
    val turn by animateFloatAsState(if (working) 290f else 0f, spring(.7f, 40f), label = "Dial")
    FrostedFolder(
        TintRole.Vault.tint, Modifier.width(216.dp).padding(bottom = 12.dp),
        front = { VaultDial(Modifier.align(Alignment.Center), 84.dp) { turn } },
    )
}

@Composable
private fun CheckRowCompact(checked: Boolean, onChange: (Boolean) -> Unit, text: String) {
    CheckRow(checked, onChange, text, gutter = 0.dp)
}
