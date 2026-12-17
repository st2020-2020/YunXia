package app.yunxia.feature.backup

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.designsystem.component.BadgeTone
import app.yunxia.core.designsystem.component.ChoiceChipRow
import app.yunxia.core.designsystem.component.SectionHeader
import app.yunxia.core.designsystem.component.SettingsRow
import app.yunxia.core.designsystem.component.SwitchRow
import app.yunxia.core.designsystem.component.TransferProgressBar
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme

/** Everything the page can ask its host to do. Defaults make previews and tests short. */
internal class BackupActions(
    val onBack: () -> Unit = {},
    /** The 开启备份 switch; the host runs the guided flow when turning on. */
    val onToggle: (Boolean) -> Unit = {},
    val onButton: (BackupButton) -> Unit = {},
    val onPickTarget: () -> Unit = {},
    val onPickAlbums: () -> Unit = {},
    val onIncludeVideos: (Boolean) -> Unit = {},
    val onLayout: (app.yunxia.core.data.BackupLayout) -> Unit = {},
    val onStorageClass: (app.yunxia.core.oss.StorageClass) -> Unit = {},
    val onWifiOnly: (Boolean) -> Unit = {},
    val onChargingOnly: (Boolean) -> Unit = {},
    val onMediaPermission: () -> Unit = {},
    val onLocationPermission: () -> Unit = {},
    val onShowFailures: () -> Unit = {},
    val onCopyPolicy: (String) -> Unit = {},
)

