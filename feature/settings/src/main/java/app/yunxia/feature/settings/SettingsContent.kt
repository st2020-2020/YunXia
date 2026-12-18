package app.yunxia.feature.settings

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.Account
import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.CredentialType
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.ShareExpiry
import app.yunxia.core.data.SortField
import app.yunxia.core.data.SortOrder
import app.yunxia.core.data.ThemeMode
import app.yunxia.core.designsystem.component.AvatarInitial
import app.yunxia.core.designsystem.component.GalleryHeader
import app.yunxia.core.designsystem.component.KeyValueRow
import app.yunxia.core.designsystem.component.SectionHeader
import app.yunxia.core.designsystem.component.SettingsRow
import app.yunxia.core.designsystem.component.SwitchRow
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.EndpointMode

/** Why 指纹解锁 cannot be offered, or null when the device can authenticate. */
internal fun biometricUnavailableReason(canAuthenticateResult: Int): String? = when (canAuthenticateResult) {
    BiometricManager.BIOMETRIC_SUCCESS -> null
    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "请先在系统设置里录入指纹或面容"
    BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "此设备不支持指纹或面容识别"
    BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "指纹传感器暂时不可用，请稍后再试"
    else -> "当前无法使用指纹或面容识别"
}

private fun Context.biometricReason(): String? =
    biometricUnavailableReason(BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK))

private fun Context.versionName(): String = try {
    packageManager.getPackageInfo(packageName, 0).versionName ?: "—"
} catch (e: Exception) {
    "—"
}

private val SortOptions = listOf(
    Option(SortOrder(SortField.Name, true), "名称升序"),
    Option(SortOrder(SortField.Name, false), "名称降序"),
    Option(SortOrder(SortField.Modified, false), "最近修改"),
    Option(SortOrder(SortField.Modified, true), "最早修改"),
    Option(SortOrder(SortField.Size, false), "从大到小"),
    Option(SortOrder(SortField.Size, true), "从小到大"),
)

private enum class Dialog { Sort, AutoLock, WifiThreshold, Concurrent, DownloadConfirm, ShareExpiry, LinkFormat, Domain, Theme, Licenses }

