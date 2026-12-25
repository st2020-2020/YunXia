package app.yunxia.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yunxia.core.designsystem.theme.YunxiaPreviewTheme
import app.yunxia.core.designsystem.theme.YunxiaTheme

/** Rounded progress track; [fraction] in 0..1. */
@Composable
fun TransferProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    track: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f),
) {
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(track)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).clip(CircleShape).background(color))
    }
}

/** Round avatar with the first character of [text]; [colorIndex] picks one of 6 colours (wraps). */
@Composable
fun AvatarInitial(text: String, colorIndex: Int, size: Dp = 40.dp, modifier: Modifier = Modifier) {
    val c = YunxiaTheme.colors
    val bg = c.avatars[Math.floorMod(colorIndex, c.avatars.size)]
    Box(modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        Text(
            text.trim().take(1).uppercase(), color = c.avatarOn,
            fontSize = (size.value * 0.42f).sp, style = MaterialTheme.typography.titleMedium.copy(fontSize = (size.value * 0.42f).sp),
        )
    }
}

@YxPreviews
@Composable
private fun ProgressPreview() = YunxiaPreviewTheme {
    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TransferProgressBar(0.62f)
        androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(6) { AvatarInitial("个人博客", it) }
        }
    }
}
