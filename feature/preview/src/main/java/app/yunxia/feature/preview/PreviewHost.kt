package app.yunxia.feature.preview

import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.oss.BucketRef
import java.io.File

private class RepositoryUrls(private val objects: ObjectRepository, override val cacheOwner: String) : PreviewUrls {
    override fun imageUrl(file: FileItem.File, original: Boolean): String =
        if (original) objects.previewUrl(file.bucket, file.key) else objects.previewUrl(file.bucket, file.key, PREVIEW_PROCESS)

    override fun thumbnailUrl(file: FileItem.File, sizePx: Int): String? = objects.thumbnailUrl(file, sizePx)
    override fun thumbnailCacheKey(file: FileItem.File, sizePx: Int): String = cacheOwner + "/" + objects.thumbnailCacheKey(file, sizePx)
    override fun mediaUrl(file: FileItem.File): String = objects.previewUrl(file.bucket, file.key)

    override fun resolveRelativeImageUrl(baseFile: FileItem.File, relativePath: String): String? {
        val resolved = resolveRelativeKey(baseFile.key, relativePath) ?: return null
        return runCatching { objects.previewUrl(baseFile.bucket, resolved) }.getOrNull()
    }
}

/** Wires the ViewModel, immersive system bars and the reading or media palette around [PreviewScreenContent]. */
@Composable
internal fun PreviewHost(
    bucket: BucketRef,
    key: String,
    onBack: () -> Unit,
    onShareLink: (bucket: BucketRef, key: String) -> Unit,
    onShowLocation: (Location) -> Unit,
) {
    val graph = LocalDataGraph.current
    val context = LocalContext.current
    val current by graph.accounts.current.collectAsState()
    val activeId = current?.id ?: return
    val accountId = rememberSaveable(bucket, key) { activeId }
    if (accountId != activeId) return
    val vm = viewModel(key = "preview/$accountId/${bucket.region}/${bucket.name}/$key") {
        PreviewViewModel(graph, accountId, bucket, key, context.cacheDir)
    }
    val state by vm.state.collectAsState()
    val urls = remember(graph, accountId) { RepositoryUrls(graph.objects, accountId) }
    val snackbar = remember { SnackbarHostState() }
    val favorites by graph.buckets.favorites.collectAsState()
    val currentKey = state.current?.key ?: key
    val isFavorite = favorites.any { it.location.bucket == bucket && it.fileKey == currentKey }
    var chromeVisible by rememberSaveable(accountId, bucket, key) { mutableStateOf(true) }

    val fullBleed = state.kind == PreviewKind.Image || state.kind == PreviewKind.Video
    val canHide = fullBleed || (state.readable && !state.versionPending)
    val hidden = !chromeVisible && canHide && state.phase == PreviewPhase.Ready
    val dark = fullBleed || state.kind == PreviewKind.Audio || MaterialTheme.colorScheme.surface.luminance() < .5f
    ImmersiveSystemBars(hidden = hidden, light = !dark)
    BackHandler(enabled = hidden) { chromeVisible = true }

    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.messageShown()
    }
    LaunchedEffect(state.returnToBrowser) { if (state.returnToBrowser) onBack() }
    LaunchedEffect(state.externalOpenPath) {
        val path = state.externalOpenPath ?: return@LaunchedEffect
        vm.externalOpenHandled()
        val file = File(path)
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
        if (uri == null) {
            snackbar.showSnackbar("无法准备外部打开文件")
            return@LaunchedEffect
        }
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mime = if (ext == "xlsx") "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            // A chooser can be cancelled. Only the built-in viewers can confirm an open.
            context.startActivity(Intent.createChooser(intent, "选择打开方式"))
        } catch (_: Exception) {
            snackbar.showSnackbar("手机上没有找到可打开此类文件的应用")
        }
    }

    val mediaUrl = if (state.phase == PreviewPhase.Ready && (state.kind == PreviewKind.Video || state.kind == PreviewKind.Audio)) {
        state.file?.let { file -> remember(file.key) { runCatching { urls.mediaUrl(file) } } }
    } else null
    val media = mediaUrl?.getOrNull()?.let { url -> rememberMediaUi(url) { vm.opened(currentKey) } }
    val mediaError = mediaUrl?.exceptionOrNull()?.toUiError()

    YunxiaTheme(darkTheme = dark, dynamicColor = graph.settings.settings.collectAsState().value.dynamicColor) {
        PreviewScreenContent(
            state = if (mediaError == null) state else state.copy(phase = PreviewPhase.Failed, error = mediaError),
            urls = urls,
            media = media,
            chromeVisible = !hidden,
            onToggleChrome = { if (canHide) chromeVisible = !chromeVisible },
            snackbar = snackbar,
            callbacks = PreviewCallbacks(
                fileName = currentKey.substringAfterLast('/'),
                onBack = onBack,
                onShare = { state.current?.let { onShareLink(it.bucket, it.key) } },
                onDownload = vm::requestDownload,
                onDelete = vm::requestDelete,
                onInfo = vm::showInfo,
                onDismissInfo = vm::dismissInfo,
                onConfirmDownload = vm::confirmDownload,
                onConfirmDelete = vm::confirmDelete,
                onDismissDialog = vm::dismissDialog,
                onPageChanged = vm::onPageChanged,
                onViewOriginal = vm::showOriginal,
                onRetry = vm::retry,
                onRetryContent = vm::retryContent,
                onTryArchived = vm::tryArchivedPreview,
                onOpenExternal = vm::openWithExternalApp,
                onShowLocation = { onShowLocation(Location(bucket, parentPrefix(currentKey))) },
                isFavorite = isFavorite,
                onFavorite = { vm.setFavorite(!isFavorite) },
                onRename = vm::requestRename,
                onConfirmRename = vm::confirmRename,
                onOpened = vm::opened,
                onReading = vm::saveReading,
                onAcceptVersion = vm::acceptVersion,
                encrypted = state.current?.encrypted == true,
            ),
            modifier = Modifier.fillMaxSize(),
        )
    }
}