/** Stateless 相册备份 page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupContent(
    state: BackupUiState,
    permission: PermissionUi,
    actions: BackupActions,
    snackbarHostState: SnackbarHostState,
    deviceModel: String? = null,
    nowMillis: Long = System.currentTimeMillis(),
    sdk: Int = android.os.Build.VERSION.SDK_INT,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("相册备份") },
                navigationIcon = { IconButton(actions.onBack) { Icon(YunxiaIcons.Back, "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            val c = state.config
            val s = state.status
            val shown = effectiveState(c, s)
            StatusCard(shown, s, c, nowMillis, actions.onButton)
            ProblemCards(state, permission, shown, actions, sdk)

            SectionHeader("备份")
            SwitchRow(
                icon = YunxiaIcons.Camera, title = "开启备份", checked = c.enabled, onCheckedChange = actions.onToggle,
                subtitle = if (c.enabled) "新拍的照片和视频会自动备份" else "打开后会先请你选好位置和相册",
            )
            SettingsRow(
                YunxiaIcons.Folder, "备份到", actions.onPickTarget,
                subtitle = targetSubtitle(c, state.accountName),
            )
            SettingsRow(
                YunxiaIcons.Photo, "相册", actions.onPickAlbums,
                subtitle = albumsSummary(state.albums, c.albumIds),
            )
            SwitchRow(
                icon = YunxiaIcons.Video, title = "包含视频", checked = c.includeVideos, onCheckedChange = actions.onIncludeVideos,
            )

            SectionHeader("目录结构")
            ChoiceChipRow(
                LayoutChoices.map { it.second }, LayoutChoices.indexOfFirst { it.first == c.layout }.coerceAtLeast(0),
                { actions.onLayout(LayoutChoices[it].first) },
            )
            Hint("例如 " + layoutExample(c.layout, c.location?.prefix ?: defaultBackupFolder(deviceModel), nowMillis))

            SectionHeader("存储类型")
            ChoiceChipRow(
                StorageChoices.map { it.second }, StorageChoices.indexOfFirst { it.first == c.storageClass }.coerceAtLeast(0),
                { actions.onStorageClass(StorageChoices[it].first) },
            )
            Hint(storageHint(c.storageClass))

            SectionHeader("备份条件")
            SwitchRow(
                icon = YunxiaIcons.Wifi, title = "只在 Wi-Fi 下备份", checked = c.wifiOnly, onCheckedChange = actions.onWifiOnly,
                subtitle = if (c.wifiOnly) null else "会使用手机流量，可能产生流量费用",
            )
            SwitchRow(
                icon = YunxiaIcons.Clock, title = "只在充电时备份", checked = c.chargingOnly, onCheckedChange = actions.onChargingOnly,
                subtitle = "电量低时会自动暂停",
            )

            Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "备份产生的 OSS 费用由你的阿里云账号支付。备份只会上传，不会删除手机或云端的任何文件。",
                    style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
                )
                Text(pendingFooter(s), style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
            }
        }
    }
}

internal fun targetSubtitle(config: BackupConfig, accountName: String?): String {
    val location = config.location
    return if (location == null || config.accountId == null) "未设置，点这里选择"
    else listOfNotNull(accountName, location.bucket.name + "/" + location.prefix).joinToString(" · ")
}

@Composable
private fun Hint(text: String) {
    Text(
        text, Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
    )
}

// ---------- Status card ----------

@Composable
private fun StatusCard(
    state: BackupState,
    status: BackupStatus,
    config: BackupConfig,
    nowMillis: Long,
    onButton: (BackupButton) -> Unit,
) {
    val c = YunxiaTheme.colors
    val m = MaterialTheme.colorScheme
    val (bg, fg) = when (state) {
        BackupState.NeedsAttention, BackupState.NeedsPermission -> m.errorContainer to m.onErrorContainer
        BackupState.Idle -> c.successContainer to c.onSuccessContainer
        else -> m.surfaceContainer to m.onSurface
    }
    val button = primaryButton(state)
    val progress = if (state == BackupState.Running && status.runTotal > 0) status.runDone.toFloat() / status.runTotal else null
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(24.dp)).background(bg).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(
                when (state) {
                    BackupState.Idle -> YunxiaIcons.CheckCircle
                    BackupState.NeedsAttention, BackupState.NeedsPermission -> YunxiaIcons.Warning
                    BackupState.Paused -> YunxiaIcons.Pause
                    else -> YunxiaIcons.Camera
                },
                null, Modifier.size(40.dp), tint = fg,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(statusHeadline(state, status), style = MaterialTheme.typography.headlineSmall, color = fg)
                statusDetail(state, status, config)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = fg)
                }
                if (state != BackupState.Off) lastCompletedLine(status, nowMillis)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = fg)
                }
            }
        }
        if (progress != null) {
            TransferProgressBar(
                progress,
                Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) },
            )
        }
        if (button != null) {
            val icon = when (button) {
                BackupButton.BackupNow -> YunxiaIcons.Upload
                BackupButton.Pause -> YunxiaIcons.Pause
                BackupButton.Resume -> YunxiaIcons.Play
            }
            val content: @Composable () -> Unit = {
                Icon(icon, null, Modifier.size(18.dp))
                Text(button.label, Modifier.padding(start = 8.dp))
            }
            if (button == BackupButton.Pause) {
                OutlinedButton(onClick = { onButton(button) }, modifier = Modifier.heightIn(min = 48.dp)) { content() }
            } else {
                Button(onClick = { onButton(button) }, modifier = Modifier.heightIn(min = 48.dp)) { content() }
            }
        }
    }
}

// ---------- Problem cards ----------

/** One thing the user can fix. */
internal sealed interface Problem {
    data class Media(val access: MediaAccess, val askedBefore: Boolean) : Problem
    data object Location : Problem
    data class Attention(val error: app.yunxia.core.data.UiError) : Problem
    data class Failures(val count: Int) : Problem
    data object AccountMissing : Problem
}

