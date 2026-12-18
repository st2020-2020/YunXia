package app.yunxia.feature.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.designsystem.component.FileTileKind
import app.yunxia.core.designsystem.component.FileTypeTile
import app.yunxia.core.designsystem.icon.YunxiaIcons
import kotlinx.coroutines.delay

/** Plain playback state the stateless UI renders; [player] is null in previews. */
internal data class MediaUi(
    val player: Player? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = true,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val videoAspect: Float? = null,
    val failed: Boolean = false,
    /** Vault reason behind [failed] (tampered / locked), when the stream said so. */
    val failureKind: ErrorKind? = null,
    val onPlayPause: () -> Unit = {},
    val onSeek: (Long) -> Unit = {},
    val onRetry: () -> Unit = {},
)

/** Owns the ExoPlayer for [url]: released on dispose, paused on ON_STOP. */
@Composable
internal fun rememberMediaUi(url: String, onReady: () -> Unit): MediaUi {
    val context = LocalContext.current
    var attempt by remember(url) { mutableIntStateOf(0) }
    val player = remember(url, attempt) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }
    }
    var isPlaying by remember(player) { mutableStateOf(false) }
    var buffering by remember(player) { mutableStateOf(true) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var position by remember(player) { mutableLongStateOf(0L) }
    var aspect by remember(player) { mutableStateOf<Float?>(null) }
    var failed by remember(player) { mutableStateOf(false) }
    var failureKind by remember(player) { mutableStateOf<ErrorKind?>(null) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
                if (state == Player.STATE_READY) {
                    duration = player.duration.coerceAtLeast(0)
                    onReady()
                }
                if (state == Player.STATE_ENDED) position = player.duration.coerceAtLeast(0)
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                aspect = if (videoSize.width > 0 && videoSize.height > 0) {
                    videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                } else null
            }
            override fun onPlayerError(error: PlaybackException) {
                failed = true
                failureKind = vaultErrorKindOf(error)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    LaunchedEffect(player, isPlaying) {
        while (isPlaying) {
            position = player.currentPosition
            delay(250)
        }
        position = player.currentPosition
    }

    return MediaUi(
        player = player, isPlaying = isPlaying, buffering = buffering, positionMs = position,
        durationMs = duration, videoAspect = aspect, failed = failed, failureKind = failureKind,
        onPlayPause = {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            if (player.isPlaying) player.pause() else player.play()
        },
        onSeek = { position = it; player.seekTo(it) },
        onRetry = { attempt++ },
    )
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun VideoPane(media: MediaUi, onTap: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxSize().pointerInputTap(onTap),
        contentAlignment = Alignment.Center,
    ) {
        val player = media.player
        if (player != null) {
            PlayerSurface(
                player = player,
                surfaceType = SURFACE_TYPE_SURFACE_VIEW,
                modifier = Modifier.then(
                    if (media.videoAspect != null) Modifier.fillMaxWidth().aspectRatio(media.videoAspect) else Modifier.size(1.dp),
                ),
            )
        }
        if (media.failed) PlaybackFailed(media.onRetry, media.failureKind)
        else if (media.buffering) {
            CircularProgressIndicator(Modifier.size(36.dp), color = PreviewColors.OnBackground, strokeWidth = 2.dp)
        }
    }
}

@Composable
internal fun AudioPane(name: String, media: MediaUi, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        FileTypeTile(FileTileKind.Audio, size = 168.dp, cornerRadius = 36.dp)
        Text(name, color = PreviewColors.OnBackground, style = MaterialTheme.typography.titleMedium, maxLines = 2)
        if (media.failed) PlaybackFailed(media.onRetry, media.failureKind)
        else if (media.buffering) {
            CircularProgressIndicator(Modifier.size(28.dp), color = PreviewColors.OnBackground, strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun PlaybackFailed(onRetry: () -> Unit, kind: ErrorKind? = null) {
    val vault = vaultFailureText(kind)
    Column(
        Modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(vault?.title ?: "无法播放这个文件", color = PreviewColors.OnBackground, style = MaterialTheme.typography.bodyLarge)
        Text(
            vault?.message ?: "网络不稳定或链接已过期。", color = PreviewColors.Muted, style = MaterialTheme.typography.bodyMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        if (vault == null) androidx.compose.material3.OutlinedButton(onClick = onRetry) { Text("重试") }
    }
}

/** Play/pause, seek slider and times. */
@Composable
internal fun MediaControls(media: MediaUi, modifier: Modifier = Modifier) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val duration = media.durationMs.coerceAtLeast(1)
    val shown = if (dragging) dragValue else media.positionMs.toFloat().coerceIn(0f, duration.toFloat())
    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = media.onPlayPause, modifier = Modifier.size(48.dp).background(Color(0x33FFFFFF), CircleShape)) {
            Icon(
                if (media.isPlaying) YunxiaIcons.Pause else YunxiaIcons.Play,
                contentDescription = if (media.isPlaying) "暂停" else "播放",
                tint = PreviewColors.OnBackground,
            )
        }
        Text(formatClock(shown.toLong()), color = PreviewColors.OnBackground, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 12.dp))
        Slider(
            value = shown,
            onValueChange = { dragging = true; dragValue = it },
            onValueChangeFinished = { dragging = false; media.onSeek(dragValue.toLong()) },
            valueRange = 0f..duration.toFloat(),
            enabled = media.durationMs > 0,
            colors = SliderDefaults.colors(
                thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color(0x44FFFFFF),
            ),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        Text(formatClock(media.durationMs), color = PreviewColors.Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 8.dp))
    }
}
