package app.yunxia.feature.vault

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.designsystem.component.BadgeTone
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.component.SegmentedChoice
import app.yunxia.core.designsystem.component.SwitchRow
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme

internal class CreateActions(
    val onBack: () -> Unit = {},
    val onNameChange: (String) -> Unit = {},
    val onNext: () -> Unit = {},
    val onUseGenerated: (Boolean) -> Unit = {},
    val onRegenerate: () -> Unit = {},
    val onCopyPassword: () -> Unit = {},
    val onCustomChange: (String) -> Unit = {},
    val onConfirmChange: (String) -> Unit = {},
    val onToggleShow: () -> Unit = {},
    val onToggleAdvanced: () -> Unit = {},
    val onNameEncryption: (NameEncryption) -> Unit = {},
    val onEncryptDirs: (Boolean) -> Unit = {},
    val onRemember: (Boolean) -> Unit = {},
    val onAcknowledge: (Boolean) -> Unit = {},
    val onCreate: () -> Unit = {},
    val onDone: () -> Unit = {},
    val recovery: RecoveryActions = RecoveryActions({}, {}),
)

/** Stateless create flow. Dialogs (discard / finish without saving) live in the stateful wrapper. */
@Composable
internal fun CreateContent(state: CreateUiState, actions: CreateActions, snackbar: SnackbarHostState) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { VaultTopBar("新建加密保险箱", actions.onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            when (state.step) {
                CreateStep.Name -> PrimaryBar("下一步", validateVaultName(state.name) == null, actions.onNext)
                CreateStep.Password -> PrimaryBar(
                    "创建保险箱", state.canCreate, actions.onCreate,
                    working = state.working, workingText = "正在生成密钥…",
                )
                CreateStep.Recovery -> PrimaryBar("完成", true, actions.onDone)
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(
                stepLabel(state.step, state.hasNameStep),
                Gutter.padding(top = 4.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
            )
            when (state.step) {
                CreateStep.Name -> NameStep(state, actions)
                CreateStep.Password -> PasswordStep(state, actions)
                CreateStep.Recovery -> RecoveryStep(state, actions)
            }
        }
    }
}

@Composable
private fun StepTitle(title: String, text: String) {
    Column(Gutter.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
    }
}

// ---------- 1. Name ----------

@Composable
private fun NameStep(state: CreateUiState, actions: CreateActions) {
    StepTitle("给保险箱起个名字", "保险箱是一个文件夹：放进去的文件在手机上加密后才上传，云端只有密文。")
    val error = if (state.name.isNotEmpty()) validateVaultName(state.name) else null
    OutlinedTextField(
        value = state.name,
        onValueChange = actions.onNameChange,
        modifier = Gutter.fillMaxWidth(),
        singleLine = true,
        label = { Text("保险箱名称") },
        isError = error != null,
        supportingText = { Text(error ?: "将创建在 ${state.parentPath}") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { if (validateVaultName(state.name) == null) actions.onNext() }),
        shape = RoundedCornerShape(12.dp),
    )
}

// ---------- 2. Password + options + risk ----------

@Composable
private fun PasswordStep(state: CreateUiState, actions: CreateActions) {
    StepTitle(
        "设置密码",
        if (state.hasNameStep) "密码只在你手里，云端和云匣都不保存。" else "密码只在你手里，云端和云匣都不保存。将把 ${state.parentPath} 设为保险箱。",
    )
    SegmentedChoice(
        listOf("推荐密码", "自定义密码"), if (state.useGenerated) 0 else 1,
        { actions.onUseGenerated(it == 0) }, Gutter,
    )
    Column(Modifier.padding(top = 16.dp)) {
        if (state.useGenerated) GeneratedPassword(state, actions) else CustomPassword(state, actions)
    }

    AdvancedSection(state, actions)

    CheckRow(
        state.acknowledged, actions.onAcknowledge,
        "我已理解：忘记密码，任何人（包括云匣）都无法恢复这些文件",
        Modifier.padding(top = 8.dp),
    )
    state.error?.let { error ->
        InfoBanner(YunxiaIcons.Warning, error, Gutter.padding(top = 12.dp), BadgeTone.Error)
    }
}

@Composable
private fun GeneratedPassword(state: CreateUiState, actions: CreateActions) {
    Column(Gutter, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            state.generated,
            modifier = Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .semantics { contentDescription = "生成的密码：" + state.generated.toList().joinToString(" ") },
            style = YunxiaTheme.mono.copy(fontSize = 20.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium),
            textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(actions.onRegenerate, Modifier.heightIn(min = 48.dp)) {
                Icon(YunxiaIcons.Refresh, null, Modifier.size(18.dp))
                Text("换一个", Modifier.padding(start = 8.dp))
            }
            OutlinedButton(actions.onCopyPassword, Modifier.heightIn(min = 48.dp)) {
                Icon(YunxiaIcons.Copy, null, Modifier.size(18.dp))
                Text("复制", Modifier.padding(start = 8.dp))
            }
        }
        Text(
            "推荐存进密码管理器。下一步会给你一份恢复信息，丢了它和密码，文件就永远打不开了。",
            style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
        )
    }
}

