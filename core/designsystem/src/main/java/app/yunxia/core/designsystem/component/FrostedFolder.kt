package app.yunxia.core.designsystem.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.yunxia.core.designsystem.theme.FolderTint
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaPreviewTheme
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.designsystem.theme.tint
import kotlin.math.roundToInt

/** Where the tab sits on the back board. Varying it keeps a grid of folders from looking stamped. */
enum class FolderTab(internal val start: Float, internal val end: Float) { Start(0f, .44f), Middle(.28f, .74f), End(.56f, 1f) }

/** Position in the folder's own units: a small folder is 168 wide and high, a wide one 350 × 226. */
@Immutable
private class Slot(val x: Float, val y: Float, val w: Float, val h: Float, val turn: Float)

@Immutable
internal class FolderShape private constructor(
    val width: Float, val height: Float, val front: Float, private val prints: List<List<Slot>>, private val sheets: List<Slot>,
) {
    fun slots(count: Int): List<Any> = if (count == 0) emptyList() else prints[(count - 1).coerceAtMost(prints.lastIndex)]
    fun papers(count: Int): List<Any> = sheets.take(count)

    companion object {
        val Small = FolderShape(
            168f, 168f, 96f,
            prints = listOf(
                listOf(Slot(42f, 6f, 84f, 112f, -4f)),
                listOf(Slot(74f, 4f, 80f, 112f, 8f), Slot(14f, 12f, 86f, 112f, -7f)),
            ),
            sheets = listOf(Slot(20f, 16f, 76f, 100f, -7f), Slot(74f, 8f, 78f, 104f, 6f)),
        )
        val Wide = FolderShape(
            350f, 226f, 116f,
            prints = listOf(
                listOf(Slot(117f, 22f, 116f, 148f, -2f)),
                listOf(Slot(62f, 34f, 108f, 136f, -7f), Slot(180f, 28f, 108f, 140f, 6f)),
                listOf(Slot(22f, 42f, 104f, 132f, -9f), Slot(232f, 38f, 100f, 132f, 9f), Slot(122f, 22f, 116f, 148f, -1f)),
            ),
            sheets = listOf(Slot(76f, 30f, 96f, 124f, -7f), Slot(168f, 24f, 98f, 128f, 6f)),
        )
    }
}

/** The angle at which photo [index] of [count] stands in a small folder. */
fun printTurn(index: Int, count: Int): Float = when {
    count == 1 && index == 0 -> -4f
    index == 0 -> 8f
    index == 1 -> -7f
    else -> 0f
}

private const val BackAboveFront = 44f
private const val FrontLean = 15f

/**
 * A folder with a back board, photos standing in it and a frosted front that leans towards the reader.
 * The photos' own colours glow through the front, so two folders of one tint still look different.
 *
 * The height follows the width. [lean] adds degrees to the front, for a press or a landing photo; it is read
 * while drawing. [front] draws on the leaning front itself, [label] stays upright above it so text is crisp.
 */
@Composable
fun FrostedFolder(
    tint: FolderTint,
    modifier: Modifier = Modifier,
    covers: List<FolderCover> = emptyList(),
    papers: Int = 0,
    wide: Boolean = false,
    tab: FolderTab = FolderTab.Start,
    lean: () -> Float = { 0f },
    printModifier: @Composable (index: Int, turn: Float) -> Modifier = { _, turn -> Modifier.graphicsLayer { rotationZ = turn } },
    frontModifier: Modifier = Modifier,
    falling: (@Composable () -> Unit)? = null,
    front: @Composable BoxScope.() -> Unit = {},
    label: @Composable BoxScope.() -> Unit = {},
) {
    val shape = if (wide) FolderShape.Wide else FolderShape.Small
    val shown = covers.take(if (wide) 3 else 2)
    @Suppress("UNCHECKED_CAST") val slots = remember(shape, shown.size) { shape.slots(shown.size) as List<Slot> }
    @Suppress("UNCHECKED_CAST") val sheets = remember(shape, shown.size, papers) {
        (if (shown.isEmpty()) shape.papers(papers) else emptyList()) as List<Slot>
    }
    Layout(
        modifier = modifier,
        content = {
            Canvas(Modifier) { drawBack(tint, shape, tab) }
            shown.forEachIndexed { i, cover -> Print(cover, printModifier(i, slots[i].turn)) }
            sheets.forEachIndexed { i, slot -> Sheet(slot.turn, i) }
            Box { falling?.invoke() }
            Front(tint, shape, shown, slots, sheets, lean, frontModifier, front)
            Box(content = label)
        },
    ) { measurables, constraints ->
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else shape.width.dp.roundToPx()
        val unit = width / shape.width
        val height = (shape.height * unit).roundToInt()
        fun fixed(w: Float, h: Float) = Constraints.fixed((w * unit).roundToInt(), (h * unit).roundToInt())
        var next = 0
        val back = measurables[next++].measure(Constraints.fixed(width, height))
        val prints = (slots + sheets).map { it to measurables[next++].measure(fixed(it.w, it.h)) }
        val fall = measurables[next++].measure(Constraints.fixed(width, height))
        val frontPlate = measurables[next++].measure(fixed(shape.width, shape.front))
        val text = measurables[next].measure(fixed(shape.width, shape.front))
        layout(width, height) {
            back.place(0, 0)
            prints.forEach { (slot, print) -> print.place((slot.x * unit).roundToInt(), (slot.y * unit).roundToInt()) }
            fall.place(0, 0)
            frontPlate.place(0, height - frontPlate.height)
            text.place(0, height - text.height)
        }
    }
}