/** Stateless settings page. [biometricUnavailableReason] non-null disables the 指纹解锁 switch. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsContent(
    state: SettingsUiState,
    biometricUnavailableReason: String?,
    dynamicColorSupported: Boolean,
    versionName: String,
    onManageAccounts: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    shortcuts: SettingsShortcuts = SettingsShortcuts(),
) {
    val s = state.settings
    var dialog by remember { mutableStateOf<Dialog?>(null) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        GalleryHeader("设置", Modifier.statusBarsPadding()) {
            shortcuts.updateHint?.let { hint ->
                TextButton(onClick = shortcuts.onAppUpdate) { Text(hint) }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader("账号与空间")
            AccountCard(state, onManageAccounts)
            SettingsRow(YunxiaIcons.Bucket, "当前空间", shortcuts.onSpace, value = shortcuts.space ?: "选择空间")

            SectionHeader("浏览与阅读")
            SettingsRow(YunxiaIcons.Search, "搜索与最近访问", shortcuts.onSearch)
            SettingsRow(YunxiaIcons.Shield, "本机记录", shortcuts.onManageHistory,
                value = if (shortcuts.historyEnabled) "记录中" else "已暂停")
            SettingsRow(YunxiaIcons.Sort, "文件排列", { dialog = Dialog.Sort }, value = SortOptions.labelOf(s.sortOrder))
            SettingsRow(YunxiaIcons.Settings, "主题", { dialog = Dialog.Theme }, value = ThemeOptions.labelOf(s.themeMode))
            if (dynamicColorSupported) {
                SwitchRow(YunxiaIcons.Star, "动态取色", checked = s.dynamicColor,
                    onCheckedChange = { v -> onUpdate { it.copy(dynamicColor = v) } }, subtitle = "强调色跟随系统壁纸")
            }

            SectionHeader("传输与分享")
            SettingsRow(YunxiaIcons.Upload, "上传文件", shortcuts.onUpload)
            SettingsRow(
                YunxiaIcons.Photo, "快速上传", shortcuts.onQuickUpload,
                subtitle = quickUploadSubtitle(s.quickUpload),
            )
            SettingsRow(
                YunxiaIcons.Camera, "相册备份", shortcuts.onBackup,
                subtitle = backupSubtitle(state.backupConfig, state.backupStatus),
            )
            SettingsRow(YunxiaIcons.Transfer, "传输记录", shortcuts.onTransfers)
            SettingsRow(YunxiaIcons.Share, "分享文件", shortcuts.onShare)

            SectionHeader("隐私与安全")
            Box {
                SettingsRow(
                    YunxiaIcons.Shield, "存储安全体检", shortcuts.onSecurityCheck,
                    subtitle = securitySubtitle(state.securityReport),
                )
                if (hasHighRisk(state.securityReport)) {
                    Box(
                        Modifier.align(Alignment.TopStart).padding(start = 42.dp, top = 16.dp).size(8.dp)
                            .background(MaterialTheme.colorScheme.error, CircleShape),
                    )
                }
            }
            SettingsRow(
                YunxiaIcons.Lock, "加密保险箱", shortcuts.onVaults,
                subtitle = vaultsSubtitle(state.vaults),
            )
            val bioUnavailable = biometricUnavailableReason != null
            SwitchRow(
                icon = YunxiaIcons.Fingerprint,
                title = "指纹解锁",
                subtitle = biometricUnavailableReason ?: "打开云匣时需要验证身份",
                checked = s.biometricLock && !bioUnavailable,
                onCheckedChange = { v -> if (!bioUnavailable) onUpdate { it.copy(biometricLock = v) } },
                enabled = !bioUnavailable,
            )
            SettingsRow(
                YunxiaIcons.Lock, "离开后自动锁定", { dialog = Dialog.AutoLock },
                value = AutoLockOptions.labelOf(s.autoLockMinutes, "${s.autoLockMinutes} 分钟"),
            )

            SectionHeader("传输偏好")
            SwitchRow(
                icon = YunxiaIcons.Wifi,
                title = "大文件只在 Wi-Fi 下载",
                subtitle = "超过 ${mbLabel(s.wifiOnlyThresholdMb)} 时等待 Wi-Fi",
                checked = s.bigDownloadWifiOnly,
                onCheckedChange = { v -> onUpdate { it.copy(bigDownloadWifiOnly = v) } },
            )
            SettingsRow(
                YunxiaIcons.Download, "大文件的大小界限", { dialog = Dialog.WifiThreshold },
                value = WifiThresholdOptions.labelOf(s.wifiOnlyThresholdMb, mbLabel(s.wifiOnlyThresholdMb)),
            )
            SettingsRow(
                YunxiaIcons.Transfer, "同时传输", { dialog = Dialog.Concurrent },
                value = "${s.concurrentTransfers} 个",
            )
            KeyValueRow("下载位置", "Download/云匣", mono = true)

            SectionHeader("流量与费用")
            SwitchRow(
                icon = YunxiaIcons.Image,
                title = "显示缩略图",
                subtitle = "通过 OSS 图片处理生成，每张约 10 KB 外网流量",
                checked = s.showThumbnails,
                onCheckedChange = { v -> onUpdate { it.copy(showThumbnails = v) } },
            )
            SettingsRow(
                YunxiaIcons.Info, "下载前提醒流量", { dialog = Dialog.DownloadConfirm },
                value = downloadConfirmLabel(s.downloadConfirmMb),
            )

            SectionHeader("分享偏好")
            SettingsRow(
                YunxiaIcons.Clock, "默认有效期", { dialog = Dialog.ShareExpiry },
                value = ShareExpiryOptions.labelOf(s.defaultShareExpiry),
            )
            SettingsRow(
                YunxiaIcons.Link, "默认格式", { dialog = Dialog.LinkFormat },
                value = LinkFormatOptions.labelOf(s.defaultLinkFormat),
            )
            SettingsRow(
                YunxiaIcons.Globe, "自定义域名", { dialog = Dialog.Domain },
                value = s.customDomain ?: "未设置",
            )

            SectionHeader("关于")
            SettingsRow(YunxiaIcons.Refresh, "应用更新", shortcuts.onAppUpdate, value = versionName)
            SettingsRow(YunxiaIcons.Doc, "开源许可", { dialog = Dialog.Licenses })
        }
    }

    when (dialog) {
        Dialog.Sort -> RadioDialog("文件排列", SortOptions, s.sortOrder, { order ->
            onUpdate { it.copy(sortOrder = order) }; dialog = null
        }, { dialog = null })
        Dialog.AutoLock -> RadioDialog("离开后自动锁定", AutoLockOptions, s.autoLockMinutes, { v ->
            onUpdate { it.copy(autoLockMinutes = v) }; dialog = null
        }, { dialog = null })
        Dialog.WifiThreshold -> RadioDialog("超过多大算大文件", WifiThresholdOptions, s.wifiOnlyThresholdMb, { v ->
            onUpdate { it.copy(wifiOnlyThresholdMb = v) }; dialog = null
        }, { dialog = null })
        Dialog.Concurrent -> RadioDialog("同时传输", ConcurrentOptions, s.concurrentTransfers, { v ->
            onUpdate { it.copy(concurrentTransfers = v) }; dialog = null
        }, { dialog = null })
        Dialog.DownloadConfirm -> RadioDialog("下载前提醒流量", DownloadConfirmOptions, s.downloadConfirmMb, { v ->
            onUpdate { it.copy(downloadConfirmMb = v) }; dialog = null
        }, { dialog = null })
        Dialog.ShareExpiry -> RadioDialog("默认有效期", ShareExpiryOptions, s.defaultShareExpiry, { v: ShareExpiry ->
            onUpdate { it.copy(defaultShareExpiry = v) }; dialog = null
        }, { dialog = null })
        Dialog.LinkFormat -> RadioDialog("默认格式", LinkFormatOptions, s.defaultLinkFormat, { v: LinkFormat ->
            onUpdate { it.copy(defaultLinkFormat = v) }; dialog = null
        }, { dialog = null })
        Dialog.Theme -> RadioDialog("主题", ThemeOptions, s.themeMode, { v: ThemeMode ->
            onUpdate { it.copy(themeMode = v) }; dialog = null
        }, { dialog = null })
        Dialog.Domain -> CustomDomainDialog(s.customDomain, { v ->
            onUpdate { it.copy(customDomain = v) }; dialog = null
        }, { dialog = null })
        Dialog.Licenses -> LicensesDialog { dialog = null }
        null -> Unit
    }
}

@Composable
private fun AccountCard(state: SettingsUiState, onManageAccounts: () -> Unit) {
    val current = state.currentAccount
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onManageAccounts).heightIn(min = 78.dp).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AvatarInitial(current?.displayName()?.take(1) ?: "?", current?.colorIndex ?: 0)
        Column(Modifier.weight(1f)) {
            Text(current?.displayName() ?: "账号管理", style = MaterialTheme.typography.titleMedium)
            Text(
                "切换或添加账号",
                style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
            )
        }
        Icon(YunxiaIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.outline)
    }
}

internal fun Account.displayName(): String = name.ifBlank { accessKeyIdMasked }

@androidx.compose.runtime.Composable
internal fun SettingsRoute(
    state: SettingsUiState,
    onManageAccounts: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    shortcuts: SettingsShortcuts,
) {
    val context = LocalContext.current
    val reason = remember(context) { context.biometricReason() }
    val version = remember(context) { context.versionName() }
    SettingsContent(
        state = state,
        biometricUnavailableReason = reason,
        dynamicColorSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
        versionName = version,
        onManageAccounts = onManageAccounts,
        onUpdate = onUpdate,
        shortcuts = shortcuts,
    )
}

internal val PreviewAccount = Account(
    id = "1", name = "个人博客", type = CredentialType.AccessKey, accessKeyIdMasked = "LTAI5t••••Kp3",
    manualBuckets = null, endpointMode = EndpointMode.Public, stsExpiresAtMillis = null, colorIndex = 0,
    createdAtMillis = 0,
)

@Preview(showBackground = true, heightDp = 1400)
@Composable
private fun SettingsPreview() = YunxiaTheme {
    SettingsContent(SettingsUiState(AppSettings(biometricLock = true), 2, PreviewAccount), null, true, "0.1.0", {}, {})
}

@Preview(showBackground = true, heightDp = 1400)
@Composable
private fun SettingsDarkNoBiometricPreview() = YunxiaTheme(darkTheme = true) {
    SettingsContent(
        SettingsUiState(AppSettings(downloadConfirmMb = NeverRemindMb), 1, PreviewAccount),
        "请先在系统设置里录入指纹或面容", false, "0.1.0", {}, {},
    )
}
