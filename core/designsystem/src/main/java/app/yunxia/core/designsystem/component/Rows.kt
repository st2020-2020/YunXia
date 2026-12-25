package app.yunxia.core.designsystem.component

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yunxia.core.designsystem.icon.YunxiaIcons
import app.yunxia.core.designsystem.theme.FolderTint
import app.yunxia.core.designsystem.theme.YunxiaPreviewTheme
import app.yunxia.core.designsystem.theme.YunxiaTheme

/** Set inside a [SettingsGroup]: rows take its tint for their icons and tighter margins. */
private val LocalRowTint = staticCompositionLocalOf<FolderTint?> { null }

/** Rows that belong together, on one raised card. [tint] colours their icons. */
@Composable
fun SettingsGroup(title: String, tint: FolderTint, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Text(
            title, Modifier.padding(start = 8.dp, top = 18.dp, bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = YunxiaTheme.colors.mutedText,
        )
        CompositionLocalProvider(LocalRowTint provides tint) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(YunxiaTheme.colors.card).padding(vertical = 4.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun RowIcon(icon: ImageVector) {
    val tint = LocalRowTint.current
    if (tint == null) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
        return
    }
    val light = remember(tint) { Brush.verticalGradient(listOf(lerp(tint.base, Color.White, tint.rim * .35f), tint.base)) }
    Box(Modifier.size(38.dp).background(light, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint.ink, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun rowPadding() = if (LocalRowTint.current == null) PaddingValues(horizontal = 24.dp, vertical = 8.dp)
else PaddingValues(start = 14.dp, end = 14.dp, top = 9.dp, bottom = 9.dp)

@Composable
private fun RowTexts(title: String, subtitle: String?, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
        }
    }
}

/** Settings list row: leading icon, title, optional subtitle, optional trailing [value] + chevron. */
@Composable
fun SettingsRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onClick).padding(rowPadding()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RowIcon(icon)
        val stacked = LocalWindowInfo.current.containerDpSize.width < 360.dp || LocalDensity.current.fontScale > 1.18f
        if (stacked && value != null) {
            Column(Modifier.weight(1f)) {
                RowTexts(title, subtitle, Modifier)
                Text(value, style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
            }
        } else {
            RowTexts(title, subtitle, Modifier.weight(1f))
            if (value != null) Text(value, Modifier.widthIn(max = 132.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = YunxiaTheme.colors.mutedText)
        }
        Icon(YunxiaIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
    }
}

/** Settings row with a switch; the whole row toggles and exposes switch semantics. */
@Composable
fun SwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(rowPadding()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RowIcon(icon)
        RowTexts(title, subtitle, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Label above a value (detail sheet 属性). [mono] for paths/ETags; [onCopy] adds a copy button. */
@Composable
fun KeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    onCopy: (() -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = YunxiaTheme.colors.mutedText)
            Text(
                value,
                style = if (mono) YunxiaTheme.mono else MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (onCopy != null) {
            IconButton(onClick = onCopy) {
                Icon(YunxiaIcons.Copy, "复制", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** Shimmering placeholder rows while a list loads. */
@Composable
fun SkeletonRow(modifier: Modifier = Modifier, count: Int = 1) {
    val a by rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 0.45f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha",
    )
    val tone = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(modifier.alpha(a)) {
        repeat(count) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(tone))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(0.6f).height(14.dp).clip(CircleShape).background(tone))
                    Box(Modifier.fillMaxWidth(0.35f).height(12.dp).clip(CircleShape).background(tone))
                }
            }
        }
    }
}

@YxPreviews
@Composable
private fun RowsPreview() = YunxiaPreviewTheme {
    Column {
        SettingsRow(YunxiaIcons.Lock, "离开后自动锁定", {}, subtitle = null, value = "1 分钟")
        SwitchRow(YunxiaIcons.Fingerprint, "指纹解锁", true, {}, subtitle = "使用指纹打开云匣")
        KeyValueRow("路径", "oss://my-bucket/photos/IMG_2041.heic", mono = true, onCopy = {})
        KeyValueRow("类型", "JPEG")
        SkeletonRow(count = 2)
    }
}