private fun DrawScope.drawBack(tint: FolderTint, shape: FolderShape, tab: FolderTab) {
    val u = size.width / shape.width
    // Coloured light on the page instead of a grey drop shadow.
    val glow = Size(size.width * .86f, 40f * u)
    drawContext.canvas.save()
    drawContext.transform.translate(size.width / 2f, size.height - 6f * u)
    drawContext.transform.scale(1f, glow.height / glow.width, Offset.Zero)
    drawCircle(
        Brush.radialGradient(
            0f to tint.shadow.copy(alpha = .38f), .55f to tint.shadow.copy(alpha = .20f), 1f to Color.Transparent,
            center = Offset.Zero, radius = glow.width / 2f,
        ), glow.width / 2f, Offset.Zero,
    )
    drawContext.canvas.restore()

    val top = (shape.height - shape.front - BackAboveFront) * u
    val r = 18f * u
    val step = 15f * u
    val slope = 14f * u
    val w = size.width
    val h = size.height
    val x0 = tab.start * w
    val x1 = tab.end * w
    val path = Path().apply {
        if (tab.start <= 0f) {
            moveTo(0f, top + r)
            quadraticTo(0f, top, r, top)
        } else {
            moveTo(0f, top + step + r)
            quadraticTo(0f, top + step, r, top + step)
            lineTo(x0 - slope, top + step)
            cubicTo(x0 - slope * .4f, top + step, x0 - slope * .5f, top, x0 + slope * .6f, top)
        }
        if (tab.end >= 1f) {
            lineTo(w - r, top)
            quadraticTo(w, top, w, top + r)
        } else {
            lineTo(x1 - slope * .6f, top)
            cubicTo(x1 + slope * .5f, top, x1 + slope * .4f, top + step, x1 + slope, top + step)
            lineTo(w - r, top + step)
            quadraticTo(w, top + step, w, top + step + r)
        }
        lineTo(w, h - r)
        quadraticTo(w, h, w - r, h)
        lineTo(r, h)
        quadraticTo(0f, h, 0f, h - r)
        close()
    }
    drawPath(path, Brush.verticalGradient(0f to tint.back, .7f to tint.backDeep, startY = top, endY = h))
}

private val PrintShape = RoundedCornerShape(12.dp)

@Composable
private fun Print(cover: FolderCover, modifier: Modifier) {
    Image(
        cover.image, null, contentScale = ContentScale.Crop,
        modifier = modifier.shadow(5.dp, PrintShape).background(Color.White, PrintShape).padding(2.5.dp).clip(RoundedCornerShape(10.dp)),
    )
}

/** A page of a document, for folders without photos. */
@Composable
private fun Sheet(turn: Float, index: Int) {
    val head = (if (index == 0) TintRole.Family else TintRole.Backup).tint.back
    Canvas(Modifier.graphicsLayer { rotationZ = turn }.shadow(5.dp, PrintShape).background(Color.White, PrintShape)) {
        val u = size.width / 76f
        fun line(y: Float, end: Float, thickness: Float, color: Color) =
            drawLine(color, Offset(13f * u, y * u), Offset(end * u, y * u), thickness * u, StrokeCap.Round)
        line(15f, 42f, 7f, head)
        for (y in listOf(29f, 40f, 51f)) line(y, 63f, 4f, Color(0xFFCDD2DC))
        line(62f, 44f, 4f, Color(0xFFCDD2DC))
    }
}

private val Vivid = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.5f) })

