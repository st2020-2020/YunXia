package app.yunxia.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.toRoute

@Composable
internal fun TestTabHost(nav: NavHostController, onClick: () -> Unit = {}) {
    val entry by nav.currentBackStackEntryAsState()
    val select: (Tab) -> Unit = nav::switchTab
    val secondary: @Composable (Tab) -> Unit = {
        Text(if (it == Tab.Transfers) "任务列表" else "偏好设置", Modifier.fillMaxSize().clickable(onClick = onClick))
    }
    Column(Modifier.fillMaxSize()) {
        PageNavigation(nav, BucketsRoute, Modifier.weight(1f).testTag("page")) {
            composable<BucketsRoute> {
                MainPages(it, true, select, secondary) { Text("首页", Modifier.fillMaxSize()) }
            }
            composable<BrowserRoute> { folder ->
                MainPages(folder, true, select, secondary) {
                    Text(folder.toRoute<BrowserRoute>().prefix, Modifier.fillMaxSize().clickable(onClick = onClick))
                }
            }
            composable<HistoryRoute> { Text("历史记录", Modifier.fillMaxSize().testTag("history")) }
        }
        NavigationChrome(entry?.selectedTab(), 0, rail = false, onSelect = select, onAdd = {})
    }
}
