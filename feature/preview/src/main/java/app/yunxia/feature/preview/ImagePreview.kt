package app.yunxia.feature.preview

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileItem
import app.yunxia.core.designsystem.component.FileTileKind
import app.yunxia.core.designsystem.component.FileTypeTile
import app.yunxia.core.designsystem.format.formatBytes
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade

/** Source of presigned/processed URLs; the real one wraps ObjectRepository, previews use a fake. */
internal interface PreviewUrls {
    val cacheOwner: String get() = ""
    fun imageUrl(file: FileItem.File, original: Boolean): String
    fun thumbnailUrl(file: FileItem.File, sizePx: Int): String?
    fun thumbnailCacheKey(file: FileItem.File, sizePx: Int): String
    fun mediaUrl(file: FileItem.File): String
    fun resolveRelativeImageUrl(baseFile: FileItem.File, relativePath: String): String? = null
}

@Composable
internal fun ImagePage(
    file: FileItem.File,
    original: Boolean,
    urls: PreviewUrls,
    isCurrent: Boolean,
    ignoreArchive: Boolean,
    onTap: () -> Unit,
    onZoomedChange: (Boolean) -> Unit,
    onTryArchived: () -> Unit,
    onOpened: (String) -> Unit,
    onFailed: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (needsThaw(file.storageClass) && !ignoreArchive) {
        ArchivedMessage(onTryAnyway = onTryArchived, modifier = modifier)
        return
    }
    val zoom = rememberZoomState()
    var attempt by remember(file.key) { mutableIntStateOf(0) }
    var loading by remember(file.key, original, attempt) { mutableStateOf(true) }
    var failed by remember(file.key, original, attempt) { mutableStateOf(false) }
    var loaded by remember(file.key, original, attempt) { mutableStateOf(false) }
    var failure by remember(file.key, original, attempt) { mutableStateOf<ErrorKind?>(null) }

    LaunchedEffect(isCurrent) { if (!isCurrent) zoom.reset() }
    LaunchedEffect(isCurrent, loaded) { if (isCurrent && loaded) onOpened(file.key) }
    LaunchedEffect(isCurrent, failed) { if (isCurrent) onFailed(failed) }
    LaunchedEffect(zoom.isZoomed, isCurrent) { if (isCurrent) onZoomedChange(zoom.isZoomed) }

    val context = LocalContext.current
    val url = remember(file.key, original, attempt) { runCatching { urls.imageUrl(file, original) }.getOrNull() }
    val cacheKey = urls.cacheOwner + "/" + imageCacheKey(file, original)
    val request = remember(url, cacheKey) {
        ImageRequest.Builder(context)
            .data(url)
            .memoryCacheKey(cacheKey)
            .diskCacheFor(url, cacheKey)
            .apply { if (original) placeholderMemoryCacheKey(urls.cacheOwner + "/" + imageCacheKey(file, false)) }
            .size(if (original) 4096 else 2048, if (original) 4096 else 2048)
            .crossfade(true)
            .build()
    }

    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().zoomable(zoom, onTap)) {
            AsyncImage(
                model = request,
                contentDescription = file.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                onState = { s ->
                    loading = s is AsyncImagePainter.State.Loading
                    failed = s is AsyncImagePainter.State.Error
                    failure = (s as? AsyncImagePainter.State.Error)?.result?.throwable?.let(::vaultErrorKindOf)
                    loaded = s is AsyncImagePainter.State.Success
                },
            )
        }
        if (loading && !failed) {
            CircularProgressIndicator(
                Modifier.align(Alignment.Center).size(32.dp),
                color = PreviewColors.OnBackground, strokeWidth = 2.dp,
            )
        }
        if (failed) {
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val vault = vaultFailureText(failure)
                Text(vault?.title ?: "图片加载失败", color = PreviewColors.OnBackground, style = MaterialTheme.typography.bodyLarge)
                Text(vault?.message ?: "请检查网络后重试。", color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                if (vault == null) OutlinedButton(onClick = { attempt++ }) { Text("重试") }
            }
        }
    }
}