@Composable
private fun Front(
    tint: FolderTint,
    shape: FolderShape,
    covers: List<FolderCover>,
    slots: List<Slot>,
    sheets: List<Slot>,
    lean: () -> Float,
    modifier: Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        Modifier.graphicsLayer {
            transformOrigin = TransformOrigin(.5f, 1f)
            rotationX = -(FrontLean + lean())
            // Skia measures the camera in 72 px units; keep the same perspective on every screen density.
            cameraDistance = 7.5f * density
        }.then(modifier).drawWithCache {
            // Shade the photos just above the front edge.
            val reach = 9.dp.toPx()
            val inset = 11.dp.toPx()
            val shade = Brush.verticalGradient(
                0f to Color.Transparent, 1f to tint.shadow.copy(alpha = .30f), startY = -reach, endY = reach,
            )
            onDrawBehind {
                drawRect(shade, Offset(inset, -reach), Size(size.width - 2 * inset, reach * 2f))
            }
        }.clip(RoundedCornerShape(19.dp)).drawWithCache {
            val u = size.width / shape.width
            val hidden = shape.height - shape.front
            val veil = Brush.verticalGradient(
                0f to tint.base.copy(alpha = .30f), .42f to tint.base.copy(alpha = .66f), .78f to tint.base.copy(alpha = .95f),
            )
            val sheen = Brush.linearGradient(
                0f to Color.White.copy(alpha = tint.rim * .42f), .34f to Color.Transparent,
                start = Offset.Zero, end = Offset(size.width, size.height * 1.1f),
            )
            val edge = Brush.verticalGradient(
                0f to Color.White.copy(alpha = tint.rim), .10f to Color.White.copy(alpha = tint.rim * .35f),
                .6f to Color.White.copy(alpha = tint.rim * .08f), 1f to Color.Transparent,
            )
            val line = 1.5.dp.toPx()
            onDrawBehind {
                drawRect(tint.base)
                covers.forEachIndexed { i, cover ->
                    val s = slots[i]
                    drawSoft(cover.soft, Offset((s.x - 8f) * u, (s.y - hidden) * u), Size((s.w + 16f) * u, (s.h + 34f) * u), s.turn)
                }
                sheets.forEach { s ->
                    drawSoft(FolderCover.paper, Offset((s.x - 4f) * u, (s.y - hidden) * u), Size((s.w + 8f) * u, (s.h + 16f) * u), s.turn)
                }
                drawRect(veil)
                drawRect(sheen)
                drawRoundRect(
                    edge, Offset(line / 2f, line / 2f), Size(size.width - line, size.height), CornerRadius(18.5.dp.toPx()),
                    style = Stroke(line),
                )
            }
        },
        content = content,
    )
}

private fun DrawScope.drawSoft(soft: ImageBitmap, at: Offset, area: Size, turn: Float) {
    // The soft copy carries a transparent margin; grow it so the visible part fills [area].
    val mx = area.width * FolderCover.SoftEdge / (FolderCover.SoftWidth - 2 * FolderCover.SoftEdge)
    val my = area.height * FolderCover.SoftEdge / (FolderCover.SoftHeight - 2 * FolderCover.SoftEdge)
    rotate(turn, at + Offset(area.width / 2f, area.height / 2f)) {
        drawImage(
            soft,
            dstOffset = IntOffset((at.x - mx).roundToInt(), (at.y - my).roundToInt()),
            dstSize = IntSize((area.width + 2 * mx).roundToInt(), (area.height + 2 * my).roundToInt()),
            colorFilter = Vivid, filterQuality = FilterQuality.High,
        )
    }
}

/**
 * The front of an opened folder, now a bar at the bottom of its page. It carries the same frosted light as the
 * folder it came from.
 */
@Composable
fun FrostedBar(tint: FolderTint, covers: List<FolderCover>, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    Box(
        modifier.shadow(18.dp, shape, ambientColor = tint.shadow, spotColor = tint.shadow).clip(shape).drawWithCache {
            val veil = Brush.verticalGradient(listOf(tint.base.copy(alpha = .52f), tint.base.copy(alpha = .90f)))
            val edge = Brush.verticalGradient(
                0f to Color.White.copy(alpha = tint.rim), .2f to Color.White.copy(alpha = tint.rim * .2f), .5f to Color.Transparent,
            )
            val line = 1.5.dp.toPx()
            val part = size.width / covers.size.coerceAtLeast(1)
            onDrawBehind {
                drawRect(tint.base)
                covers.forEachIndexed { i, cover ->
                    drawSoft(cover.soft, Offset(part * i - part * .3f, -size.height * .9f), Size(part * 1.6f, size.height * 2.1f), 0f)
                }
                drawRect(veil)
                drawRoundRect(
                    edge, Offset(-line, line / 2f), Size(size.width + 2 * line, size.height + 40f), CornerRadius(23.dp.toPx()),
                    style = Stroke(line),
                )
            }
        },
        content = content,
    )
}

