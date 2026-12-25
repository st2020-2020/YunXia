package app.yunxia.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import app.yunxia.core.designsystem.component.GalleryEase
import app.yunxia.core.designsystem.icon.YunxiaIcons

internal enum class Tab(val label: String, val icon: ImageVector) {
    Storage("存储", YunxiaIcons.Folder),
    Transfers("传输", YunxiaIcons.Transfer),
    Settings("设置", YunxiaIcons.Settings),
}

/** Slide the whole bar out on drill-down. Tab changes leave the bar mounted. */
@Composable
internal fun NavigationChrome(
    selected: Tab?, count: Int, rail: Boolean, onSelect: (Tab) -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier,
) {
    var last by remember { mutableStateOf(Tab.Storage) }
    if (selected != null) SideEffect { last = selected }
    AnimatedVisibility(
        visible = selected != null,
        modifier = modifier,
        enter = fadeIn(tween(215, easing = GalleryEase)) +
            if (rail) expandHorizontally(tween(245, easing = GalleryEase), expandFrom = Alignment.End)
            else slideInVertically(tween(320, easing = GalleryEase)) { it },
        exit = fadeOut(tween(185, easing = GalleryEase)) +
            if (rail) shrinkHorizontally(tween(205, easing = GalleryEase), shrinkTowards = Alignment.End)
            else slideOutVertically(tween(240, easing = GalleryEase)) { it },
    ) {
        val select: (Tab) -> Unit = { if (selected != null) onSelect(it) }
        val add = { if (selected != null) onAdd() }
        if (rail) GalleryRail(selected ?: last, count, select, add)
        else GalleryNavigation(selected ?: last, count, select, add)
    }
}