/** Problems to show, most blocking first; empty when everything is fine. */
internal fun problemsOf(state: BackupUiState, permission: PermissionUi, shown: BackupState, sdk: Int): List<Problem> = buildList {
    val s = state.status
    if (state.accountMissing) add(Problem.AccountMissing)
    val mediaGap = when {
        permission.media != MediaAccess.Full -> permission.media
        s.partialMediaAccess -> MediaAccess.Selected
        shown == BackupState.NeedsPermission -> MediaAccess.None
        else -> null
    }
    if (mediaGap != null && (state.config.enabled || state.config.configured)) {
        add(Problem.Media(mediaGap, permission.mediaAsked))
    }
    // Off can carry why the data layer turned backup off (its target account was deleted): say so and
    // ask for a new target, as the spec requires. The account itself is already gone from the config then.
    if (shown == BackupState.NeedsAttention || (shown == BackupState.Off && !state.accountMissing)) {
        s.error?.let { add(Problem.Attention(it)) }
    }
    if (state.config.enabled && locationPermission(sdk) != null && (s.locationRedacted || !permission.locationGranted)) add(Problem.Location)
    if (s.failedCount > 0) add(Problem.Failures(s.failedCount))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProblemCards(
    state: BackupUiState,
    permission: PermissionUi,
    shown: BackupState,
    actions: BackupActions,
    sdk: Int,
) {
    problemsOf(state, permission, shown, sdk).forEach { problem ->
        when (problem) {
            Problem.AccountMissing -> InfoBanner(
                YunxiaIcons.Warning, "之前选的账号已删除，备份已关闭。请重新选择备份位置后再开启。",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), BadgeTone.Warning,
            )
            is Problem.Media -> ProblemCard(
                title = when (problem.access) {
                    MediaAccess.Selected -> "只允许了部分照片"
                    MediaAccess.NoVideos -> "没有允许读取视频"
                    else -> "需要照片权限"
                },
                message = when (problem.access) {
                    MediaAccess.Selected -> "现在只能备份你在系统里选中的照片，其他照片不会备份。"
                    MediaAccess.NoVideos -> "视频不会备份。允许读取视频后，才能备份视频。"
                    else -> "允许读取照片和视频后才能备份。云匣只上传你选中的相册，不会修改或删除任何照片。"
                },
            ) {
                Button(onClick = actions.onMediaPermission, Modifier.heightIn(min = 48.dp)) {
                    Text(mediaActionLabel(problem.access, problem.askedBefore))
                }
            }
            Problem.Location -> ProblemCard(
                title = "照片中的拍摄地点不会被保留",
                message = "没有「访问照片位置信息」权限时，备份的照片会丢失拍摄地点。允许后，新备份的照片会保留原有的位置。",
                tone = BadgeTone.Warning,
            ) {
                Button(onClick = actions.onLocationPermission, Modifier.heightIn(min = 48.dp)) {
                    Text(if (permission.locationAsked) "去系统设置里允许" else "允许访问拍摄地点")
                }
            }
            is Problem.Attention -> ProblemCard(
                title = problem.error.title, message = problem.error.message, code = problem.error.code,
            ) {
                problem.error.suggestedPolicy?.let { policy ->
                    OutlinedButton(onClick = { actions.onCopyPolicy(policy) }, Modifier.heightIn(min = 48.dp)) {
                        Icon(YunxiaIcons.Copy, null, Modifier.size(18.dp))
                        Text("复制权限策略", Modifier.padding(start = 8.dp))
                    }
                }
            }
            is Problem.Failures -> ProblemCard(
                title = "${problem.count} 个文件失败",
                message = "其他文件不受影响。可以看看原因，也可以全部重试。",
                tone = BadgeTone.Warning,
            ) {
                OutlinedButton(onClick = actions.onShowFailures, Modifier.heightIn(min = 48.dp)) { Text("查看") }
            }
        }
    }
}

internal fun mediaActionLabel(access: MediaAccess, askedBefore: Boolean): String = when {
    askedBefore -> "去系统设置里允许"
    access == MediaAccess.Selected -> "允许全部照片"
    access == MediaAccess.NoVideos -> "允许读取视频"
    else -> "允许读取照片"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProblemCard(
    title: String,
    message: String,
    code: String? = null,
    tone: BadgeTone = BadgeTone.Error,
    actions: @Composable () -> Unit = {},
) {
    val m = MaterialTheme.colorScheme
    val c = YunxiaTheme.colors
    val (bg, fg) = if (tone == BadgeTone.Error) m.errorContainer to m.onErrorContainer else c.warningContainer to c.onWarningContainer
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(20.dp), color = bg, contentColor = fg,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Icon(YunxiaIcons.Warning, null, Modifier.size(24.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(message, style = MaterialTheme.typography.bodyMedium)
                    code?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                actions()
            }
        }
    }
}
