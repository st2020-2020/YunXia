package app.yunxia.navigation

import android.app.Application
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeDataGraph
import app.yunxia.core.data.fake.FakeTransferRepository
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.feature.transfer.TransfersScreen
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
class TabSwipeNavigationTest {
    @get:Rule val compose = createComposeRule()

    private fun TouchInjectionScope.page(forward: Boolean) {
        val dx = width * if (forward) .28f else -.28f
        swipe(center + Offset(dx, 0f), center - Offset(dx, 0f), 300)
    }

    @Test fun roundTripRestoresTheDirectoryAndNeverWrapsOrClicksARow() {
        val folder = BrowserRoute("sample", "cn-shanghai", "docs/")
        lateinit var nav: NavHostController
        var clicks = 0
        compose.setContent {
            YunxiaTheme {
                nav = rememberNavController()
                TestTabHost(nav) { clicks++ }
            }
        }
        compose.runOnIdle { nav.navigate(folder) }
        fun move(forward: Boolean, tab: Tab, expected: String) {
            compose.onNodeWithTag("page").performTouchInput { page(forward) }
            compose.onNodeWithContentDescription(tab.label).assertIsSelected()
            compose.onNodeWithText(expected).assertIsDisplayed()
        }
        move(false, Tab.Storage, folder.prefix)
        move(true, Tab.Transfers, "任务列表")
        move(true, Tab.Settings, "偏好设置")
        move(true, Tab.Settings, "偏好设置")
        move(false, Tab.Transfers, "任务列表")
        move(false, Tab.Storage, folder.prefix)
        compose.runOnIdle {
            assertEquals(0, clicks)
            assertEquals(folder, nav.currentBackStackEntry!!.toRoute<BrowserRoute>())
        }
    }

    @Test fun shortcutsAndDetailBackRestoreTheTabAndTheFolderBelowIt() {
        val folder = BrowserRoute("sample", "cn-shanghai", "saved/")
        lateinit var nav: NavHostController
        compose.setContent {
            YunxiaTheme {
                nav = rememberNavController()
                TestTabHost(nav)
            }
        }
        compose.runOnIdle { nav.navigate(folder) }
        compose.runOnIdle { nav.switchTab(Tab.Settings) }
        compose.onNodeWithText("偏好设置").assertIsDisplayed()
        compose.runOnIdle { nav.navigate(HistoryRoute) }
        compose.onNodeWithText("历史记录").assertIsDisplayed()
        compose.runOnIdle { nav.popBackStack() }
        compose.onNodeWithContentDescription(Tab.Settings.label).assertIsSelected()
        compose.onNodeWithText("偏好设置").assertIsDisplayed()
        compose.runOnIdle { nav.navigate(folder.copy(search = true, prefix = "query/")) }
        compose.onNodeWithText("query/").assertIsDisplayed()
        compose.runOnIdle { nav.switchTab(Tab.Transfers) }
        compose.onNodeWithContentDescription(Tab.Transfers.label).assertIsSelected()
        compose.onNodeWithText("任务列表").assertIsDisplayed()
        compose.onNodeWithContentDescription(Tab.Storage.label).performClick()
        compose.onNodeWithText(folder.prefix).assertIsDisplayed()
        compose.runOnIdle { assertEquals(folder, nav.currentBackStackEntry!!.toRoute<BrowserRoute>()) }
    }

    @Test fun swipingAcrossAFinishedTransferNavigatesAndKeepsTheRecord() {
        val upload = FakeData.transfers.first()
        val done = upload.copy(
            status = TransferStatus.Completed, doneBytes = upload.totalBytes,
            finishedAtMillis = upload.createdAtMillis + 1_000,
        )
        val graph = FakeDataGraph(transfers = FakeTransferRepository(listOf(done)))
        val requests = mutableListOf<Tab>()
        compose.setContent {
            YunxiaTheme {
                CompositionLocalProvider(LocalDataGraph provides graph) {
                    Box(Modifier.fillMaxSize().tabSwipes(Tab.Transfers) { requests.add(it) }) {
                        TransfersScreen(onOpenLocation = {})
                    }
                }
            }
        }
        val row = compose.onNodeWithText(done.displayName).assertIsDisplayed()
        row.performTouchInput { page(true) }
        row.performTouchInput { page(false) }
        compose.runOnIdle { assertEquals(listOf(Tab.Settings, Tab.Storage), requests) }
        row.assertIsDisplayed().performClick()
        compose.onNodeWithText("移除记录").performScrollTo().assertIsDisplayed()
    }

    @Test fun childDragShortSwipeBackEdgeCancelAndHiddenNavigationDoNotSwitchTabs() {
        var enabled by mutableStateOf(true)
        var childDrags = 0
        val requests = mutableListOf<Tab>()
        compose.setContent {
            Column(Modifier.fillMaxSize().testTag("all").tabSwipes(if (enabled) Tab.Storage else null) {
                requests.add(it)
            }) {
                Box(Modifier.fillMaxWidth().height(96.dp).testTag("space").pointerInput(Unit) {
                    detectHorizontalDragGestures { _, _ -> childDrags++ }
                })
            }
        }
        compose.onNodeWithTag("space").performTouchInput { page(true) }
        val all = compose.onNodeWithTag("all")
        all.performTouchInput {
            swipe(center, center - Offset(width * .07f, 0f), 360)
            swipe(center, center - Offset(width * .14f, height * .28f), 340)
            swipe(Offset(width - 2f, center.y), center, 320)
            down(center)
            moveBy(Offset(-width * .33f, 0f))
            cancel()
        }
        compose.runOnIdle { enabled = false }
        all.performTouchInput { page(true) }
        compose.runOnIdle {
            assertTrue(childDrags > 0)
            assertTrue(requests.isEmpty())
        }
    }
}
