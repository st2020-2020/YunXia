package app.yunxia.feature.security

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityFinding
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.SecurityReport
import app.yunxia.core.data.UiError
import app.yunxia.core.designsystem.component.BadgeTone
import app.yunxia.core.designsystem.component.ConfirmDialog
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.component.StatusBadge
import app.yunxia.core.designsystem.component.TransferProgressBar
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.format.formatShortDate
import app.yunxia.core.designsystem.format.regionDisplayName
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.RefererConfig

internal class SecurityActions(
    val onBack: () -> Unit = {},
    val onRecheck: () -> Unit = {},
    val onApplyFix: (SecurityFinding, RefererConfig?) -> Unit = { _, _ -> },
    val onOpenUrl: (String) -> Unit = {},
    val onCopyPolicy: (String) -> Unit = {},
)

/** Stateless checkup page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SecurityContent(
    state: SecurityUiState,
    actions: SecurityActions,
    snackbarHostState: SnackbarHostState,
    nowMillis: Long = System.currentTimeMillis(),
) {
    var confirming by remember { mutableStateOf<SecurityFinding?>(null) }
    var editing by remember { mutableStateOf<SecurityFinding?>(null) }
    /** An edited whitelist waiting for its confirmation (every fix is confirmed, the editor's too). */
    var savingReferer by remember { mutableStateOf<Pair<SecurityFinding, RefererConfig>?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("存储安全体检") },
                navigationIcon = { IconButton(actions.onBack) { Icon(YunxiaIcons.Back, "返回") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        val report = state.report
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                report != null -> PullToRefreshBox(
                    isRefreshing = state.running, onRefresh = actions.onRecheck, modifier = Modifier.fillMaxSize(),
                ) {
                    ReportList(
                        state, report, actions, nowMillis,
                        onFix = { f ->
                            val fix = f.fix
                            if (fix is SecurityFix.EditReferer) editing = f else confirming = f
                        },
                    )
                }
                state.running -> RunningBody(state.progress)
                state.error != null -> ErrorPanel(
                    title = state.error.title,
                    message = state.error.message,
                    modifier = Modifier.fillMaxSize(),
                    icon = YunxiaIcons.Warning,
                    code = state.error.code,
                    requestId = state.error.requestId,
                    codeBlock = state.error.suggestedPolicy,
                    primaryAction = YxAction("重试", actions.onRecheck),
                )
                else -> EmptyState(
                    YunxiaIcons.Shield, "还没有体检过", "检查账号和所有 Bucket 的安全设置，只读取配置，不会修改任何内容。",
                    Modifier.fillMaxSize(), YxAction("开始体检", actions.onRecheck),
                )
            }
        }
    }

    confirming?.let { finding ->
        val p = finding.fix?.presentation()
        if (p == null) {
            confirming = null
        } else {
            ConfirmDialog(
                title = p.dialogTitle,
                message = finding.confirmMessage(),
                confirmText = p.confirmLabel,
                icon = if (p.destructive) YunxiaIcons.Warning else YunxiaIcons.Shield,
                destructive = p.destructive,
                onConfirm = { confirming = null; actions.onApplyFix(finding, null) },
                onDismiss = { confirming = null },
            )
        }
    }
    editing?.let { finding ->
        val fix = finding.fix as? SecurityFix.EditReferer
        if (fix == null) {
            editing = null
        } else {
            RefererEditorSheet(
                current = fix.current,
                onSave = { edited -> editing = null; savingReferer = finding to edited },
                onDismiss = { editing = null },
            )
        }
    }
    savingReferer?.let { (finding, edited) ->
        val p = (finding.fix as? SecurityFix.EditReferer)?.presentation()
        if (p == null) {
            savingReferer = null
        } else {
            ConfirmDialog(
                title = "保存防盗链白名单？",
                message = finding.confirmMessage(),
                confirmText = p.confirmLabel,
                icon = YunxiaIcons.Shield,
                destructive = p.destructive,
                onConfirm = { savingReferer = null; actions.onApplyFix(finding, edited) },
                // Back to the editor with what was typed, instead of losing it.
                onDismiss = { savingReferer = null; editing = finding.copy(fix = SecurityFix.EditReferer(edited)) },
            )
        }
    }
}

@Composable
private fun rememberKeySet(): SnapshotStateList<String> = rememberSaveable(
    saver = listSaver(save = { it.toList() }, restore = { it.toMutableStateList() }),
) { mutableListOf<String>().toMutableStateList() }

