package app.yunxia.feature.upload

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.UploadItem
import app.yunxia.core.designsystem.component.SettingsRow
import app.yunxia.core.designsystem.icon.YunxiaIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Modal bottom sheet: target folder, sources (photos & videos / files / camera / new folder),
 * naming rule, conflict policy, storage class, compression, link format.
 * [preselected] is non-empty when opened from the system share sheet: the sources row is replaced by
 * the list of incoming files and an "上传" button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UploadSheet(
    owner: ViewModelStoreOwner,
    target: UploadDestination,
    preselected: List<UploadItem>,
    onDismiss: () -> Unit,
    onStarted: (UploadDestination) -> Unit,
    onChangeTarget: (accountId: String, initial: Location?) -> Unit,
    onFolderCreated: (Location) -> Unit,
) {
    val graph = LocalDataGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: UploadViewModel = viewModel(viewModelStoreOwner = owner) {
        UploadViewModel(graph.objects, graph.transfers, graph.settings, graph.accounts, target, preselected, graph.vaults)
    }
    val state by vm.uiState.collectAsStateWithLifecycle()
    val accounts by graph.accounts.accounts.collectAsStateWithLifecycle()
    val active by graph.accounts.current.collectAsStateWithLifecycle()
    val encryptedTarget by vm.encryptedTarget.collectAsStateWithLifecycle()
    val account = accounts.firstOrNull { it.id == target.accountId }
    val currentStarted by rememberUpdatedState(onStarted)
    val reviewed by rememberUpdatedState(target)
    var pickingAccount by rememberSaveable { mutableStateOf(false) }
    val currentDismiss by rememberUpdatedState(onDismiss)
    val currentChangeTarget by rememberUpdatedState(onChangeTarget)
    val currentFolderCreated by rememberUpdatedState(onFolderCreated)
    LaunchedEffect(target) { vm.setTarget(target) }

    fun selectUris(uris: List<Uri>, persistable: Boolean) {
        if (uris.isEmpty()) return
        scope.launch {
            val items = withContext(Dispatchers.IO) {
                uris.map { UploadItemResolver.resolve(context, it, persistable) }
            }
            vm.select(items)
        }
    }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        selectUris(it, persistable = false)
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        selectUris(it, persistable = true)
    }
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraUri by rememberSaveable { mutableStateOf<String?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = cameraPath
        val uri = cameraUri
        cameraPath = null
        cameraUri = null
        if (path != null && uri != null) {
            val file = File(path)
            if (saved && file.length() > 0) {
                vm.select(listOf(UploadItemResolver.cameraItem(file, uri.toUri())))
            } else {
                file.delete()
            }
        }
    }

    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is UploadEvent.Started -> {
                    Toast.makeText(context, "已加入上传队列，共 ${event.count} 项", Toast.LENGTH_SHORT).show()
                    currentStarted(event.destination)
                }
                is UploadEvent.FolderCreated -> {
                    currentFolderCreated(event.location)
                    currentDismiss()
                }
                is UploadEvent.Failed -> Toast.makeText(context, event.message, Toast.LENGTH_LONG).show()
                UploadEvent.Dismiss -> currentDismiss()
            }
        }
    }

    val actions = remember(vm) {
        UploadActions(
            onChangeTarget = { currentChangeTarget(reviewed.accountId, reviewed.location) },
            onChangeSpace = { currentChangeTarget(reviewed.accountId, null) },
            onChangeAccount = { pickingAccount = true },
            onPickMedia = {
                pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            },
            onPickFiles = { pickFiles.launch(arrayOf("*/*")) },
            onTakePhoto = {
                val (file, uri) = UploadItemResolver.newCameraTarget(context)
                cameraPath = file.absolutePath
                cameraUri = uri.toString()
                takePicture.launch(uri)
            },
            onNewFolder = vm::openNewFolder,
            onNaming = vm::setNaming,
            onConflict = vm::setConflict,
            onStorage = vm::setStorageClass,
            onCompress = vm::setCompressImages,
            onCopyFormat = vm::setCopyLinkFormat,
            onToggleIncoming = vm::toggleIncoming,
            onSubmit = { vm.submit(reviewed) },
            onFolderName = vm::setFolderName,
            onFolderConfirm = vm::createFolder,
            onFolderDismiss = vm::closeNewFolder,
        )
    }

    val now = remember { System.currentTimeMillis() }
    ModalBottomSheet(
        onDismissRequest = { if (!state.submitting) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true,
            confirmValueChange = { !vm.uiState.value.submitting }),
    ) {
        UploadSheetContent(state.copy(
            accountName = account?.let { it.name.ifBlank { it.accessKeyIdMasked } } ?: "账号不可用",
            switching = active?.id != target.accountId,
            canSwitch = accounts.size > 1,
            validDestination = account != null && state.target == target.location &&
                account.manualBuckets?.contains(target.location.bucket) != false,
            encryptedTarget = encryptedTarget,
        ), actions, now)
    }
    if (pickingAccount) {
        AlertDialog(
            onDismissRequest = { pickingAccount = false },
            title = { Text("选择上传账号") },
            text = {
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(accounts, key = { it.id }) { option ->
                        SettingsRow(
                            icon = if (option.id == target.accountId) YunxiaIcons.Check else YunxiaIcons.Bucket,
                            title = option.name.ifBlank { option.accessKeyIdMasked },
                            subtitle = option.accessKeyIdMasked.takeIf { option.name.isNotBlank() },
                            onClick = {
                                pickingAccount = false
                                if (option.id != target.accountId) onChangeTarget(option.id, null)
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickingAccount = false }) { Text("取消") } },
        )
    }
}
