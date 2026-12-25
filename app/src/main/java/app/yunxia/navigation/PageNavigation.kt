package app.yunxia.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.toRoute
import app.yunxia.core.designsystem.LocalSharedPage
import app.yunxia.core.designsystem.SharedPage
import app.yunxia.core.designsystem.component.GalleryEase

@OptIn(ExperimentalSharedTransitionApi::class)
private val LocalSharedScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

/**
 * Push a detail above the parent. Reverse the same two paths on toolbar or system back. Between folders the pages
 * only fade: their photos and the folder's front carry the movement.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun PageNavigation(
    nav: NavHostController,
    start: Any,
    modifier: Modifier = Modifier,
    graph: NavGraphBuilder.() -> Unit,
) {
    SharedTransitionLayout(modifier) {
        CompositionLocalProvider(LocalSharedScope provides this) {
            NavHost(
                navController = nav,
                startDestination = start,
                enterTransition = {
                    if (opensFolder()) fadeIn(tween(260, easing = GalleryEase))
                    else slideIntoContainer(SlideDirection.Start, tween(320, easing = GalleryEase))
                },
                exitTransition = {
                    if (opensFolder()) fadeOut(tween(200, easing = GalleryEase))
                    else slideOutOfContainer(SlideDirection.Start, tween(320, easing = GalleryEase)) { it / 4 }
                },
                popEnterTransition = {
                    if (opensFolder()) fadeIn(tween(240, easing = GalleryEase))
                    else slideIntoContainer(SlideDirection.End, tween(290, easing = GalleryEase)) { it / 4 }
                },
                popExitTransition = {
                    if (opensFolder()) fadeOut(tween(200, easing = GalleryEase))
                    else slideOutOfContainer(SlideDirection.End, tween(290, easing = GalleryEase))
                },
                builder = graph,
            )
        }
    }
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.opensFolder() = initialState.isFolder() && targetState.isFolder()

private fun NavBackStackEntry.isFolder() = destination.hasRoute(BucketsRoute::class) ||
    (destination.hasRoute(BrowserRoute::class) && !toRoute<BrowserRoute>().search)

/** Folder pages share photos and fronts with the page they were opened from. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun AnimatedContentScope.FolderScope(content: @Composable () -> Unit) {
    val shared = LocalSharedScope.current
    val page = remember(shared, this) { shared?.let { SharedPage(it, this) } }
    CompositionLocalProvider(LocalSharedPage provides page, content = content)
}