private fun SnapshotStateList<String>.toggle(key: String) {
    if (!remove(key)) add(key)
}

@Composable
private fun ReportList(
    state: SecurityUiState,
    report: SecurityReport,
    actions: SecurityActions,
    nowMillis: Long,
    onFix: (SecurityFinding) -> Unit,
) {
    val groups = remember(report) { groupReport(report, ::regionDisplayName) }
    val expanded = rememberKeySet()
    val passedShown = rememberKeySet()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
        if (state.running) item("running") { ProgressCard(state.progress) }
        state.error?.let { error ->
            item("error") {
                InfoBanner(
                    YunxiaIcons.Warning, "${error.title}：${error.message}",
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp), BadgeTone.Error,
                    YxAction("重试", actions.onRecheck),
                )
            }
        }
        item("summary") { SummaryCard(report, state.running, nowMillis, actions.onRecheck) }
        groups.forEach { g ->
            item("h-${g.key}") { GroupHeader(g) }
            items(g.risks, key = { "f-${g.key}-${it.key()}" }) { f ->
                FindingRow(f, state, f.key() in expanded, { expanded.toggle(f.key()) }, actions, onFix)
            }
            if (g.passed.isNotEmpty()) {
                val open = g.key in passedShown
                item("p-${g.key}") { PassedFold(g.passed.size, open) { passedShown.toggle(g.key) } }
                if (open) {
                    items(g.passed, key = { "f-${g.key}-${it.key()}" }) { f ->
                        FindingRow(f, state, f.key() in expanded, { expanded.toggle(f.key()) }, actions, onFix)
                    }
                }
            }
        }
    }
}

// ---------- Running / progress ----------

@Composable
private fun RunningBody(progress: Float) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(YunxiaIcons.Shield, null, Modifier.size(40.dp))
        Text("正在体检", style = MaterialTheme.typography.titleMedium)
        TransferProgressBar(progress)
        Text(progressText(progress), style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText, textAlign = TextAlign.Center)
        Text("只读取配置，不会修改任何内容", style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
    }
}

@Composable
private fun ProgressCard(progress: Float) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(progressText(progress), style = MaterialTheme.typography.bodyMedium)
        TransferProgressBar(progress)
    }
}

// ---------- Summary ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryCard(report: SecurityReport, running: Boolean, nowMillis: Long, onRecheck: () -> Unit) {
    val verdict = remember(report) { verdictOf(report) }
    val c = YunxiaTheme.colors
    val m = MaterialTheme.colorScheme
    val (bg, fg) = when (verdict.kind) {
        VerdictKind.Risky -> m.errorContainer to m.onErrorContainer
        VerdictKind.Advice, VerdictKind.Incomplete -> c.warningContainer to c.onWarningContainer
        VerdictKind.Clean -> c.successContainer to c.onSuccessContainer
    }
    val accent = when (verdict.kind) {
        VerdictKind.Risky -> c.riskHigh
        VerdictKind.Advice, VerdictKind.Incomplete -> c.riskMedium
        VerdictKind.Clean -> c.riskOk
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(24.dp)).background(bg).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(YunxiaIcons.Shield, null, tint = accent, modifier = Modifier.size(40.dp))
            Column(Modifier.weight(1f)) {
                Text(verdict.headline, style = MaterialTheme.typography.titleLarge, color = accent)
                Text(
                    "${formatShortDate(report.checkedAtMillis, nowMillis)} 体检 · ${report.buckets.size} 个 Bucket",
                    style = MaterialTheme.typography.bodyMedium, color = fg,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            countsOf(report).forEach { StatusBadge("${it.level.label()} ${it.count}", it.level.tone()) }
        }
        Button(onClick = onRecheck, enabled = !running, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(YunxiaIcons.Refresh, null, Modifier.size(18.dp))
            Text(if (running) "正在体检…" else "重新体检", Modifier.padding(start = 8.dp))
        }
    }
}

// ---------- Groups & rows ----------

@Composable
private fun GroupHeader(g: FindingGroup) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 24.dp, end = 24.dp, top = 8.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (g.isAccount) YunxiaIcons.Key else YunxiaIcons.Bucket, null, Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(g.title, style = MaterialTheme.typography.titleMedium)
            g.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText) }
        }
    }
}

