package app.yunxia.feature.upload

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.NamingRule
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.designsystem.component.Breadcrumbs
import app.yunxia.core.designsystem.component.ChoiceChipRow
import app.yunxia.core.designsystem.component.EmptyState
import app.yunxia.core.designsystem.component.ErrorPanel
import app.yunxia.core.designsystem.component.InfoBanner
import app.yunxia.core.designsystem.component.SectionHeader
import app.yunxia.core.designsystem.component.SettingsRow
import app.yunxia.core.designsystem.component.SkeletonRow
import app.yunxia.core.designsystem.component.SwitchRow
import app.yunxia.core.designsystem.component.YxAction
import app.yunxia.core.designsystem.format.regionDisplayName
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.BucketRef

private val NamingChoices = listOf(NamingRule.Timestamp to "时间戳", NamingRule.Random to "随机名", NamingRule.Keep to "保持原名")
private val LinkChoices: List<Pair<LinkFormat?, String>> =
    listOf(LinkFormat.Markdown to "Markdown", LinkFormat.Url to "链接", LinkFormat.Html to "HTML", null to "不复制")

/** What the 「截图上传」 section shows about the photo permission. */
internal data class PhotoPermissionUi(
    val access: PhotoAccess,
    /** The system dialog was already shown once on this page, so asking again may do nothing. */
    val askedBefore: Boolean,
    val sdk: Int = Build.VERSION.SDK_INT,
)

internal fun photoStatusText(ui: PhotoPermissionUi): String = when (ui.access) {
    PhotoAccess.Full -> "已允许读取照片，上传截图时可以找到最新的一张。"
    PhotoAccess.Partial -> "目前只允许了部分照片，可能找不到最新截图。"
    PhotoAccess.None ->
        if (ui.sdk >= 34) "需要读取照片才能找到最新截图。系统询问时请选「允许全部照片」，选「仅允许部分照片」时可能找不到最新截图。"
        else "需要读取照片才能找到最新截图。云匣只会查找最新的一张，不会上传其他照片。"
}

/** Null when nothing is left to grant. */
internal fun photoActionLabel(ui: PhotoPermissionUi): String? = when {
    ui.access == PhotoAccess.Full -> null
    ui.askedBefore -> "去系统设置里允许"
    ui.access == PhotoAccess.Partial -> "允许全部照片"
    else -> "允许读取照片"
}

