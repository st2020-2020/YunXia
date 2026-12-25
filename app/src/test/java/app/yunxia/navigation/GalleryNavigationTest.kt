package app.yunxia.navigation

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.yunxia.core.designsystem.theme.YunxiaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class GalleryNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bottomBarKeepsOneSelection() = checkSelection(rail = false)

    @Test fun railKeepsOneSelection() = checkSelection(rail = true)

    @Test
    fun dockStaysWithinOneFileRowAndKeepsTouchTargetsOnNarrowScreens() {
        var width by mutableStateOf(390.dp)
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            YunxiaTheme {
                Column(Modifier.width(width)) { GalleryNavigation(Tab.Storage, 0, {}, {}) }
            }
        }
        for (available in listOf(390.dp, 320.dp, 240.dp)) {
            compose.runOnIdle { width = available }
            val bounds = Tab.entries.map {
                compose.onNodeWithContentDescription(it.label).fetchSemanticsNode().boundsInRoot
            }
            for (box in bounds) {
                assertTrue(box.width / density >= 48f)
                assertTrue(box.height / density in 47.5f..60.5f)
            }
            assertTrue((bounds.last().right - bounds.first().left) / density <= 240.5f)
        }
    }

    @Test
    fun dockDragWaitsForReleaseAndCancelDoesNotNavigate() {
        val selections = mutableListOf<Tab>()
        compose.setContent {
            YunxiaTheme {
                var selected by remember { mutableStateOf(Tab.Storage) }
                GalleryNavigation(selected, 125, { selections.add(it); selected = it }, {})
            }
        }
        val first = compose.onNodeWithContentDescription(Tab.Storage.label)
        val last = compose.onNodeWithContentDescription(Tab.Settings.label)
        compose.onNodeWithText("99+").assertIsDisplayed()
        first.performTouchInput {
            down(center)
            moveBy(Offset(60.dp.toPx(), 0f))
            moveBy(Offset(70.dp.toPx(), 0f))
        }
        first.assertIsSelected()
        last.assertIsNotSelected()
        first.performTouchInput { cancel() }
        compose.runOnIdle { assertTrue(selections.isEmpty()) }
        first.performTouchInput {
            down(center)
            moveBy(Offset(130.dp.toPx(), 0f))
            up()
        }
        last.assertIsSelected()
        compose.runOnIdle { assertEquals(listOf(Tab.Settings), selections) }
        last.performTouchInput {
            down(center)
            moveBy(Offset(-130.dp.toPx(), 0f))
            moveBy(Offset(70.dp.toPx(), 0f))
            up()
        }
        compose.onNodeWithContentDescription(Tab.Transfers.label).assertIsSelected()
        compose.runOnIdle { assertEquals(listOf(Tab.Settings, Tab.Transfers), selections) }
    }

    @Test
    fun lastTapWinsWhileRestoringFolder() {
        lateinit var nav: NavHostController
        val folder = BrowserRoute("sample", "cn-shanghai", "docs/")
        compose.setContent {
            YunxiaTheme {
                nav = rememberNavController()
                TestTabHost(nav)
            }
        }
        compose.runOnIdle { nav.navigate(folder) }
        compose.onNodeWithText(folder.prefix).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        for (target in listOf(Tab.Transfers, Tab.Settings, Tab.Storage, Tab.Transfers, Tab.Settings)) {
            compose.onNodeWithContentDescription(target.label).performTouchInput { click() }
            compose.mainClock.advanceTimeBy(48)
            compose.onNodeWithContentDescription(target.label).assertIsSelected()
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("偏好设置").assertIsDisplayed()
        compose.onNodeWithContentDescription(Tab.Storage.label).performTouchInput { click() }
        compose.onNodeWithText(folder.prefix).assertIsDisplayed()
        compose.runOnIdle { assertEquals(folder, nav.currentBackStackEntry!!.toRoute<BrowserRoute>()) }
    }

    private fun checkSelection(rail: Boolean) {
        compose.setContent {
            YunxiaTheme {
                var selected by remember { mutableStateOf(Tab.Storage) }
                if (rail) GalleryRail(selected, 0, { selected = it }, {})
                else GalleryNavigation(selected, 0, { selected = it }, {})
            }
        }
        fun node(tab: Tab) = compose.onNodeWithContentDescription(tab.label)
        val storage = node(Tab.Storage)
        val transfers = node(Tab.Transfers)
        val settings = node(Tab.Settings)
        val track = transfers.markerPixel()
        val indicator = storage.markerPixel()
        assertNotEquals(indicator, track)
        compose.mainClock.autoAdvance = false

        // A pressed but unselected tab must not paint a second pill.
        transfers.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(160)
        storage.assertIsSelected()
        transfers.assertIsNotSelected()
        assertEquals(track, transfers.markerPixel())
        transfers.performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(400)
        storage.assertIsSelected()
        assertEquals(indicator, storage.markerPixel())
        transfers.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(32)
        transfers.assertIsSelected()

        // Interrupt the slide, reverse it, then reselect the current tab before it settles.
        for (target in listOf(settings, storage, settings, transfers, transfers)) {
            target.performTouchInput { click() }
            compose.mainClock.advanceTimeBy(48)
            compose.onAllNodes(isSelected()).assertCountEquals(1)
            target.assertIsSelected()
        }
        compose.mainClock.advanceTimeBy(900)
        assertEquals(indicator, transfers.markerPixel())
        for (other in listOf(storage, settings)) {
            assertEquals(track, other.markerPixel())
        }
    }

    // Just inside the top edge, where neither icon nor label reaches.
    private fun SemanticsNodeInteraction.markerPixel() = captureToImage().toPixelMap().let { it[it.width / 2, (it.height * .08f).toInt()] }
}
