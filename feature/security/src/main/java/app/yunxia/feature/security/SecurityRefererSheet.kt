package app.yunxia.feature.security

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.unit.dp
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.RefererConfig

internal const val EmptyRefererHint = "浏览器直接打开、部分 App 和 Markdown 编辑器不带 Referer"

/** Bottom sheet editing the hotlink whitelist; untouched fields of [current] are preserved on save. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RefererEditorSheet(
    current: RefererConfig,
    onSave: (RefererConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var domains by rememberSaveable { mutableStateOf(ArrayList(current.referers)) }
    var allowEmpty by rememberSaveable { mutableStateOf(current.allowEmptyReferer) }
    var input by rememberSaveable { mutableStateOf("") }
    var inputError by rememberSaveable { mutableStateOf<String?>(null) }

    fun add() {
        when (val r = parseRefererDomain(input, domains)) {
            is DomainInput.Valid -> { domains = ArrayList(domains + r.domain); input = ""; inputError = null }
            is DomainInput.Invalid -> inputError = r.reason
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("防盗链白名单", style = MaterialTheme.typography.titleLarge)
            Text(
                "只有白名单里的网站能引用这个 Bucket 的文件，其他网站的外链会被拒绝。",
                style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )

            OutlinedTextField(
                value = input,
                onValueChange = { input = it; inputError = null },
                label = { Text("域名") },
                placeholder = { Text("www.example.com 或 *.example.com") },
                isError = inputError != null,
                supportingText = inputError?.let { { Text(it) } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                trailingIcon = {
                    IconButton(onClick = ::add, enabled = input.isNotBlank()) { Icon(YunxiaIcons.Plus, "添加域名") }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (domains.isEmpty()) {
                Text(
                    "还没有添加域名。至少添加一个才能保存。",
                    style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                domains.forEach { d ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(d, Modifier.weight(1f), style = YunxiaTheme.mono)
                        IconButton(onClick = { domains = ArrayList(domains - d) }) {
                            Icon(YunxiaIcons.Close, "移除 $d", Modifier.size(20.dp))
                        }
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(top = 8.dp)
                    .toggleable(allowEmpty, role = Role.Switch, onValueChange = { allowEmpty = it }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("允许空 Referer", style = MaterialTheme.typography.bodyLarge)
                    Text(EmptyRefererHint, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
                }
                Switch(checked = allowEmpty, onCheckedChange = null)
            }

            Button(
                onClick = {
                    // A domain typed but not yet added still counts; an invalid one blocks saving.
                    var all: List<String> = domains
                    if (input.isNotBlank()) {
                        when (val r = parseRefererDomain(input, domains)) {
                            is DomainInput.Valid -> all = domains + r.domain
                            is DomainInput.Invalid -> { inputError = r.reason; return@Button }
                        }
                    }
                    onSave(mergeReferer(current, all, allowEmpty))
                },
                enabled = domains.isNotEmpty() || input.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 12.dp),
            ) { Text("保存") }
        }
    }
}
