package app.yunxia.core.designsystem

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * App-level chrome a screen may influence. The browser hides the bottom navigation while
 * multi-select shows its own action bar (set back to false when selection ends or the screen leaves).
 */
class AppChrome {
    var bottomBarHidden by mutableStateOf(false)

    /** Height covered by the floating navigation, system bar included. Lists end their content above it. */
    var dockInset: Dp by mutableStateOf(0.dp)

    /** What the round add button does on the page in front; null falls back to a plain upload. */
    var onAdd: (() -> Unit)? by mutableStateOf(null)
}

val LocalAppChrome = staticCompositionLocalOf { AppChrome() }

/**
 * Lets a folder and the page it opens share their photos and front. Provided by the navigation host; without it
 * (previews, dialogs) the modifiers below do nothing.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
class SharedPage(val scope: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

val LocalSharedPage = staticCompositionLocalOf<SharedPage?> { null }

private val travel = spring<Rect>(dampingRatio = .78f, stiffness = 320f, visibilityThreshold = Rect.VisibilityThreshold)

private val Rect.Companion.VisibilityThreshold get() = Rect(.5f, .5f, .5f, .5f)

/**
 * The same photo in a folder and in the grid behind it. It rests at [rest] degrees here and comes from, or
 * leaves to, [away] degrees: a print stands askew in its folder and straightens while it flies to the grid.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedPhoto(key: String?, rest: Float, away: Float): Modifier {
    val page = LocalSharedPage.current
    if (page == null || key.isNullOrEmpty()) return if (rest == 0f) this else graphicsLayer { rotationZ = rest }
    val angle = page.visibility.transition.animateFloat({ spring(.8f, Spring.StiffnessMediumLow) }, label = "Photo angle") {
        if (it == EnterExitState.Visible) rest else away
    }
    return with(page.scope) {
        this@sharedPhoto.sharedElement(
            rememberSharedContentState("photo:$key"), page.visibility,
            boundsTransform = { _, _ -> travel }, zIndexInOverlay = 1f,
        )
    }.graphicsLayer { rotationZ = angle.value }
}

/** The frosted front of a folder drops to the bottom of the page and becomes its toolbar. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedFront(key: String?): Modifier {
    val page = LocalSharedPage.current
    if (page == null || key.isNullOrEmpty()) return this
    return with(page.scope) {
        this@sharedFront.sharedBounds(
            rememberSharedContentState("front:$key"), page.visibility,
            enter = fadeIn(), exit = fadeOut(), boundsTransform = { _, _ -> travel },
            resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds, zIndexInOverlay = 2f,
        )
    }
}
