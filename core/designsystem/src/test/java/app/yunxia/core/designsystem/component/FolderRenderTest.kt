package app.yunxia.core.designsystem.component

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.yunxia.core.designsystem.theme.TintRole
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.core.designsystem.theme.tint
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.test.ExperimentalTestApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class FolderRenderTest {
    // Tests stop endless animations by default. The falling photos are one, and are checked below.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val compose = createComposeRule(effectContext = object : InfiniteAnimationPolicy {
        override suspend fun <R> onInfiniteOperation(block: suspend () -> R): R = block()
    })

    private fun cover(name: String): FolderCover? =
        System.getenv("YUNXIA_SHOT_PHOTOS")?.let { File(it, "$name.jpg") }?.takeIf { it.exists() }
            ?.let { FolderCover.of(BitmapFactory.decodeFile(it.path), name) }

    private fun shoot(name: String) {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = System.getenv("YUNXIA_SHOTS") ?: return
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun gallery(dark: Boolean) {
        val photos = listOf("coast", "dune", "lake", "star", "pine").mapNotNull(::cover)
        compose.setContent {
            YunxiaTheme(darkTheme = dark) {
                Column(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(20.dp, 50.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    val backup = TintRole.Backup.tint
                    FrostedFolder(backup, covers = photos.takeLast(3), wide = true) { FolderLabel("手机备份", "还剩 214 张", backup) }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        val travel = TintRole.Travel.tint
                        FrostedFolder(travel, Modifier.weight(1f), photos.take(2).reversed()) { FolderLabel("旅行", "128 项", travel) }
                        val family = TintRole.Family.tint
                        FrostedFolder(family, Modifier.weight(1f), photos.take(1), tab = FolderTab.End) { FolderLabel("家庭相册", "100+ 项", family) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        val vault = TintRole.Vault.tint
                        FrostedFolder(
                            vault, Modifier.weight(1f),
                            front = { VaultDial(Modifier.align(Alignment.TopEnd).padding(top = 1.dp, end = 12.dp)) },
                        ) { FolderLabel("私密", "保险箱已锁", vault) }
                        val docs = TintRole.Docs.tint
                        FrostedFolder(docs, Modifier.weight(1f), papers = 2, tab = FolderTab.Middle) { FolderLabel("工作文档", "31 项", docs) }
                    }
                    Row { listOf("2024", "2025", "2026", "云南", "照片", "docs").forEach { Box(Modifier.padding(4.dp)) { FolderGlyph(YunxiaTheme.tints.of(it)) } } }
                }
            }
        }
        shoot(if (dark) "folders-dark" else "folders-light")
    }

    @Test fun foldersRenderInLightTheme() = gallery(dark = false)

    @Test fun foldersRenderInDarkTheme() = gallery(dark = true)

    @Test fun photosFallIntoTheBackupFolderAndTheFrontGivesWay() {
        val photos = listOf("coast", "dune", "lake", "star").mapNotNull(::cover)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            YunxiaTheme {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(20.dp, 120.dp)) {
                    BackupFolder("手机备份", "正在备份 128 / 342", .37f, running = true, photos, {}, action = YxAction("暂停") {})
                }
            }
        }
        repeat(6) { i ->
            compose.mainClock.advanceTimeBy(480)
            shoot("fall-$i")
        }
        assertEquals(0f, frontGive(.4f))
        assertTrue(frontGive(.62f) > 10f)
        assertEquals(0f, frontGive(1f))
    }
}