@Composable
internal fun ArchivedMessage(onTryAnyway: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        FileTypeTile(FileTileKind.Archive, size = 72.dp, cornerRadius = 20.dp)
        Text("归档文件需要先解冻才能预览", color = PreviewColors.OnBackground, style = MaterialTheme.typography.titleMedium)
        Text(
            "在浏览页的文件详情里发起解冻，完成后即可预览。",
            color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(onClick = onTryAnyway) { Text("已解冻，重新尝试") }
    }
}

/** 「预览图」 + 「查看原图 1.8 MB」 / 「已显示原图」 pills. */
@Composable
internal fun OriginalPills(file: FileItem.File, showingOriginal: Boolean, onViewOriginal: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        if (showingOriginal) {
            Pill("已显示原图", onClick = null)
        } else {
            Pill("预览图", onClick = null)
            Pill("查看原图 ${formatBytes(file.size)}", onClick = onViewOriginal, emphasized = true)
        }
    }
}

@Composable
private fun Pill(text: String, onClick: (() -> Unit)?, emphasized: Boolean = false) {
    Box(
        Modifier.heightIn(min = 48.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = PreviewColors.OnBackground,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .clip(CircleShape)
                .background(PreviewColors.Pill)
                .then(if (emphasized) Modifier.border(BorderStroke(1.dp, Color(0x66FFFFFF)), CircleShape) else Modifier)
                .padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

@Composable
internal fun Filmstrip(
    images: List<FileItem.File>,
    currentIndex: Int,
    urls: PreviewUrls,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val halfItemPx = with(androidx.compose.ui.platform.LocalDensity.current) { 28.dp.roundToPx() }
    LaunchedEffect(currentIndex) {
        val info = listState.layoutInfo
        val viewport = info.viewportEndOffset - info.viewportStartOffset
        listState.animateScrollToItem(currentIndex, scrollOffset = -(viewport / 2 - halfItemPx))
    }
    LazyRow(
        modifier.fillMaxWidth().heightIn(min = 64.dp),
        state = listState,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(images, key = { _, f -> f.key }) { i, f ->
            val selected = i == currentIndex
            val shape = RoundedCornerShape(8.dp)
            Box(
                Modifier
                    .size(56.dp)
                    .clip(shape)
                    .then(if (selected) Modifier.border(2.dp, Color.White, shape) else Modifier)
                    .clickable(role = Role.Button) { onSelect(i) }
                    .semantics { contentDescription = "第 ${i + 1} 张：${f.name}" },
            ) {
                val thumb = remember(f) { runCatching { urls.thumbnailUrl(f, 160) }.getOrNull() }
                if (thumb == null) {
                    Box(Modifier.fillMaxSize().background(Color(0xFF2B2F3A)))
                } else {
                    val ck = urls.thumbnailCacheKey(f, 160)
                    val ctx = LocalContext.current
                    val req = remember(ck) {
                        ImageRequest.Builder(ctx).data(thumb).memoryCacheKey(ck).diskCacheFor(thumb, ck).build()
                    }
                    AsyncImage(
                        model = req, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().padding(if (selected) 2.dp else 0.dp).clip(shape),
                    )
                }
            }
        }
    }
}

/** Decrypted vault content must not be written to Coil's disk cache; everything else keeps [key]. */
internal fun ImageRequest.Builder.diskCacheFor(url: String?, key: String): ImageRequest.Builder =
    if (url != null && app.yunxia.core.data.VaultUrls.isDecrypted(url)) diskCachePolicy(coil3.request.CachePolicy.DISABLED)
    else diskCacheKey(key)

/** Vault error behind a failed image request: the loopback server answers 422 / 423 for tampered / locked. */
internal fun vaultErrorKindOf(error: Throwable): ErrorKind? {
    var t: Throwable? = error
    while (t != null) {
        (t as? coil3.network.HttpException)?.let { return vaultErrorKindForHttp(it.response.code) }
        (t as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.let { return vaultErrorKindForHttp(it.responseCode) }
        (t as? app.yunxia.core.data.AppException)?.let { return it.error.kind.takeIf { k -> vaultFailureText(k) != null } }
        t = t.cause?.takeIf { it !== t }
    }
    return null
}
