package app.yunxia.core.designsystem.component

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaPreviewTheme
import app.yunxia.core.designsystem.theme.tint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The photo backup as a wide folder. While [running], the newest photos drop into it one after another and the
 * front gives a little under each. [progress] null hides the percentage.
 */
@Composable
fun BackupFolder(
    title: String,
    state: String,
    progress: Float?,
    running: Boolean,
    photos: List<FolderCover>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    attention: Boolean = false,
    action: YxAction? = null,
) {
    val tint = (if (attention) TintRole.Alert else TintRole.Backup).tint
    val clock = if (running && photos.size > 1) {
        rememberInfiniteTransition(label = "Backup").animateFloat(
            0f, photos.size.toFloat(),
            infiniteRepeatable(tween(DROP_MILLIS * photos.size, easing = LinearEasing), RepeatMode.Restart), label = "Falling photo",
        )
    } else remember { mutableFloatStateOf(1f) }
    val standing = if (photos.size > 3) photos.take(3) else photos
    FrostedFolder(
        tint, modifier.clickable(remember { MutableInteractionSource() }, null, onClickLabel = "打开相册备份", role = Role.Button, onClick = onClick),
        covers = standing, papers = if (photos.isEmpty()) 2 else 0, wide = true,
        lean = { if (running) frontGive(clock.value % 1f) else 0f },
        falling = if (running && photos.size > 1) {
            { FallingPhoto(photos) { clock.value } }
        } else null,
    ) {
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, color = tint.ink, maxLines = 1)
                    Text(state, style = MaterialTheme.typography.bodyMedium, color = tint.subInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (progress != null) Text(
                    "${(progress * 100).toInt()}%", style = MaterialTheme.typography.headlineLarge, letterSpacing = (-1.2).sp, color = tint.ink,
                )
                if (action != null) TextButton(action.onClick, Modifier.heightIn(min = 48.dp).padding(start = 4.dp)) {
                    Text(action.label, color = tint.ink)
                }
            }
            if (progress != null) TransferProgressBar(progress, color = tint.ink, track = tint.ink.copy(alpha = .15f))
        }
    }
}

private const val DROP_MILLIS = 3400

/** 0 at rest; positive when a photo has just landed, slightly negative on the way back. */
internal fun frontGive(t: Float): Float = when {
    t < .52f -> 0f
    t < .62f -> 11f * smooth((t - .52f) / .10f)
    t < .76f -> 11f - 14f * smooth((t - .62f) / .14f)
    t < .88f -> -3f + 3f * smooth((t - .76f) / .12f)
    else -> 0f
}

private fun smooth(x: Float) = x * x * (3 - 2 * x)

@Composable
private fun FallingPhoto(photos: List<FolderCover>, clock: () -> Float) {
    Box(Modifier.fillMaxSize()) {
        photos.forEachIndexed { i, photo ->
            Image(
                photo.image, null, contentScale = ContentScale.Crop,
                modifier = Modifier.align(Alignment.Center).graphicsLayer {
                    val now = clock()
                    val t = now - i
                    if (t !in 0f..1f) {
                        alpha = 0f
                        return@graphicsLayer
                    }
                    // Falls under its own weight, then stays hidden behind the front.
                    val fall = (t / .58f).coerceAtMost(1f).let { it * it }
                    translationY = (-150 + 190 * fall).dp.toPx()
                    rotationZ = (if (i % 2 == 0) -15f else 13f) * (1f - fall)
                    alpha = (t / .14f).coerceAtMost(1f) * if (t > .60f) 0f else 1f
                }.size(84.dp).shadow(8.dp, RoundedCornerShape(13.dp)).background(Color.White, RoundedCornerShape(13.dp))
                    .padding(2.5.dp).clip(RoundedCornerShape(11.dp)),
            )
        }
    }
}

/** The newest photos on this device, or none without permission to see them. They never leave the screen. */
@Composable
fun rememberDevicePhotos(limit: Int = 4, refresh: Any? = null): List<FolderCover> {
    val context = LocalContext.current
    val photos by produceState(emptyList<FolderCover>(), context, limit, refresh) {
        value = withContext(Dispatchers.IO) { runCatching { newestPhotos(context.applicationContext, limit) }.getOrDefault(value) }
    }
    return photos
}

private fun newestPhotos(context: Context, limit: Int): List<FolderCover> {
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) return emptyList()
    val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val ids = mutableListOf<Long>()
    context.contentResolver.query(
        images, arrayOf(MediaStore.Images.Media._ID), null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC",
    )?.use { rows -> while (ids.size < limit && rows.moveToNext()) ids += rows.getLong(0) }
    return ids.mapNotNull { id -> runCatching { thumbnail(context, ContentUris.withAppendedId(images, id), id) }.getOrNull() }
        .map { FolderCover.of(it) }
}

@Suppress("DEPRECATION")
private fun thumbnail(context: Context, uri: Uri, id: Long): Bitmap? {
    val source = if (Build.VERSION.SDK_INT >= 29) context.contentResolver.loadThumbnail(uri, Size(320, 320), null)
    else MediaStore.Images.Thumbnails.getThumbnail(context.contentResolver, id, MediaStore.Images.Thumbnails.MINI_KIND, null)
    // The soft copy is drawn in software, which cannot read a hardware bitmap.
    return if (source != null && Build.VERSION.SDK_INT >= 26 && source.config == Bitmap.Config.HARDWARE) {
        source.copy(Bitmap.Config.ARGB_8888, false)
    } else source
}

@YxPreviews
@Composable
private fun BackupFolderPreview() = YunxiaPreviewTheme {
    Column(Modifier.padding(16.dp)) {
        BackupFolder("相册备份", "正在备份 128 / 342", .37f, true, emptyList(), {}, action = YxAction("暂停") {})
    }
}
