package app.yunxia.core.designsystem.component

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.designsystem.theme.YunxiaTheme

val GalleryEase = CubicBezierEasing(.22f, 1f, .36f, 1f)

/** Page background with a soft light in the upper right corner. */
@Composable
fun Modifier.pageGlow(glow: Color = YunxiaTheme.colors.glow): Modifier {
    val canvas = MaterialTheme.colorScheme.background
    return drawWithCache {
        val light = Brush.radialGradient(
            0f to glow, .45f to glow.copy(alpha = .5f), 1f to Color.Transparent,
            center = Offset(size.width * .82f, 40.dp.toPx()), radius = 330.dp.toPx(),
        )
        onDrawBehind {
            drawRect(canvas)
            drawRect(light)
        }
    }
}

@Composable
fun GalleryHeader(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 76.dp).padding(start = 22.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

/** A quiet button that floats on the page, for headers. */
@Composable
fun GlassButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(
        onClick, modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = YunxiaTheme.colors.card.copy(alpha = .85f), contentColor = MaterialTheme.colorScheme.onSurface,
        ), contentPadding = PaddingValues(horizontal = 18.dp),
    ) { Text(label, style = MaterialTheme.typography.titleSmall) }
}

@Composable
fun GalleryTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .94f else 1f, tween(if (pressed) 120 else 310, easing = GalleryEase))
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier.heightIn(min = 48.dp).selectable(selected, source, null, role = Role.Tab, onClick = onClick)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .drawBehind {
                if (selected) {
                    val y = size.height - 5.dp.toPx()
                    val r = 8.dp.toPx()
                    drawLine(accent, Offset(center.x - r, y), Offset(center.x + r, y), 2.dp.toPx(), StrokeCap.Round)
                }
            }.padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, style = MaterialTheme.typography.titleMedium, maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onSurface else YunxiaTheme.colors.mutedText,
        )
    }
}