@Composable
private fun CustomPassword(state: CreateUiState, actions: CreateActions) {
    val issue = customPasswordIssue(state.custom, state.confirm, state.customStrength)
    Column(Gutter, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PasswordField(
            state.custom, actions.onCustomChange, "密码", state.showPassword, actions.onToggleShow,
            isError = issue == WeakPasswordReason,
        )
        StrengthMeter(state.customStrength)
        PasswordField(
            state.confirm, actions.onConfirmChange, "再输入一次", state.showPassword, actions.onToggleShow,
            isError = issue != null && issue != WeakPasswordReason,
        )
        if (issue != null) {
            Text(issue, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun AdvancedSection(state: CreateUiState, actions: CreateActions) {
    Row(
        Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 56.dp)
            .clickable(onClickLabel = if (state.advancedOpen) "收起高级选项" else "展开高级选项", onClick = actions.onToggleAdvanced)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("高级选项", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Icon(
            if (state.advancedOpen) YunxiaIcons.ChevronDown else YunxiaIcons.ChevronRight,
            null, tint = YunxiaTheme.colors.mutedText,
        )
    }
    AnimatedVisibility(state.advancedOpen) {
        Column {
            Column(Gutter.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("文件名加密", style = MaterialTheme.typography.bodyLarge)
                SegmentedChoice(
                    listOf("标准（推荐）", "关闭"),
                    if (state.nameEncryption == NameEncryption.Standard) 0 else 1,
                    { actions.onNameEncryption(if (it == 0) NameEncryption.Standard else NameEncryption.Off) },
                )
                Text(
                    if (state.nameEncryption == NameEncryption.Standard) "文件名变成乱码，看不出里面有什么。"
                    else "只加密内容，文件名在云端仍然可见。",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.nameEncryption == NameEncryption.Off) YunxiaTheme.colors.riskMedium else YunxiaTheme.colors.mutedText,
                )
            }
            SwitchRow(
                YunxiaIcons.Folder, "加密文件夹名",
                state.encryptDirectoryNames && state.nameEncryption == NameEncryption.Standard, actions.onEncryptDirs,
                enabled = state.nameEncryption == NameEncryption.Standard,
                subtitle = if (state.nameEncryption == NameEncryption.Standard) "子文件夹的名称也加密" else "文件名加密关闭时不可用",
            )
            SwitchRow(
                YunxiaIcons.Fingerprint, "在此设备记住密码", state.remember, actions.onRemember,
                subtitle = "后台上传无需输入；用指纹或锁屏密码解锁。防随手翻看，防不了 root 或恶意软件。",
            )
        }
    }
}

// ---------- 3. Recovery card ----------

@Composable
private fun RecoveryStep(state: CreateUiState, actions: CreateActions) {
    StepTitle("保险箱已创建，请保存恢复信息", "忘记密码无法找回。把下面的内容存进密码管理器，或保存成文件放在安全的地方。")
    val text = state.recoveryText
    if (text == null) {
        InfoBanner(
            YunxiaIcons.Warning,
            "没能生成恢复信息。请先记下刚才的密码，之后可在 设置 → 加密保险箱 → 查看恢复信息 里重新获取。",
            Gutter,
        )
        return
    }
    RecoveryCard(text, Gutter)
    Row(Gutter.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(actions.recovery.copy, Modifier.heightIn(min = 48.dp)) {
            Icon(YunxiaIcons.Copy, null, Modifier.size(18.dp))
            Text("复制到剪贴板", Modifier.padding(start = 8.dp))
        }
        OutlinedButton(actions.recovery.save, Modifier.heightIn(min = 48.dp)) {
            Icon(YunxiaIcons.Download, null, Modifier.size(18.dp))
            Text("保存为文件", Modifier.padding(start = 8.dp))
        }
    }
    Text(
        if (state.recoveryKept) "已备份" else "出于安全，这一页禁止截屏。请复制或保存后再点「完成」。",
        Gutter.padding(top = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (state.recoveryKept) YunxiaTheme.colors.riskOk else YunxiaTheme.colors.mutedText,
    )
}

/** The plain-text recovery card, monospaced. */
@Composable
internal fun RecoveryCard(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp))
            .padding(16.dp),
        style = YunxiaTheme.mono,
    )
}

/** Small text button used for dialog-less secondary links. */
@Composable
internal fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick, modifier.heightIn(min = 48.dp)) { Text(text) }
}
