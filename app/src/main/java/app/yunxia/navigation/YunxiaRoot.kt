package app.yunxia.navigation

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.yunxia.core.data.CredentialType
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.designsystem.LocalAppChrome
import app.yunxia.core.oss.BucketRef
import app.yunxia.feature.browser.BrowserScreen
import app.yunxia.feature.browser.BucketsScreen
import app.yunxia.feature.browser.FolderPickerDialog
import app.yunxia.feature.browser.LocalOpenTransfers
import app.yunxia.feature.browser.ShareLinkScreen
import app.yunxia.feature.onboarding.AddAccountScreen
import app.yunxia.feature.onboarding.WelcomeScreen
import app.yunxia.feature.preview.PreviewScreen
import app.yunxia.feature.backup.BackupScreen
import app.yunxia.feature.security.SecurityCheckScreen
import app.yunxia.feature.vault.VaultCreateScreen
import app.yunxia.feature.vault.VaultOpenExistingScreen
import app.yunxia.feature.vault.VaultSettingsScreen
import app.yunxia.feature.settings.AccountsScreen
import app.yunxia.feature.settings.HistoryScreen
import app.yunxia.feature.settings.SettingsScreen
import app.yunxia.feature.settings.SettingsShortcuts
import app.yunxia.feature.transfer.TransfersScreen
import app.yunxia.feature.upload.QuickUploadSettingsScreen
import app.yunxia.feature.upload.UploadDestination
import app.yunxia.feature.upload.UploadSheet
import app.yunxia.feature.upload.defaultUploadDestination
import app.yunxia.quick.ClipboardImageOffer
import app.yunxia.quick.QuickOutcome
import app.yunxia.quick.runQuickUpload
import app.yunxia.quick.message
import app.yunxia.update.AppUpdates
import app.yunxia.update.UpdateScreen

