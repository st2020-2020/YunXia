package app.yunxia.feature.preview

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import app.yunxia.core.data.ReadingProgress
import app.yunxia.core.designsystem.format.formatBytes
import app.yunxia.core.designsystem.icon.YunxiaIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.sqrt
import android.graphics.Color as AColor

/** PdfRenderer allows one open page at a time, so access is serialised. */
internal class PdfDoc private constructor(
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) {
    private val lock = Mutex()
    private var closed = false
    val pageCount: Int = renderer.pageCount

    suspend fun render(index: Int, widthPx: Int): ImageBitmap? = lock.withLock {
        if (closed) return@withLock null
        withContext(Dispatchers.Default) {
            renderer.openPage(index).use { page ->
                // Bound allocations for unusually tall scans and wide landscape displays.
                val ratio = page.height.toDouble() / page.width.coerceAtLeast(1)
                val width = minOf(widthPx, sqrt(4_000_000 / ratio).toInt(), (8192 / ratio).toInt()).coerceAtLeast(1)
                val height = (width * ratio).toInt().coerceIn(1, 8192)
                val bmp = createBitmap(width, height)
                bmp.eraseColor(AColor.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp.asImageBitmap()
            }
        }
    }

    suspend fun close() = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            closed = true
            runCatching { renderer.close() }
            runCatching { pfd.close() }
        }
    }

    companion object {
        fun open(file: File): PdfDoc? = try {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                PdfDoc(pfd, PdfRenderer(pfd))
            } catch (e: Exception) {
                pfd.close()
                null
            }
        } catch (e: Exception) {
            null
        }
    }
}