/** Quick-upload defaults: target folder, naming, link format, compression and the screenshot entry points. */
@Composable
fun QuickUploadSettingsScreen(onBack: () -> Unit) {
    val graph = LocalDataGraph.current
    val context = LocalContext.current
    val vm = viewModel { QuickUploadViewModel(graph.settings, graph.accounts) }
    val state by vm.state.collectAsStateWithLifecycle()
    val vaults by graph.vaults.vaults.collectAsStateWithLifecycle()
    val active by graph.accounts.current.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf(false) }
    var access by remember { mutableStateOf(context.photoAccess()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    // The user may change the permission in system settings and come back.
    LifecycleResumeEffect(Unit) {
        access = context.photoAccess()
        onPauseOrDispose { }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = context.photoAccess()
        asked = true
    }
    val photos = PhotoPermissionUi(access, asked)
    QuickUploadSettingsContent(
        state = state,
        photos = photos,
        vaultWarning = locationInVault(vaults, active?.id, state.settings.accountId, state.settings.location),
        onBack = onBack,
        onPickTarget = { picking = true },
        onNaming = vm::setNaming,
        onLinkFormat = vm::setLinkFormat,
        onCompress = vm::setCompress,
        onPhotoAction = {
            if (asked) context.openAppSettings() else request.launch(photoPermissions(Build.VERSION.SDK_INT))
        },
    )
    if (picking) {
        TargetPickerDialog(
            accounts = state.accounts,
            initialAccountId = state.settings.accountId,
            initialLocation = state.settings.location,
            vaults = vaults, activeAccountId = active?.id,
            onPick = { id, location ->
                vm.setTarget(id, location)
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

private fun Context.openAppSettings() {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

@Composable
internal fun QuickUploadSettingsContent(
    state: QuickUploadUiState,
    photos: PhotoPermissionUi,
    onBack: () -> Unit,
    onPickTarget: () -> Unit,
    onNaming: (NamingRule) -> Unit,
    onLinkFormat: (LinkFormat?) -> Unit,
    onCompress: (Boolean) -> Unit,
    onPhotoAction: () -> Unit,
    vaultWarning: Boolean = false,
) {
    val s = state.settings
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).systemBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) { Icon(YunxiaIcons.Back, "返回") }
            Text("快速上传", style = MaterialTheme.typography.titleLarge)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text(
                "传一张图，拿到链接。从分享菜单选「快传到云匣」、点快捷开关或桌面快捷方式，都会直接传到下面的位置，不用再选。",
                Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
            )
            if (!s.configured || state.accountMissing) {
                InfoBanner(
                    YunxiaIcons.Info,
                    if (state.accountMissing) "之前选的账号已删除，请重新选择上传位置。"
                    else "还没有设置上传位置。设置好后，请回到分享菜单或快捷开关再试一次。",
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            if (vaultWarning) InfoBanner(
                YunxiaIcons.Warning, QUICK_UPLOAD_VAULT_WARNING,
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            SectionHeader("上传位置")
            SettingsRow(
                YunxiaIcons.Folder, "默认位置", onPickTarget,
                subtitle = quickTargetSubtitle(s, state.accountName),
            )

            SectionHeader("文件命名")
            ChoiceChipRow(
                NamingChoices.map { it.second }, NamingChoices.indexOfFirst { it.first == s.naming }.coerceAtLeast(0),
                { onNaming(NamingChoices[it].first) },
            )
            Text(
                "时间戳形如 20261216-211403.png，重名时会自动加编号，不会覆盖已有文件。",
                Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
            )

            SectionHeader("上传完成后复制")
            ChoiceChipRow(
                LinkChoices.map { it.second }, LinkChoices.indexOfFirst { it.first == s.linkFormat }.coerceAtLeast(0),
                { onLinkFormat(LinkChoices[it].first) },
            )
            Text(
                "一次传多个文件时，每个链接占一行。",
                Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText,
            )
            SwitchRow(
                icon = YunxiaIcons.Image, title = "上传前压缩图片", checked = s.compressImages,
                onCheckedChange = onCompress, subtitle = "压缩后再上传，节省流量；手机里的原图不受影响",
            )

            SectionHeader("截图上传")
            Text(
                "把「上传截图」放进快捷开关：下拉通知栏，点编辑（铅笔图标），把「上传截图」拖到上面。" +
                    "之后点一下它，确认缩略图，再点「上传」。长按云匣桌面图标，也能看到「上传最新截图」。",
                Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
            )
            Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Icon(
                        if (photos.access == PhotoAccess.Full) YunxiaIcons.CheckCircle else YunxiaIcons.Photo, null,
                        tint = if (photos.access == PhotoAccess.Full) YunxiaTheme.colors.success else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(photoStatusText(photos), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
                photoActionLabel(photos)?.let { label ->
                    OutlinedButton(onClick = onPhotoAction) { Text(label) }
                }
            }

            SectionHeader("关于应用锁")
            Text(
                "快速上传只往云端写入文件，不会读取云端内容，所以开启应用锁时也能使用。",
                Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
            )
        }
    }
}

internal fun quickTargetSubtitle(s: QuickUploadSettings, accountName: String?): String {
    val location = s.location
    return if (location == null || !s.configured) "未设置，点这里选择"
    else listOfNotNull(accountName, quickTargetLabel(location)).joinToString(" · ")
}

// ---------- Target picker dialog ----------

@Composable
internal fun TargetPickerDialog(
    accounts: List<app.yunxia.core.data.Account>,
    initialAccountId: String?,
    initialLocation: Location?,
    onPick: (accountId: String, Location) -> Unit,
    onDismiss: () -> Unit,
    vaults: List<app.yunxia.core.data.Vault> = emptyList(),
    activeAccountId: String? = null,
) {
    val graph = LocalDataGraph.current
    val vm: TargetPickerViewModel = viewModel(viewModelStoreOwner = rememberViewModelStoreOwner()) {
        TargetPickerViewModel(accounts, initialAccountId, initialLocation, graph.buckets, graph.objects)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    TargetPickerContent(
        state, vm::chooseAccount, vm::open, vm::up, vm::retry, vm::loadMore,
        onPick = { location -> state.accountId?.let { onPick(it, location) } },
        onDismiss = onDismiss,
        inVault = locationInVault(vaults, activeAccountId, state.accountId, state.location),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TargetPickerContent(
    state: TargetPickerState,
    onAccount: (String) -> Unit = {},
    onOpen: (Location) -> Unit = {},
    onUp: () -> Unit = {},
    onRetry: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onPick: (Location) -> Unit = {},
    onDismiss: () -> Unit = {},
    inVault: Boolean = false,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            val location = state.location
            Scaffold(
                containerColor = MaterialTheme.colorScheme.surface,
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                when {
                                    state.accountId == null -> "选择账号"
                                    location == null -> "选择空间"
                                    else -> "选择文件夹"
                                },
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        },
                        navigationIcon = {
                            if (state.canGoUp) IconButton(onClick = onUp) { Icon(YunxiaIcons.Back, "上一级") }
                            else IconButton(onClick = onDismiss) { Icon(YunxiaIcons.Close, "关闭") }
                        },
                        actions = { if (state.canGoUp) IconButton(onClick = onDismiss) { Icon(YunxiaIcons.Close, "关闭") } },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                    )
                },
                bottomBar = {
                    if (location != null) Surface(color = MaterialTheme.colorScheme.surface) {
                        Column(
                            Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                location.ossPath, style = YunxiaTheme.mono, color = YunxiaTheme.colors.mutedText,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (inVault) Text(
                                QUICK_UPLOAD_VAULT_REASON, color = YunxiaTheme.colors.mutedText,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Button(
                                onClick = { onPick(location) }, enabled = state.error == null && !inVault,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("选择此文件夹") }
                        }
                    }
                },
            ) { padding ->
                Column(Modifier.padding(padding).fillMaxSize()) {
                    if (location != null) {
                        val crumbs = location.crumbs
                        Breadcrumbs(
                            items = crumbs.mapIndexed { i, l -> if (i == 0) l.bucket.name else l.displayName },
                            onClick = { onOpen(crumbs[it]) },
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    TargetPickerList(state, onAccount, onOpen, onRetry, onLoadMore)
                }
            }
        }
    }
}

@Composable
private fun TargetPickerList(
    state: TargetPickerState,
    onAccount: (String) -> Unit,
    onOpen: (Location) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
) {
    val location = state.location
    when {
        state.accountId == null -> Column(Modifier.verticalScroll(rememberScrollState())) {
            state.accounts.forEach { SettingsRow(YunxiaIcons.Key, it.label(), { onAccount(it.id) }, subtitle = it.accessKeyIdMasked) }
        }
        state.loading -> SkeletonRow(count = 5)
        state.error != null -> ErrorPanel(
            title = state.error.title, message = state.error.message, code = state.error.code,
            requestId = state.error.requestId, icon = YunxiaIcons.Warning,
            primaryAction = YxAction("重试", onRetry),
        )
        location == null -> if (state.spaces.isEmpty()) {
            EmptyState(YunxiaIcons.Bucket, "没有可选的空间", "这个账号下没有 Bucket，请检查账号权限。")
        } else Column(Modifier.verticalScroll(rememberScrollState())) {
            state.spaces.forEach { space ->
                SettingsRow(
                    YunxiaIcons.Bucket, space.ref.name, { onOpen(Location(space.ref)) },
                    subtitle = regionDisplayName(space.ref.region),
                )
            }
        }
        state.folders.isEmpty() && !state.hasMore -> EmptyState(
            YunxiaIcons.Folder, "这里还没有子文件夹", "可以直接选择此文件夹，或返回上一级。",
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
        else -> Column(Modifier.verticalScroll(rememberScrollState())) {
            state.folders.forEach {
                if (it.encrypted) LockedFolderRow(it.name, QUICK_UPLOAD_VAULT_REASON)
                else SettingsRow(YunxiaIcons.Folder, it.name, { onOpen(it.location) })
            }
            if (state.hasMore) TextButton(
                onClick = onLoadMore, enabled = !state.loadingMore,
                modifier = Modifier.padding(horizontal = 16.dp),
            ) { Text(if (state.loadingMore) "正在加载…" else "加载更多") }
        }
    }
}

/** A folder that cannot be chosen: dimmed, with the reason underneath. */
@Composable
private fun LockedFolderRow(name: String, reason: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 8.dp).alpha(.6f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(YunxiaIcons.Lock, null, tint = MaterialTheme.colorScheme.onSurface)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(reason, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
        }
    }
}

// ---------- Previews ----------

private val PreviewState = QuickUploadUiState(
    QuickUploadSettings("a", Location(BucketRef("my-photos", "oss-cn-hangzhou"), "screenshots/")), accountName = "个人博客",
)

@Preview(showBackground = true, heightDp = 1100)
@Composable
private fun QuickUploadConfiguredPreview() = YunxiaTheme {
    QuickUploadSettingsContent(PreviewState, PhotoPermissionUi(PhotoAccess.Full, false, 34), {}, {}, {}, {}, {}, {})
}

@Preview(showBackground = true, heightDp = 1100)
@Composable
private fun QuickUploadUnsetDarkPreview() = YunxiaTheme(darkTheme = true) {
    QuickUploadSettingsContent(
        QuickUploadUiState(), PhotoPermissionUi(PhotoAccess.Partial, false, 34), {}, {}, {}, {}, {}, {},
    )
}