@Composable
internal fun YunxiaRoot(
    upload: UploadCoordinator,
    uploadOwner: ViewModelStoreOwner,
    updates: AppUpdates,
    openUpdate: Boolean,
    requests: ExternalRequests,
    clipboard: ClipboardImageOffer,
    updateOpened: () -> Unit,
) {
    val graph = LocalDataGraph.current
    val chrome = LocalAppChrome.current
    val current by graph.accounts.current.collectAsStateWithLifecycle()
    val accountId = current?.id
    val nav = key(accountId) { rememberNavController() }
    val startDestination: Any = if (accountId != null) BucketsRoute else WelcomeRoute
    val backStack by nav.currentBackStackEntryAsState()
    val destination = backStack?.destination
    val browser = backStack?.takeIf { destination?.hasRoute(BrowserRoute::class) == true }?.toRoute<BrowserRoute>()
    val spaces by graph.buckets.buckets.collectAsStateWithLifecycle()
    val visits = accountId?.let { id ->
        remember(id) { graph.history.observe(id) }.collectAsStateWithLifecycle().value
    }
    val tasks = key(accountId) {
        graph.transfers.tasks.collectAsStateWithLifecycle(initialValue = emptyList()).value
    }
    val activeTransfers = tasks.count { it.status in listOf(
        TransferStatus.Running, TransferStatus.Queued, TransferStatus.WaitingForNetwork, TransferStatus.WaitingForWifi,
    ) }
    val failedTransfers = tasks.count { it.status == TransferStatus.Failed }

    var openSwitcher by rememberSaveable(accountId) { mutableStateOf(false) }
    val preferred = if (accountId != null && visits != null)
        defaultUploadDestination(spaces, visits, shared = false) else null
    fun startUpload(location: Location? = preferred) {
        if (accountId != null) upload.begin(accountId, location)
    }
    fun chooseSpace() {
        openSwitcher = true
        nav.navigate(BucketsRoute) { popUpTo<BucketsRoute> { inclusive = true } }
    }
    RuntimePermissionsEffect(enabled = accountId != null)

    // The draft lives outside the account-specific back stack. An explicit cross-account upload
    // may switch the active account while its URI grants are being acquired.
    val loadingSpaces by graph.buckets.loading.collectAsStateWithLifecycle()
    val readyForShare = upload.pendingShare.isNotEmpty() && upload.target == null && upload.picker == null &&
        (spaces.isNotEmpty() || !loadingSpaces)
    LaunchedEffect(readyForShare, accountId) {
        if (accountId == null) {
            upload.dismiss()
        } else if (readyForShare && visits != null) {
            upload.acceptShare(accountId, defaultUploadDestination(spaces, visits, shared = true))
        }
    }
    LaunchedEffect(nav, upload.showTransfersFor) {
        if (accountId != null && upload.showTransfersFor == accountId) {
            nav.switchTab(Tab.Transfers)
            upload.showTransfersFor = null
        }
    }

    val select: (Tab) -> Unit = nav::switchTab
    val selected = backStack?.selectedTab()?.takeIf {
        !chrome.bottomBarHidden && WindowInsets.ime.getBottom(LocalDensity.current) == 0
    }
    // An open folder brings its own toolbar: its front, dropped to the bottom of the page.
    val folderOpen = browser != null && selected == Tab.Storage
    val window = LocalWindowInfo.current.containerDpSize
    val rail = window.width > window.height && window.height < 540.dp
    val count = if (failedTransfers > 0) failedTransfers else activeTransfers
    val showChrome = accountId != null && backStack != null
    val dockTop = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + DockHeight + DockMargin
    val dockInset = if (rail || !showChrome) 0.dp else dockTop
    SideEffect { chrome.dockInset = dockInset }
    val add = {
        val here = chrome.onAdd
        if (selected == Tab.Storage && here != null) here() else startUpload()
    }
    val updateHint by updates.hint.collectAsStateWithLifecycle(initialValue = null)
    val announcement by updates.announcement.collectAsStateWithLifecycle(initialValue = null)
    val notices = remember { SnackbarHostState() }
    fun viewUpdate() {
        nav.navigate(UpdateRoute) { launchSingleTop = true }
    }
    LifecycleResumeEffect(updates) {
        updates.onOpen()
        onPauseOrDispose { }
    }
    LaunchedEffect(nav, openUpdate) {
        if (openUpdate) {
            viewUpdate()
            updateOpened()
        }
    }
    // The welcome screen has its own update link. Keep both sign-in actions unobstructed.
    val showNotice = selected != null && !openUpdate && upload.target == null && upload.picker == null
    LaunchedEffect(announcement, showNotice, nav) {
        val version = announcement ?: return@LaunchedEffect
        if (showNotice) {
            val result = notices.showSnackbar(
                "云匣 $version 可更新", actionLabel = "查看", duration = SnackbarDuration.Short,
            )
            updates.seen()
            if (result == SnackbarResult.ActionPerformed) viewUpdate()
        }
    }

    // Requests from the quick-upload entry points. They wait here while the lock screen is up.
    LaunchedEffect(requests.quickUpload, accountId, backStack != null) {
        if (requests.quickUpload && (accountId == null || backStack != null)) {
            if (accountId != null) nav.navigate(QuickUploadRoute) { launchSingleTop = true }
            requests.quickUpload = false
        }
    }
    LaunchedEffect(requests.transfers, accountId, backStack != null) {
        if (requests.transfers && (accountId == null || backStack != null)) {
            if (accountId != null) nav.switchTab(Tab.Transfers)
            requests.transfers = false
        }
    }

    LaunchedEffect(requests.backup, accountId, backStack != null) {
        if (requests.backup && (accountId == null || backStack != null)) {
            if (accountId != null) nav.navigate(BackupRoute) { launchSingleTop = true }
            requests.backup = false
        }
    }

    // A clipboard image is offered once, on the storage tab, without having read its content.
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val onStorageTab by rememberUpdatedState(
        selected == Tab.Storage && !openUpdate && upload.target == null && upload.picker == null,
    )
    fun uploadClipboardImage() {
        scope.launch {
            val item = clipboard.readImage()
            if (item == null) {
                Toast.makeText(context, "无法读取剪贴板里的图片，请重新复制后再试", Toast.LENGTH_LONG).show()
                return@launch
            }
            val outcome = if (graph.settings.settings.value.quickUpload.configured) runQuickUpload(context, graph, listOf(item)) else null
            when {
                outcome is QuickOutcome.Started || outcome is QuickOutcome.Failed ->
                    Toast.makeText(context, outcome.message(), Toast.LENGTH_LONG).show()
                // Not set up (or its account is gone): use the normal upload sheet instead.
                accountId != null -> upload.begin(accountId, preferred, listOf(item))
            }
        }
    }
    val clipboardStamp = clipboard.pending
    LaunchedEffect(clipboardStamp, accountId) {
        val stamp = clipboardStamp ?: return@LaunchedEffect
        if (accountId == null) return@LaunchedEffect
        snapshotFlow { onStorageTab }.first { it }
        clipboard.markShown(stamp)
        val result = notices.showSnackbar(
            "剪贴板里有一张图片", actionLabel = "上传", withDismissAction = true, duration = SnackbarDuration.Long,
        )
        clipboard.clear(stamp)
        if (result == SnackbarResult.ActionPerformed) uploadClipboardImage()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(notices, Modifier.padding(bottom = if (selected != null) dockTop else 0.dp)) },
    ) { padding ->
      Box(Modifier.padding(padding).consumeWindowInsets(padding)) {
        Row(
            Modifier.fillMaxSize().then(if (selected != null && rail) Modifier.navigationBarsPadding() else Modifier).imePadding(),
        ) {
            if (showChrome && rail) NavigationChrome(selected, count, rail = true, onSelect = select, onAdd = add)
            key(accountId) {
                val owner = rememberViewModelStoreOwner()
                // Transfers and settings share the account's models across directory changes.
                val secondary: @Composable (Tab) -> Unit = { tab ->
                    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                        if (tab == Tab.Transfers) {
                            TransfersScreen(
                                onOpenLocation = { nav.navigate(it.toRoute()) },
                                onUpload = { startUpload() },
                                onOpenBackup = { nav.navigate(BackupRoute) },
                            )
                        } else {
                            SettingsScreen(
                                onManageAccounts = { nav.navigate(AccountsRoute) },
                                shortcuts = SettingsShortcuts(
                                    space = preferred?.bucket?.name,
                                    updateHint = updateHint,
                                    onAppUpdate = ::viewUpdate,
                                    onSpace = { chooseSpace() },
                                    onSearch = { preferred?.let { nav.navigate(it.toRoute().copy(search = true)) } ?: chooseSpace() },
                                    onManageHistory = { nav.navigate(HistoryRoute) },
                                    onUpload = { startUpload() },
                                    onTransfers = { nav.switchTab(Tab.Transfers) },
                                    onShare = { preferred?.let { nav.navigate(it.toRoute().copy(pickingShare = true)) } ?: chooseSpace() },
                                    onSecurityCheck = { nav.navigate(SecurityCheckRoute) },
                                    onQuickUpload = { nav.navigate(QuickUploadRoute) },
                                    onBackup = { nav.navigate(BackupRoute) },
                                    onVaults = { nav.navigate(VaultSettingsRoute) },
                                ),
                            )
                        }
                    }
                }
                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides owner,
                    LocalOpenTransfers provides { nav.switchTab(Tab.Transfers) },
                ) {
                    val gestures = selected != null && browser?.pickingShare != true
                    PageNavigation(nav, startDestination, Modifier.weight(1f).clipToBounds()) {
                        composable<WelcomeRoute> {
                            WelcomeScreen(
                                onAddAccount = { type -> nav.navigate(AddAccountRoute(sts = type == CredentialType.Sts)) },
                                onUpdate = ::viewUpdate,
                                updateHint = updateHint,
                            )
                        }
                        composable<UpdateRoute> {
                            UpdateScreen(updates, onBack = { nav.popBackStack() })
                        }
                        composable<AddAccountRoute> { entry ->
                            val route = entry.toRoute<AddAccountRoute>()
                            AddAccountScreen(
                                initialType = if (route.sts) CredentialType.Sts else CredentialType.AccessKey,
                                editAccountId = route.editId,
                                onBack = { nav.popBackStack() },
                                onSaved = {
                                    // A newly added account creates its own storage back stack.
                                    if (route.editId != null) nav.popBackStack()
                                },
                            )
                        }
                        composable<BucketsRoute> { entry ->
                          FolderScope {
                            MainPages(entry, gestures, select, secondary) {
                                val showChooser = rememberSaveable { openSwitcher }
                                LaunchedEffect(Unit) { openSwitcher = false }
                                BucketsScreen(
                                    chooseSpace = showChooser,
                                    onSearch = { nav.navigate(it.toRoute().copy(search = true)) },
                                    onOpenLocation = {
                                        if (nav.currentDestination?.hasRoute(BucketsRoute::class) == true) nav.navigate(it.toRoute())
                                    },
                                    onOpenPreview = { b, k -> nav.navigate(PreviewRoute(b.name, b.region, k)) },
                                    onShareLink = { b, k -> nav.navigate(ShareLinkRoute(b.name, b.region, k)) },
                                    onUpload = { startUpload(it) },
                                    onAddAccount = { nav.navigate(AddAccountRoute()) },
                                    onManageAccounts = { nav.navigate(AccountsRoute) },
                                    onCreateVault = { parent, existing ->
                                        nav.navigate(
                                            VaultCreateRoute(
                                                parent.bucket.name, parent.bucket.region, parent.prefix, existing?.prefix,
                                            ),
                                        )
                                    },
                                    onOpenBackup = { nav.navigate(BackupRoute) },
                                )
                            }
                          }
                        }
                        composable<BrowserRoute> { entry ->
                            val route = entry.toRoute<BrowserRoute>()
                          FolderScope {
                            MainPages(entry, gestures, select, secondary) {
                                BrowserScreen(
                                    location = route.location,
                                    onNavigate = { target ->
                                        if (route.search || route.pickingShare) nav.navigate(target.toRoute().copy(pickingShare = route.pickingShare))
                                        else nav.navigateToFolder(target)
                                    },
                                    onSearch = { nav.navigate(it.toRoute().copy(search = true, pickingShare = route.pickingShare)) },
                                    searchMode = route.search,
                                    pickingShare = route.pickingShare,
                                    onManageHistory = { nav.navigate(HistoryRoute) },
                                    onBack = { nav.popBackStack() },
                                    onOpenPreview = { bucket, key -> nav.navigate(PreviewRoute(bucket.name, bucket.region, key)) },
                                    onShareLink = { bucket, key -> nav.navigate(ShareLinkRoute(bucket.name, bucket.region, key)) },
                                    onUpload = { startUpload(it) },
                                    onCreateVault = { parent, existing ->
                                        nav.navigate(
                                            VaultCreateRoute(
                                                parent.bucket.name, parent.bucket.region, parent.prefix, existing?.prefix,
                                            ),
                                        )
                                    },
                                    onOpenExistingVault = { folder ->
                                        nav.navigate(VaultOpenExistingRoute(folder.bucket.name, folder.bucket.region, folder.prefix))
                                    },
                                )
                            }
                          }
                        }
                        composable<PreviewRoute> { entry ->
                            val route = entry.toRoute<PreviewRoute>()
                            PreviewScreen(
                                bucket = BucketRef(route.bucket, route.region),
                                key = route.key,
                                onBack = { nav.popBackStack() },
                                onShowLocation = { target ->
                                    nav.navigate(target.toRoute()) { popUpTo<PreviewRoute> { inclusive = true } }
                                },
                                onShareLink = { bucket, key -> nav.navigate(ShareLinkRoute(bucket.name, bucket.region, key)) },
                            )
                        }
                        composable<ShareLinkRoute> { entry ->
                            val route = entry.toRoute<ShareLinkRoute>()
                            ShareLinkScreen(
                                bucket = BucketRef(route.bucket, route.region),
                                key = route.key,
                                onBack = { nav.popBackStack() },
                            )
                        }
                        composable<HistoryRoute> {
                            HistoryScreen(onBack = { nav.popBackStack() })
                        }
                        composable<SecurityCheckRoute> {
                            SecurityCheckScreen(onBack = { nav.popBackStack() })
                        }
                        composable<QuickUploadRoute> {
                            QuickUploadSettingsScreen(onBack = { nav.popBackStack() })
                        }
                        composable<BackupRoute> {
                            BackupScreen(onBack = { nav.popBackStack() })
                        }
                        composable<VaultCreateRoute> { entry ->
                            val route = entry.toRoute<VaultCreateRoute>()
                            val bucket = BucketRef(route.bucket, route.region)
                            VaultCreateScreen(
                                parent = Location(bucket, route.parentPrefix),
                                existingFolder = route.existingPrefix?.let { Location(bucket, it) },
                                onBack = { nav.popBackStack() },
                                onCreated = { vault ->
                                    nav.popBackStack()
                                    nav.navigateToFolder(vault.root)
                                },
                            )
                        }
                        composable<VaultOpenExistingRoute> { entry ->
                            val route = entry.toRoute<VaultOpenExistingRoute>()
                            VaultOpenExistingScreen(
                                folder = Location(BucketRef(route.bucket, route.region), route.prefix),
                                onBack = { nav.popBackStack() },
                                onOpened = { vault ->
                                    nav.popBackStack()
                                    nav.navigateToFolder(vault.root)
                                },
                            )
                        }
                        composable<VaultSettingsRoute> {
                            VaultSettingsScreen(onBack = { nav.popBackStack() })
                        }
                        composable<AccountsRoute> {
                            AccountsScreen(
                                onBack = { nav.popBackStack() },
                                onAddAccount = { nav.navigate(AddAccountRoute()) },
                                onEditAccount = { id -> nav.navigate(AddAccountRoute(editId = id)) },
                            )
                        }
                    }
                }
            }
        }
        if (showChrome && !rail) NavigationChrome(
            selected.takeIf { !folderOpen }, count, rail = false, onSelect = select, onAdd = add, Modifier.align(Alignment.BottomCenter),
        )
      }
    }

    key(upload.session) {
        upload.target?.let { target ->
            UploadSheet(
                owner = uploadOwner,
                target = target,
                preselected = upload.files,
                onDismiss = upload::dismiss,
                onChangeTarget = { id, loc -> upload.picker = UploadCoordinator.Picker(id, loc) },
                onStarted = { accepted ->
                    upload.dismiss()
                    upload.showTransfersFor = accepted.accountId
                },
                onFolderCreated = { created -> nav.navigateToFolder(created) },
            )
        }
        upload.picker?.let { picker ->
            val accounts by graph.accounts.accounts.collectAsStateWithLifecycle()
            val name = accounts.firstOrNull { it.id == picker.accountId }
            FolderPickerDialog(
                title = if (picker.accountId == accountId) "上传到" else "上传到 ${name?.name.orEmpty()}",
                initial = picker.initial,
                uploadAccountId = picker.accountId.takeIf { it != accountId },
                onPick = { picked ->
                    upload.target = UploadDestination(picker.accountId, picked)
                    upload.picker = null
                },
                onDismiss = {
                    upload.picker = null
                    if (upload.target == null) upload.dismiss()
                },
            )
        }
    }
}

/** Breadcrumb jumps reuse an existing entry for that folder instead of stacking duplicates. */
private fun NavHostController.navigateToFolder(target: Location) {
    val route = target.toRoute()
    val popped = runCatching { popBackStack(route, inclusive = false) }.getOrDefault(false)
    if (!popped) navigate(route)
}
