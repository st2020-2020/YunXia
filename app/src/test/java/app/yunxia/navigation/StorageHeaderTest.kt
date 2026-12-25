package app.yunxia.navigation

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.fake.FakeBucketRepository
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeDataGraph
import app.yunxia.core.designsystem.AppChrome
import app.yunxia.core.designsystem.LocalAppChrome
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.feature.browser.BucketsScreen
import org.junit.Assert.assertEquals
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
class StorageHeaderTest {
    @get:Rule val compose = createComposeRule()

    private fun home(graph: FakeDataGraph, onTab: (Tab) -> Unit, chrome: AppChrome = AppChrome(), onSearch: (Location) -> Unit = {}) {
        compose.setContent {
            YunxiaTheme {
                CompositionLocalProvider(LocalDataGraph provides graph, LocalAppChrome provides chrome) {
                    Box(Modifier.fillMaxSize().tabSwipes(Tab.Storage, onSelect = onTab)) {
                        BucketsScreen(
                            onOpenLocation = {}, onOpenPreview = { _, _ -> }, onShareLink = { _, _ -> },
                            onUpload = {}, onAddAccount = {}, onManageAccounts = {}, onSearch = onSearch,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun singleSpaceHeaderLetsHorizontalSwipesChangeTabs() {
        val tabs = mutableListOf<Tab>()
        home(FakeDataGraph(buckets = FakeBucketRepository(FakeData.buckets.take(1))), { tabs.add(it) })
        compose.onNodeWithText(FakeData.bucket.name).performTouchInput {
            swipe(center + Offset(width * .35f, 0f), center - Offset(width * .35f, 0f), 300)
        }
        compose.runOnIdle { assertEquals(listOf(Tab.Transfers), tabs) }
    }

    @Test
    fun bothSpacesRemainVisibleDuringTheSlide() {
        home(FakeDataGraph(), {})
        val first = compose.onNodeWithText(FakeData.bucket.name).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        first.performTouchInput { swipeLeft() }
        compose.mainClock.advanceTimeBy(80)
        // The old space's search button and the new space's leading name should meet in-frame.
        val incoming = compose.onNodeWithText(FakeData.blogBucket.name).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val buttons = compose.onAllNodesWithContentDescription("搜索当前空间").fetchSemanticsNodes()
        assertTrue(buttons.any {
            val bounds = it.boundsInRoot
            bounds.width > 0 && bounds.right <= incoming.left
        })
        compose.mainClock.advanceTimeBy(320)
        compose.onNodeWithContentDescription("搜索当前空间").assertIsDisplayed()
    }

    @Test
    fun headerSwipesToTheNextSpaceAndKeepsItsActions() {
        var search: Location? = null
        val tabs = mutableListOf<Tab>()
        val chrome = AppChrome()
        home(FakeDataGraph(), { tabs.add(it) }, chrome) { search = it }
        compose.onNodeWithText(FakeData.bucket.name).assertIsDisplayed().performTouchInput { swipeLeft() }
        compose.onNodeWithText(FakeData.blogBucket.name).assertIsDisplayed()
        compose.runOnIdle { assertTrue(tabs.isEmpty()) }
        compose.onNodeWithContentDescription("搜索当前空间").performClick()
        compose.runOnIdle { assertEquals(FakeData.blogBucket, search?.bucket) }
        val files = compose.onNodeWithText("全部文件")
        compose.onNodeWithText("常用").performClick().assertIsSelected()
        compose.onNodeWithText("浏览全部文件").performClick()
        files.assertIsSelected()
        // The dock's add button acts on the page in front, also after the space has changed.
        compose.runOnIdle { chrome.onAdd!!.invoke() }
        compose.onNodeWithText("新建文件夹").assertIsDisplayed()
    }
}
