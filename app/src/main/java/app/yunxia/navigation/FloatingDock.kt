package app.yunxia.navigation

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaTheme
import kotlin.math.abs

internal val DockHeight = 64.dp
internal val DockMargin = 12.dp
private val Slot = 56.dp
private val Inset = 4.dp

private fun <T> glide() = spring<T>(dampingRatio = .74f, stiffness = Spring.StiffnessMediumLow)

/** Which of [count] equal slots a drag released at [fraction] of the dock's width belongs to. */
internal fun nearestSlot(fraction: Float, count: Int): Int = (fraction * count).toInt().coerceIn(0, count - 1)

/** A floating pill with the three pages and a round add button. The page's content scrolls behind both. */
@Composable
internal fun GalleryNavigation(selected: Tab, transferCount: Int, onSelect: (Tab) -> Unit, onAdd: () -> Unit) {
    val canvas = MaterialTheme.colorScheme.background
    // Rows fade out before they reach the pill, so no text shows between it and the button.
    val fade = remember(canvas) { Brush.verticalGradient(0f to Color.Transparent, .55f to canvas.copy(alpha = .86f), 1f to canvas) }
    BoxWithConstraints(Modifier.fillMaxWidth().background(fade).padding(top = 28.dp).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = DockMargin)) {
        val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
        // The label only appears where pill and button fit next to each other.
        val open = (72 + 32 * scale).dp
        val labelled = maxWidth >= open + Slot * 2 + Inset * 2 + DockHeight + 8.dp
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Pill(selected, transferCount, if (labelled) open else Slot, labelled, onSelect)
            AddButton(onAdd)
        }
    }
}

@Composable
private fun Pill(selected: Tab, count: Int, open: Dp, labelled: Boolean, onSelect: (Tab) -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val select by rememberUpdatedState(onSelect)
    val marker by animateDpAsState(Slot * selected.ordinal, glide(), label = "Selected page")
    val light = YunxiaTheme.tints.role(TintRole.Travel).base.copy(alpha = .72f)
    Row(
        Modifier.dockSurface().height(DockHeight).padding(Inset).selectableGroup()
            .pointerInput(rtl) { trackFinger(rtl) { select(it) } }
            .drawBehind {
                val x = marker.toPx()
                val w = open.toPx()
                drawRoundRect(light, Offset(if (rtl) size.width - x - w else x, 0f), Size(w, size.height), CornerRadius(size.height / 2f))
            },
    ) {
        Tab.entries.forEach { tab -> DockTarget(tab, tab == selected, count, open, labelled) { select(tab) } }
    }
}

@Composable
private fun Modifier.dockSurface(): Modifier {
    val card = YunxiaTheme.colors.card
    return shadow(14.dp, CircleShape, ambientColor = Color(0x33101420), spotColor = Color(0x44101420))
        .background(card, CircleShape).border(1.dp, Color.White.copy(alpha = if (card.red > .5f) .9f else .10f), CircleShape)
}

@Composable
private fun RowScope.DockTarget(tab: Tab, active: Boolean, count: Int, open: Dp, labelled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val width by animateDpAsState(if (active) open else Slot, glide(), label = "Page slot")
    val ink = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    val badge = tab == Tab.Transfers && count > 0
    Row(
        Modifier.width(width).fillMaxHeight().selectable(active, source, null, role = Role.Tab, onClick = onClick)
            .semantics {
                contentDescription = tab.label
                if (badge) stateDescription = "$count 项传输待处理"
            }
            .then(if (focused) Modifier.border(1.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Icon(tab.icon, null, Modifier.size(24.dp), ink)
            if (badge) TransferBadge(count, Modifier.align(Alignment.TopEnd).offset(x = 11.dp, y = (-7).dp))
        }
        if (active && labelled) Text(
            tab.label, Modifier.padding(start = if (badge) 14.dp else 7.dp), color = ink, maxLines = 1, softWrap = false,
            style = MaterialTheme.typography.titleMedium, fontSize = 15.sp,
        )
    }
}

@Composable
private fun TransferBadge(count: Int, modifier: Modifier) {
    Badge(modifier, containerColor = YunxiaTheme.colors.accent, contentColor = YunxiaTheme.colors.onAccent) {
        Text(if (count > 99) "99+" else count.toString(), fontSize = 10.sp, lineHeight = 12.sp)
    }
}

@Composable
private fun AddButton(onClick: () -> Unit, size: Dp = DockHeight) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 1f else 0f, glide(), label = "Add pressed")
    val accent = YunxiaTheme.colors.accent
    Box(
        Modifier.graphicsLayer {
            scaleX = 1f - .08f * press
            scaleY = scaleX
        }.shadow(12.dp, CircleShape, ambientColor = accent, spotColor = accent)
            .size(size).background(accent, CircleShape)
            .border(1.dp, Color.White.copy(alpha = .35f), CircleShape)
            .clickable(source, null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            YunxiaIcons.Plus, "上传或新建", Modifier.size(28.dp).graphicsLayer { rotationZ = 90f * press },
            YunxiaTheme.colors.onAccent,
        )
    }
}

/** A short landscape window needs its vertical space for files, especially with gesture insets. */
@Composable
internal fun GalleryRail(selected: Tab, count: Int, onSelect: (Tab) -> Unit, onAdd: () -> Unit) {
    val marker by animateDpAsState(Slot * selected.ordinal, glide(), label = "Selected page")
    val light = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .72f)
    Column(
        Modifier.fillMaxHeight().statusBarsPadding().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        AddButton(onAdd, 56.dp)
        Column(
            Modifier.dockSurface().padding(Inset).selectableGroup().drawBehind {
                drawRoundRect(light, Offset(0f, marker.toPx()), Size(size.width, Slot.toPx()), CornerRadius(size.width / 2f))
            },
        ) {
            Tab.entries.forEach { tab ->
                val active = tab == selected
                val ink = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                val badge = tab == Tab.Transfers && count > 0
                Box(
                    Modifier.size(Slot).selectable(active, remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(tab) }
                        .semantics {
                            contentDescription = tab.label
                            if (badge) stateDescription = "$count 项传输待处理"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(tab.icon, null, Modifier.size(24.dp), ink)
                    if (badge) TransferBadge(count, Modifier.offset(x = 14.dp, y = (-12).dp))
                }
            }
        }
    }
}

/** A drag along the pill picks the page under the finger on release. Leaving the pill cancels it. */
private suspend fun PointerInputScope.trackFinger(rtl: Boolean, select: (Tab) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val slop = viewConfiguration.touchSlop
        var dragging = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
            val delta = change.position - down.position
            if (change.isConsumed || change.position.y !in -slop..(size.height + slop)) break
            if (!dragging && abs(delta.y) > slop && abs(delta.y) > abs(delta.x)) break
            if (abs(delta.x) > slop) dragging = true
            if (!change.pressed) {
                // Plain taps stay with selectable, preserving keyboard and TalkBack activation.
                val along = (change.position.x / size.width.coerceAtLeast(1)).let { if (rtl) 1f - it else it }
                if (dragging && change.changedToUp() && along in 0f..1f) {
                    change.consume()
                    select(Tab.entries[nearestSlot(along, Tab.entries.size)])
                }
                break
            }
            if (dragging) change.consume()
        }
    }
}