@Composable
internal fun DocumentDownloadingPane(label: String, done: Long, total: Long, modifier: Modifier = Modifier) {
    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    Column(
        modifier.fillMaxSize().padding(48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.outlineVariant,
        )
        Text(
            "正在加载 $label · ${(fraction * 100).toInt()}% · ${formatBytes(done)} / ${formatBytes(total)}",
            color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private sealed interface PdfLoad {
    data object Loading : PdfLoad
    data object Failed : PdfLoad
    data class Ready(val doc: PdfDoc) : PdfLoad
}

@Composable
internal fun PdfPane(
    path: String,
    state: PreviewUiState,
    chromeVisible: Boolean,
    onTap: () -> Unit,
    cb: PreviewCallbacks,
) {
    val load by produceState<PdfLoad>(PdfLoad.Loading, path) {
        withContext(Dispatchers.IO) {
            val doc = PdfDoc.open(File(path))
            try {
                value = if (doc == null || doc.pageCount < 1) PdfLoad.Failed else PdfLoad.Ready(doc)
                awaitCancellation()
            } finally {
                doc?.close()
            }
        }
    }
    val doc = (load as? PdfLoad.Ready)?.doc
    if (doc == null) {
        ReaderFrame(state, cb, chromeVisible = true, onRestart = {}, onKeep = {}, opened = false) {
            if (load == PdfLoad.Loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                PdfFailure(cb)
            }
        }
        return
    }

    val initial = (state.initialProgress?.page ?: 1).safePage(doc.pageCount)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initial - 1)
    val zoom = rememberZoomState()
    val scope = rememberCoroutineScope()
    val page by remember(list, doc) {
        derivedStateOf {
            val items = list.layoutInfo.visibleItemsInfo
            val visible = items.maxByOrNull { item ->
                minOf(item.offset + item.size, list.layoutInfo.viewportEndOffset) - maxOf(item.offset, 0)
            }
            ((visible?.index ?: list.firstVisibleItemIndex) + 1).safePage(doc.pageCount)
        }
    }
    var picker by rememberSaveable { mutableStateOf(false) }
    var rendered by remember(page, doc) { mutableStateOf(false) }
    var restarting by rememberSaveable { mutableStateOf(false) }
    fun jump(target: Int) {
        if (target !in 1..doc.pageCount) return
        picker = false
        zoom.reset()
        scope.launch { list.scrollToItem(target - 1) }
    }
    LaunchedEffect(page, rendered, list.isScrollInProgress, restarting) {
        if (!rendered || list.isScrollInProgress) return@LaunchedEffect
        cb.onOpened(state.current?.key ?: return@LaunchedEffect)
        if (restarting && page == 1) {
            restarting = false
            cb.onAcceptVersion(ReadingProgress(page = 1))
        } else {
            cb.onReading(ReadingProgress(page = page))
        }
    }
    if (picker) NumberPicker(page, doc.pageCount, "页", onJump = ::jump, onDismiss = { picker = false })
    ReaderFrame(
        state, cb, chromeVisible,
        onRestart = { restarting = true; jump(1) },
        onKeep = { restarting = false; cb.onAcceptVersion(ReadingProgress(page = page)) },
        navigate = { picker = true }, navigateLabel = "跳到指定页",
        opened = rendered,
        footer = {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton({ jump(page - 1) }, enabled = page > 1) { Icon(YunxiaIcons.Back, "上一页") }
                Row(
                    Modifier.weight(1f, fill = false).heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { picker = true }
                        .semantics { contentDescription = "第 $page 页，共 ${doc.pageCount} 页，跳到指定页" }
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "$page / ${doc.pageCount}", Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleSmall, color = PreviewColors.OnBackground,
                    )
                    Icon(YunxiaIcons.ChevronDown, null, Modifier.size(16.dp))
                }
                IconButton({ jump(page + 1) }, enabled = page < doc.pageCount) {
                    Icon(YunxiaIcons.ChevronRight, "下一页")
                }
            }
        },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer)) {
            val widthPx = with(LocalDensity.current) { (maxWidth * 1.5f).roundToPx() }.coerceIn(480, 1800)
            val height = maxHeight
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(zoom.isZoomed, page) {
                        if (zoom.isZoomed) return@pointerInput
                        var distance = 0f
                        val threshold = 44.dp.toPx()
                        detectHorizontalDragGestures(
                            onDragStart = { distance = 0f },
                            onDragEnd = {
                                if (distance < -threshold) jump(page + 1)
                                if (distance > threshold) jump(page - 1)
                            },
                        ) { _, delta -> distance += delta }
                    }
                    .zoomable(zoom, onTap, onVerticalPan = { delta -> list.dispatchRawDelta(-delta / zoom.scale) }),
            ) {
                // Retain continuous vertical scrolling and pinch zoom. Short pages have one
                // viewport each so jumps, taps and swipes always select the requested page.
                LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(doc.pageCount) { index ->
                        Box(Modifier.fillMaxWidth().heightIn(min = height), contentAlignment = Alignment.Center) {
                            PdfPage(doc, index, widthPx, cb, current = index + 1 == page) { rendered = true }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PdfPage(
    doc: PdfDoc, index: Int, widthPx: Int, cb: PreviewCallbacks, current: Boolean, onRendered: () -> Unit,
) {
    val result by produceState<Result<ImageBitmap>?>(null, doc, index, widthPx) {
        value = try {
            Result.success(doc.render(index, widthPx) ?: return@produceState)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    val bitmap = result?.getOrNull()
    LaunchedEffect(bitmap, current) { if (bitmap != null && current) onRendered() }
    when {
        bitmap != null -> Image(
            bitmap, contentDescription = "第 ${index + 1} 页", contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height).background(Color.White),
        )
        result == null -> CircularProgressIndicator(Modifier.size(28.dp), color = PreviewColors.Muted, strokeWidth = 2.dp)
        else -> PdfFailure(cb)
    }
}

@Composable
private fun PdfFailure(cb: PreviewCallbacks) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("无法打开这个 PDF", color = PreviewColors.OnBackground, style = MaterialTheme.typography.titleMedium)
        Text("文件可能已损坏或设有密码。可以下载后用其他应用打开。".takeIf { !cb.encrypted } ?: "文件可能已损坏或设有密码。可以下载解密后的文件再打开。", color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium)
        Row {
            TextButton(cb.onRetryContent) { Text("重试") }
            if (!cb.encrypted) TextButton(cb.onOpenExternal) { Text("用其他应用打开") }
        }
    }
}

/** Lazy page list plus numeric entry for large PDFs and long source files. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NumberPicker(current: Int, count: Int, unit: String, onJump: (Int) -> Unit, onDismiss: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val target = input.toIntOrNull()?.takeIf { it in 1..count }
    ModalBottomSheet(
        onDismissRequest = onDismiss, containerColor = PreviewColors.Background,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            Text("跳到指定$unit", style = MaterialTheme.typography.titleLarge, color = PreviewColors.OnBackground)
            Row(
                Modifier.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = input, onValueChange = { input = it.filter(Char::isDigit).take(10) },
                    label = { Text("1 – $count") }, isError = input.isNotEmpty() && target == null,
                    singleLine = true, modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { target?.let(onJump) }),
                )
                TextButton({ target?.let(onJump) }, enabled = target != null) { Text("跳转") }
            }
            LazyColumn(state = rememberLazyListState((current - 2).coerceAtLeast(0))) {
                items(count) { index ->
                    val selected = index + 1 == current
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .clickable(role = Role.Button) { onJump(index + 1) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("第 ${index + 1} $unit", color = if (selected) MaterialTheme.colorScheme.primary else PreviewColors.OnBackground)
                        if (selected) Icon(YunxiaIcons.Check, "当前位置", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}