/** Name and one line of detail, as printed on the front of a small folder. */
@Composable
fun BoxScope.FolderLabel(name: String, detail: String?, tint: FolderTint, modifier: Modifier = Modifier) {
    Column(modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 15.dp, end = 12.dp, bottom = 12.dp)) {
        Text(name, style = MaterialTheme.typography.titleMedium, color = tint.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail != null) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = tint.subInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The combination dial of a vault. [turn] in degrees is read while drawing. */
@Composable
fun VaultDial(modifier: Modifier = Modifier, size: Dp = 62.dp, turn: () -> Float = { 0f }) {
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2f
        val u = r / 31f
        drawCircle(Color.White.copy(alpha = .16f), 29f * u)
        drawCircle(Color.White.copy(alpha = .5f), 29f * u, style = Stroke(1.2f * u))
        rotate(turn()) {
            repeat(20) { i ->
                rotate(i * 18f) {
                    val major = i % 5 == 0
                    drawLine(
                        Color.White.copy(alpha = if (major) 1f else .6f), Offset(center.x, center.y - 24.5f * u),
                        Offset(center.x, center.y - (if (major) 18.5f else 21.5f) * u), 1.4f * u, StrokeCap.Round,
                    )
                }
            }
            drawCircle(Color.White, 13f * u)
            drawLine(Color(0xFF1B1E27), Offset(center.x, center.y - 9.5f * u), Offset(center.x, center.y - 1.5f * u), 3f * u, StrokeCap.Round)
        }
    }
}

/** Icon-sized folder for list rows, pickers and menus. */
@Composable
fun FolderGlyph(tint: FolderTint, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    Canvas(modifier.size(size)) {
        val u = this.size.width / 40f
        val y = 4f * u
        val back = Path().apply {
            moveTo(2f * u, y + 6f * u)
            quadraticTo(2f * u, y + u, 7f * u, y + u)
            lineTo(14f * u, y + u)
            cubicTo(17f * u, y + u, 17.5f * u, y + 5f * u, 21f * u, y + 5f * u)
            lineTo(33f * u, y + 5f * u)
            quadraticTo(38f * u, y + 5f * u, 38f * u, y + 10f * u)
            lineTo(38f * u, y + 26f * u)
            lineTo(2f * u, y + 26f * u)
            close()
        }
        drawPath(back, Brush.verticalGradient(listOf(tint.back, tint.backDeep), y, y + 26f * u))
        drawRoundRect(Color.White.copy(alpha = .9f), Offset(6f * u, y + 7.5f * u), Size(28f * u, 14f * u), CornerRadius(3f * u))
        val top = y + 11f * u
        val plate = Size(38f * u, 20f * u)
        drawRoundRect(tint.base, Offset(u, top), plate, CornerRadius(5.5f * u))
        drawRoundRect(
            Brush.verticalGradient(listOf(Color.White.copy(alpha = tint.rim), Color.Transparent), top, top + 9f * u),
            Offset(u + .5f * u, top + .5f * u), Size(plate.width - u, plate.height - u), CornerRadius(5f * u), style = Stroke(u),
        )
    }
}

/** A list icon: a sheet with [icon] in a small frosted pocket. */
@Composable
fun Pocket(tint: FolderTint, icon: ImageVector, modifier: Modifier = Modifier) {
    Box(modifier.size(54.dp, 56.dp), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier.size(44.dp, 48.dp).shadow(3.dp, RoundedCornerShape(11.dp)).background(Color.White, RoundedCornerShape(11.dp)).padding(top = 6.dp),
            contentAlignment = Alignment.TopCenter,
        ) { Icon(icon, null, Modifier.size(20.dp), Color(0xFF1B1E27)) }
        Canvas(Modifier.align(Alignment.BottomCenter).size(54.dp, 27.dp)) {
            val r = CornerRadius(10.dp.toPx())
            drawRoundRect(tint.base, cornerRadius = r)
            drawRoundRect(
                Brush.verticalGradient(0f to Color.White.copy(alpha = tint.rim), .5f to Color.Transparent),
                Offset(.7.dp.toPx(), .7.dp.toPx()), Size(size.width - 1.4.dp.toPx(), size.height - 1.4.dp.toPx()), r, style = Stroke(1.4.dp.toPx()),
            )
        }
    }
}

@YxPreviews
@Composable
private fun FrostedFolderPreview() = YunxiaPreviewTheme {
    Column(Modifier.padding(16.dp).width(168.dp)) {
        val travel = YunxiaTheme.tints.of("旅行")
        FrostedFolder(travel, papers = 2) { FolderLabel("旅行", "128 项", travel) }
        val vault = TintRole.Vault.tint
        FrostedFolder(vault, front = { VaultDial(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 12.dp)) }) {
            FolderLabel("私密", "保险箱已锁", vault)
        }
        FolderGlyph(travel)
    }
}
