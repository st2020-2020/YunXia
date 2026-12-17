package app.yunxia.feature.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.designsystem.component.rememberCopier
import kotlinx.coroutines.launch

/** 相册备份 settings & status page (settings → 相册备份). */
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val graph = LocalDataGraph.current
    val context = LocalContext.current
    val sdk = Build.VERSION.SDK_INT
    val vm = viewModel { BackupViewModel(graph.backup, graph.accounts, graph.buckets) }
    val state by vm.state.collectAsStateWithLifecycle()
    val estimate by vm.estimate.collectAsStateWithLifecycle()
    val latest by rememberUpdatedState(state)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copy = rememberCopier("policy")

    var permission by remember { mutableStateOf(PermissionUi()) }
    var mediaAsked by rememberSaveable { mutableStateOf(false) }
    var locationAsked by rememberSaveable { mutableStateOf(false) }
    /** Current step of the guided 「开启备份」 flow; null when not turning backup on. */
    var step by rememberSaveable { mutableStateOf<EnableStep?>(null) }
    var pickingTarget by rememberSaveable { mutableStateOf(false) }
    var pickingAlbums by rememberSaveable { mutableStateOf(false) }
    var showFailures by rememberSaveable { mutableStateOf(false) }
    var targetStart by remember { mutableStateOf<Pair<String, Location>?>(null) }

    fun refresh() {
        permission = PermissionUi(
            media = context.mediaAccess(latest.config.includeVideos, sdk),
            locationGranted = context.locationGranted(sdk),
            mediaAsked = mediaAsked, locationAsked = locationAsked,
        )
        vm.refreshPermissions()
        vm.loadAlbums()
    }

    /** The saved config, with a target whose account was deleted treated as unset. */
    fun currentConfig(): BackupConfig = latest.config.let {
        if (latest.accountMissing) it.copy(accountId = null, location = null) else it
    }

    lateinit var mediaLauncher: () -> Unit
    lateinit var locationLauncher: () -> Unit

    fun proceed(after: EnableStep?, config: BackupConfig) {
        refresh()
        val fresh = PermissionUi(
            context.mediaAccess(config.includeVideos, sdk), context.locationGranted(sdk), mediaAsked, locationAsked,
        )
        when (val next = nextEnableStep(fresh, config, sdk, after)) {
            EnableStep.MediaPermission -> { step = next; mediaLauncher() }
            EnableStep.LocationPermission -> { step = next; locationLauncher() }
            EnableStep.Target -> scope.launch {
                targetStart = if (config.location == null) vm.defaultTarget(defaultBackupFolder(Build.MODEL)) else null
                step = next
            }
            EnableStep.Albums -> step = next
            EnableStep.Scope -> { vm.loadEstimate(config); step = next }
        }
    }

    val mediaRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mediaAsked = true
        refresh()
        if (step == EnableStep.MediaPermission) {
            if (context.mediaAccess(latest.config.includeVideos, sdk) == MediaAccess.None) {
                step = null
                scope.launch { snackbar.showSnackbar("没有允许读取照片，无法开启备份。可以在系统设置里允许。") }
            } else {
                proceed(EnableStep.MediaPermission, currentConfig())
            }
        }
    }
    val locationRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        locationAsked = true
        refresh()
        if (step == EnableStep.LocationPermission) proceed(EnableStep.LocationPermission, currentConfig())
    }
    mediaLauncher = { mediaRequest.launch(mediaPermissions(sdk)) }
    locationLauncher = { locationPermission(sdk)?.let { locationRequest.launch(it) } }

    // The user may change permissions in system settings and come back.
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(state.config.includeVideos) { refresh() }

    val actions = BackupActions(
        onBack = onBack,
        onToggle = { on -> if (on) proceed(null, currentConfig()) else vm.disable() },
        onButton = { button ->
            when (button) {
                BackupButton.BackupNow -> vm.backupNow()
                BackupButton.Pause -> vm.pause()
                BackupButton.Resume -> vm.resume()
            }
        },
        onPickTarget = {
            scope.launch {
                targetStart = if (latest.config.location == null) vm.defaultTarget(defaultBackupFolder(Build.MODEL)) else null
                pickingTarget = true
            }
        },
        onPickAlbums = { if (permission.media == MediaAccess.None) mediaLauncher() else pickingAlbums = true },
        onIncludeVideos = vm::setIncludeVideos,
        onLayout = vm::setLayout,
        onStorageClass = vm::setStorageClass,
        onWifiOnly = vm::setWifiOnly,
        onChargingOnly = vm::setChargingOnly,
        onMediaPermission = { if (mediaAsked) context.openAppSettings() else mediaLauncher() },
        onLocationPermission = { if (locationAsked) context.openAppSettings() else locationLauncher() },
        onShowFailures = { showFailures = true },
        onCopyPolicy = {
            copy(it)
            scope.launch { snackbar.showSnackbar("已复制权限策略") }
        },
    )
    BackupContent(state, permission.copy(mediaAsked = mediaAsked, locationAsked = locationAsked), actions, snackbar, Build.MODEL, sdk = sdk)

    if (step == EnableStep.Target || pickingTarget) {
        val initial = targetStart
        TargetPickerDialog(
            accounts = state.accounts,
            initialAccountId = initial?.first ?: state.config.accountId.takeUnless { state.accountMissing },
            initialLocation = initial?.second ?: state.config.location.takeUnless { state.accountMissing },
            onPick = { accountId, location ->
                vm.setTarget(accountId, location)
                if (step == EnableStep.Target) {
                    proceed(EnableStep.Target, currentConfig().copy(accountId = accountId, location = location))
                }
                pickingTarget = false
            },
            onDismiss = {
                if (step == EnableStep.Target) step = null
                pickingTarget = false
            },
        )
    }
    if (step == EnableStep.Albums || pickingAlbums) {
        val inFlow = step == EnableStep.Albums
        AlbumSheet(
            albums = state.albums,
            initial = state.config.albumIds,
            includeVideos = state.config.includeVideos,
            confirmLabel = if (inFlow) "下一步" else "完成",
            onConfirm = { ids ->
                vm.setAlbums(ids)
                if (inFlow) proceed(EnableStep.Albums, currentConfig().copy(albumIds = ids))
                pickingAlbums = false
            },
            onDismiss = {
                if (inFlow) step = null
                pickingAlbums = false
            },
        )
    }
    if (step == EnableStep.Scope) {
        ScopeDialog(
            estimate = estimate,
            onChoose = { includeExisting ->
                vm.enable(if (includeExisting) null else System.currentTimeMillis())
                step = null
            },
            onDismiss = { step = null },
        )
    }
    if (showFailures) {
        FailuresSheet(
            failures = state.failures, nowMillis = System.currentTimeMillis(),
            onRetryAll = vm::retryFailed, onDismiss = { showFailures = false },
        )
    }
}

private fun Context.openAppSettings() {
    startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}
