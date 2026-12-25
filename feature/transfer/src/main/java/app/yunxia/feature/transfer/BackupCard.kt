package app.yunxia.feature.transfer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.BackupCardUi
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.BackupToggle
import app.yunxia.core.data.backupCardOf
import app.yunxia.core.designsystem.component.BackupFolder
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.component.rememberDevicePhotos
import app.yunxia.core.designsystem.theme.YunxiaTheme

/** 「相册备份」 at the top of the transfer list: photos drop into the folder while they upload. */
@Composable
internal fun BackupSummaryCard(
    ui: BackupCardUi,
    onOpen: () -> Unit,
    onToggle: (BackupToggle) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackupFolder(
        "相册备份", ui.stateText, ui.progress, ui.running, rememberDevicePhotos(refresh = ui.running), onOpen,
        modifier.widthIn(max = 440.dp).fillMaxWidth().padding(start = 34.dp, end = 34.dp, top = 4.dp, bottom = 20.dp),
        attention = ui.attention,
        action = ui.toggle?.let { toggle -> YxAction(toggle.label) { onToggle(toggle) } },
    )
}

@Preview(showBackground = true)
@Composable
private fun BackupSummaryCardPreview() = YunxiaTheme {
    Column {
        BackupSummaryCard(
            backupCardOf(BackupStatus(BackupState.Running, runDone = 23, runTotal = 120))!!, {}, {},
        )
        BackupSummaryCard(backupCardOf(BackupStatus(BackupState.Paused, pendingCount = 97))!!, {}, {})
    }
}

@Preview(showBackground = true)
@Composable
private fun BackupSummaryCardAttentionDarkPreview() = YunxiaTheme(darkTheme = true) {
    BackupSummaryCard(backupCardOf(BackupStatus(BackupState.NeedsAttention))!!, {}, {})
}
