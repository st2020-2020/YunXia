package app.yunxia.feature.browser

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.YunxiaTheme
import kotlin.math.tanh

/** The space's name and usage. Tapping chooses a space; with several spaces a horizontal drag switches. */
@Composable
internal fun HomeHeader(home: StorageHome, actions: BrowserActions, compact: Boolean) {
    val bucket = home.spaces[home.index]
    var drag by remember { mutableFloatStateOf(0f) }
    val switch by rememberUpdatedState(home.onSwitch)
    val count = home.spaces.size
    val pull = animateFloatAsState(tanh(drag / 112f), spring(.6f, if (drag == 0f) 380f else 2400f), label = "Space drag")
    // Keep the number with its unit when a narrow screen or larger text needs a line break.
    val caption = spaceCaption(bucket).split("  ·  ").joinToString("  ·  ") { it.replace(' ', '\u00a0') }
    Row(
        Modifier.fillMaxWidth().statusBarsPadding()
            // Leave horizontal motion to the page when there is no other space to switch to.
            .then(if (count == 1) Modifier else Modifier.pointerInput(home.index, count) {
                val velocity = VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f; velocity.resetTracking() },
                    onDragCancel = { drag = 0f },
                    onDragEnd = {
                        val next = spaceAfterDrag(home.index, count, drag, velocity.calculateVelocity().x / density)
                        if (next != home.index) switch(next, drag < 0f)
                        drag = 0f
                    },
                ) { change, dx ->
                    velocity.addPosition(change.uptimeMillis, change.position)
                    drag += dx / density
                }
            })
            .heightIn(min = if (compact) 56.dp else 84.dp).padding(start = 22.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClickLabel = "切换空间和账号", onClick = home.onChoose)
                .graphicsLayer { translationX = 14.dp.toPx() * pull.value },
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    bucket.ref.name, Modifier.weight(1f, fill = false).semantics { heading() },
                    style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Icon(YunxiaIcons.ChevronDown, null, Modifier.padding(start = 5.dp).size(20.dp))
            }
            if (!compact) Text(
                caption, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(actions.onSearch, Modifier.background(YunxiaTheme.colors.card.copy(alpha = .85f), CircleShape)) {
            Icon(YunxiaIcons.Search, "搜索当前空间", Modifier.size(23.dp))
        }
    }
}
