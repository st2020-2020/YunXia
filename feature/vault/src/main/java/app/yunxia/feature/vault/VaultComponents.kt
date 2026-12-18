package app.yunxia.feature.vault

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.background
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.yunxia.core.crypto.PasswordStrength
import app.yunxia.core.designsystem.component.TransferProgressBar
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme

internal val Gutter = Modifier.padding(horizontal = 24.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VaultTopBar(title: String, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onBack) { Icon(YunxiaIcons.Back, "返回") } },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
    )
}

/** Pinned primary action. Shows a spinner and [workingText] while [working]. */
@Composable
internal fun PrimaryBar(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    working: Boolean = false,
    workingText: String = "请稍候…",
) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Button(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled && !working) {
            if (working) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                Text(workingText, Modifier.padding(start = 12.dp))
            } else {
                Text(text)
            }
        }
    }
}

@Composable
internal fun PasswordField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    show: Boolean,
    onToggleShow: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    supporting: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        label = { Text(label) },
        isError = isError,
        supportingText = supporting?.let { { Text(it) } },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton(onToggleShow) {
                Icon(if (show) YunxiaIcons.EyeOff else YunxiaIcons.Eye, if (show) "隐藏密码" else "显示密码")
            }
        },
        shape = RoundedCornerShape(12.dp),
    )
}

/** Whole-row checkbox with wrapped text. */
@Composable
internal fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, text: String, modifier: Modifier = Modifier, enabled: Boolean = true, gutter: Dp = 24.dp) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = gutter, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun strengthColor(tone: StrengthTone): Color = when (tone) {
    StrengthTone.High -> YunxiaTheme.colors.riskHigh
    StrengthTone.Medium -> YunxiaTheme.colors.riskMedium
    StrengthTone.Ok -> YunxiaTheme.colors.riskOk
}

@Composable
internal fun StrengthMeter(strength: PasswordStrength?, modifier: Modifier = Modifier) {
    val ui = strength?.let(::strengthUi)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TransferProgressBar(ui?.fraction ?: 0f, color = ui?.let { strengthColor(it.tone) } ?: MaterialTheme.colorScheme.primary)
        Text(
            if (ui == null) "密码强度" else "密码强度：${ui.label}",
            style = MaterialTheme.typography.bodySmall,
            color = ui?.let { strengthColor(it.tone) } ?: YunxiaTheme.colors.mutedText,
        )
    }
}