@Composable
private fun PassedFold(count: Int, open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClickLabel = if (open) "收起正常项" else "展开正常项", role = Role.Button, onClick = onToggle)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(YunxiaIcons.CheckCircle, null, tint = YunxiaTheme.colors.success, modifier = Modifier.size(24.dp))
        Text("另有 $count 项正常", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
        Icon(if (open) YunxiaIcons.ChevronDown else YunxiaIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
    }
}

internal fun RiskLevel.tone(): BadgeTone = when (this) {
    RiskLevel.High -> BadgeTone.Error
    RiskLevel.Medium -> BadgeTone.Warning
    RiskLevel.Low -> BadgeTone.Archive
    RiskLevel.Info, RiskLevel.Unknown -> BadgeTone.Neutral
    RiskLevel.Passed -> BadgeTone.Success
}

private fun RiskLevel.icon(): ImageVector = when (this) {
    RiskLevel.High, RiskLevel.Medium -> YunxiaIcons.Warning
    RiskLevel.Low, RiskLevel.Info -> YunxiaIcons.Info
    RiskLevel.Unknown -> YunxiaIcons.Lock
    RiskLevel.Passed -> YunxiaIcons.CheckCircle
}

@Composable
private fun RiskLevel.tint(): Color = when (this) {
    RiskLevel.High -> YunxiaTheme.colors.riskHigh
    RiskLevel.Medium, RiskLevel.Low -> YunxiaTheme.colors.riskMedium
    RiskLevel.Passed -> YunxiaTheme.colors.riskOk
    RiskLevel.Info, RiskLevel.Unknown -> MaterialTheme.colorScheme.onSurface
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindingRow(
    finding: SecurityFinding,
    state: SecurityUiState,
    expanded: Boolean,
    onToggle: () -> Unit,
    actions: SecurityActions,
    onFix: (SecurityFinding) -> Unit,
) {
    val key = finding.key()
    val fixing = key in state.fixing
    val fixError = state.fixErrors[key]
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .clickable(onClickLabel = if (expanded) "收起详情" else "展开详情", role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(finding.level.icon(), null, tint = finding.level.tint(), modifier = Modifier.size(24.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusBadge(finding.level.label(), finding.level.tone())
                Text(finding.title, style = MaterialTheme.typography.bodyLarge)
            }
            Icon(
                if (expanded) YunxiaIcons.ChevronDown else YunxiaIcons.ChevronRight, null,
                tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp),
            )
        }
        AnimatedVisibility(expanded) {
            Column(
                Modifier.fillMaxWidth().padding(start = 64.dp, end = 24.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(finding.detail, style = MaterialTheme.typography.bodyMedium)
                finding.advice?.let {
                    Text("怎么修复", style = MaterialTheme.typography.labelMedium, color = YunxiaTheme.colors.mutedText)
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
                finding.error?.let { ErrorText(it) }
                fixError?.let {
                    InfoBanner(YunxiaIcons.Warning, "${it.title}：${it.message}", tone = BadgeTone.Error)
                    it.code?.let { code -> Text(code, style = MaterialTheme.typography.labelSmall, color = YunxiaTheme.colors.mutedText) }
                }
                val policy = fixError?.suggestedPolicy ?: finding.error?.suggestedPolicy
                val canFix = finding.isFixable
                if (canFix || finding.consoleUrl != null || policy != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (canFix) {
                            Button(onClick = { onFix(finding) }, enabled = !fixing, modifier = Modifier.heightIn(min = 48.dp)) {
                                if (fixing) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("正在修复…", Modifier.padding(start = 8.dp))
                                } else {
                                    Text(finding.fix?.presentation()?.buttonLabel ?: "一键修复")
                                }
                            }
                        }
                        finding.consoleUrl?.let { url ->
                            OutlinedButton(onClick = { actions.onOpenUrl(url) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(YunxiaIcons.ExternalLink, null, Modifier.size(18.dp))
                                Text("去控制台", Modifier.padding(start = 8.dp))
                            }
                        }
                        if (policy != null) {
                            OutlinedButton(onClick = { actions.onCopyPolicy(policy) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(YunxiaIcons.Copy, null, Modifier.size(18.dp))
                                Text("复制权限策略", Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorText(error: UiError) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(error.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        Text(error.message, style = MaterialTheme.typography.bodyMedium)
        error.code?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = YunxiaTheme.colors.mutedText) }
    }
}

