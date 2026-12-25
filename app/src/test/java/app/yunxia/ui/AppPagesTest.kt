package app.yunxia.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModelProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FilePage
import app.yunxia.core.data.LocalDataGraph
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.fake.FakeAccountRepository
import app.yunxia.core.data.fake.FakeBackupRepository
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeDataGraph
import app.yunxia.core.data.fake.FakeObjectRepository
import app.yunxia.core.data.fake.FakeSettingsRepository
import app.yunxia.core.data.fake.FakeVaultRepository
import app.yunxia.core.data.fake.FakeVaults
import app.yunxia.core.designsystem.AppChrome
import app.yunxia.core.designsystem.LocalAppChrome
import app.yunxia.core.designsystem.theme.YunxiaTheme
import app.yunxia.feature.browser.BrowserViewModel
import app.yunxia.feature.browser.ViewMode
import app.yunxia.navigation.ExternalRequests
import app.yunxia.navigation.UploadCoordinator
import app.yunxia.navigation.YunxiaRoot
import app.yunxia.quick.ClipboardImageOffer
import app.yunxia.update.AppUpdates
import app.yunxia.update.UpdateMode
import app.yunxia.update.UpdateRecord
import kotlinx.serialization.json.Json
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config as Robo
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The real app shell on sample data. Set YUNXIA_SHOTS to a directory to keep pictures of every page, and
 * YUNXIA_SHOT_PHOTOS to one with JPEGs to use real photos instead of plain colours.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Robo(application = Application::class, sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class AppPagesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val home = Location(FakeData.bucket)
    private val photos = listOf("coast", "dune", "lake", "snow", "star", "terrace", "pine", "city")
    private val photoDir by lazy { System.getenv("YUNXIA_SHOT_PHOTOS")?.let(::File) ?: samplePhotos() }

    /** Plain two-colour pictures, so the pages load real files and never touch the network. */
    private fun samplePhotos(): File {
        val dir = File(compose.activity.cacheDir, "photos").apply { mkdirs() }
        photos.forEachIndexed { i, name ->
            val picture = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
            Canvas(picture).apply {
                drawColor(Color.HSVToColor(floatArrayOf(i * 45f, .55f, .80f)))
                drawRect(0f, 200f, 320f, 320f, Paint().apply { color = Color.HSVToColor(floatArrayOf(i * 45f + 30f, .60f, .45f)) })
            }
            File(dir, "$name.jpg").outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        return dir
    }

    private inner class SampleObjects : ObjectRepository by FakeObjectRepository() {
        private fun file(folder: Location, name: String, size: Long) = FakeData.file(name, size, folder.prefix)

        private fun page(at: Location): FilePage = when (at.prefix) {
            "" -> FilePage(
                listOf("家庭相册", "旅行", "私密", "工作文档", "手机备份", "素材").map {
                    FileItem.Folder(it, home.child(it), encrypted = it == "私密")
                } + file(at, "说明.md", 4_096),
                null,
            )
            home.child("旅行").prefix -> FilePage(
                listOf("云南", "新疆").map { FileItem.Folder(it, at.child(it)) } + listOf(
                    file(at, "01-coast.jpg", 11_300_000), file(at, "02-dune.jpg", 7_900_000), file(at, "03-lake.jpg", 6_100_000),
                    file(at, "04-snow.jpg", 8_400_000), file(at, "05-star.mp4", 412_000_000), file(at, "06-行程单.pdf", 1_200_000),
                    file(at, "07-花费明细.xlsx", 86_000), file(at, "08-terrace.jpg", 9_700_000), file(at, "09-pine.jpg", 5_500_000),
                    file(at, "10-city.jpg", 4_100_000),
                ),
                "more",
            )
            home.child("工作文档").prefix -> FilePage(listOf(file(at, "周报.docx", 20_000), file(at, "预算.xlsx", 40_000)), null)
            home.child("家庭相册").prefix -> FilePage(listOf(file(at, "a-terrace.jpg", 1), file(at, "b-lake.jpg", 1)), null)
            home.child("素材").prefix -> FilePage(emptyList(), null)
            else -> FilePage(listOf(file(at, "a-snow.jpg", 1), file(at, "b-city.jpg", 1)), null)
        }

        override suspend fun cachedPage(location: Location) = page(location)
        override suspend fun listPage(location: Location, token: String?, pageSize: Int) = page(location)
        override fun previewUrl(bucket: app.yunxia.core.oss.BucketRef, key: String, process: String?) =
            checkNotNull(thumbnailUrl(FakeData.file(key.substringAfterLast('/'), 1), 0)) { "No sample picture for $key" }
        override suspend fun details(bucket: app.yunxia.core.oss.BucketRef, key: String) =
            app.yunxia.core.data.FileDetails(
                FakeData.file(key.substringAfterLast('/'), 11_300_000, key.substringBeforeLast('/') + "/"), "image/jpeg", null, emptyMap(), null, null, 2560 to 1440,
            )
        override fun thumbnailUrl(file: FileItem.File, sizePx: Int): String? {
            val photo = photos.firstOrNull { it in file.name } ?: return null
            return File(photoDir, "$photo.jpg").toURI().toString()
        }
    }

    /** The chosen layout outlives a page on purpose, and so would outlive a test. */
    @Before fun startWithTheGrid() {
        BrowserViewModel.lastViewMode = ViewMode.Grid
    }

    private fun open(dark: Boolean = false, fontScale: Float = 1f, signedIn: Boolean = true, backup: BackupStatus = BackupStatus(BackupState.Running, runDone = 128, runTotal = 342)) {
        val app = compose.activity.application
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        // The shell checks for updates when it opens. A test must not go online.
        val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
        app.getSharedPreferences("app_updates", 0).edit()
            .putString("state", Json.encodeToString(UpdateRecord(version, UpdateMode.Manual))).commit()
        val graph = FakeDataGraph(
            accounts = if (signedIn) FakeAccountRepository() else FakeAccountRepository(emptyList()),
            objects = SampleObjects(), backup = FakeBackupRepository(status = backup),
            settings = FakeSettingsRepository(AppSettings(showThumbnails = true)),
            vaults = FakeVaultRepository(listOf(FakeVaults.locked)),
        )
        compose.setContent {
            YunxiaTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalDataGraph provides graph, LocalAppChrome provides AppChrome(),
                    LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    YunxiaRoot(
                        ViewModelProvider(compose.activity)[UploadCoordinator::class.java], compose.activity, AppUpdates(app),
                        openUpdate = false, ExternalRequests(), ClipboardImageOffer(app),
                    ) {}
                }
            }
        }
        settle()
    }

    /** Thumbnails decode off the main thread, outside the test clock. */
    private fun settle() = repeat(6) {
        compose.waitForIdle()
        Thread.sleep(120)
        compose.mainClock.advanceTimeBy(300)
    }

    private fun shoot(name: String) {
        val dir = System.getenv("YUNXIA_SHOTS")?.let(::File) ?: return
        // Coil starts its cross-fade with the first frame that draws a picture.
        compose.onRoot().captureToImage()
        Thread.sleep(350)
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        dir.mkdirs()
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun folder(name: String): SemanticsNodeInteraction = compose.onNode(hasContentDescription("$name，", substring = true))

    @Test fun pagesInLightTheme() = tour(dark = false)

    @Test fun pagesInDarkTheme() = tour(dark = true)

    private fun tour(dark: Boolean) {
        val theme = if (dark) "dark" else "light"
        open(dark)
        folder("旅行").assertIsDisplayed()
        shoot("1-home-$theme")
        compose.onNodeWithContentDescription("传输").performClick().assertIsSelected()
        settle()
        shoot("3-transfers-$theme")
        compose.onNodeWithContentDescription("设置").performClick().assertIsSelected()
        settle()
        shoot("4-settings-$theme")
        compose.onNodeWithContentDescription("存储").performClick()
        settle()
        folder("旅行").performClick()
        settle()
        compose.onNodeWithText("上传到这里").assertIsDisplayed()
        shoot("2-folder-$theme")
        compose.onNodeWithContentDescription("返回").performClick()
        settle()
        folder("旅行").assertIsDisplayed()
    }

    @Test fun openingAFolderCarriesItsPhotosToThePage() {
        open()
        compose.mainClock.autoAdvance = false
        folder("旅行").performClick()
        for (i in 0..7) {
            compose.mainClock.advanceTimeBy(48)
            shoot("open-$i")
        }
        compose.mainClock.autoAdvance = true
        settle()
        compose.onNodeWithText("上传到这里").assertIsDisplayed()
    }

    @Test fun longPressSelectsAndTheListKeepsTheSameFiles() {
        open()
        folder("旅行").performClick()
        settle()
        compose.onNode(hasContentDescription("01-coast.jpg，", substring = true)).performTouchInput { longClick() }
        settle()
        compose.onNodeWithText("已选 1 项").assertIsDisplayed()
        shoot("5-selection")
        compose.onNodeWithContentDescription("退出多选").performClick()
        settle()
        compose.onNodeWithContentDescription("切换为列表").performClick()
        settle()
        compose.onNodeWithText("01-coast.jpg").assertIsDisplayed()
        shoot("6-list")
    }

    @Test fun aLockedVaultAsksForItsPassword() {
        open(backup = BackupStatus(BackupState.Idle))
        folder("私密").performClick()
        settle()
        shoot("7-vault")
        compose.onNodeWithText("使用指纹或锁屏密码解锁").assertIsDisplayed()
        compose.onNodeWithText("改用保险箱密码").performClick()
        settle()
        compose.onNodeWithText("解锁").assertIsDisplayed()
    }

    @Test fun aPhotoOpensOnItsFoldersFront() {
        open()
        folder("旅行").performClick()
        settle()
        compose.onNode(hasContentDescription("01-coast.jpg，", substring = true)).performClick()
        settle()
        compose.onNodeWithText("下载").assertIsDisplayed()
        shoot("8-preview")
    }

    @Test fun addingOffersUploadFolderAndVault() {
        open()
        compose.onNodeWithContentDescription("上传或新建").performClick()
        settle()
        compose.onNodeWithText("新建加密保险箱").assertIsDisplayed()
    }

    @Test @Robo(qualifiers = "w320dp-h640dp-xhdpi")
    fun narrowScreenWithLargeText() {
        open(fontScale = 1.4f)
        folder("家庭相册").assertIsDisplayed()
        shoot("9-narrow-home")
        compose.onNodeWithContentDescription("设置").performClick().assertIsSelected()
        settle()
        shoot("9-narrow-settings")
    }

    @Test @Robo(qualifiers = "w800dp-h390dp-land-xhdpi")
    fun landscapeUsesTheRail() {
        open()
        compose.onNodeWithContentDescription("存储").assertIsSelected()
        shoot("9-landscape")
    }

    @Test fun secondaryPagesOpenFromTheHomePage() {
        open()
        fun visit(shot: String, back: Boolean = true, go: () -> Unit) {
            go()
            settle()
            shoot(shot)
            if (back) compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            settle()
        }
        visit("s-search") { compose.onNodeWithContentDescription("搜索当前空间").performClick() }
        visit("s-backup") { compose.onNodeWithText("正在备份 128 / 342", useUnmergedTree = true).performClick() }
        compose.onNodeWithContentDescription("设置").performClick()
        settle()
        visit("s-vaults") { compose.onNodeWithText("保险箱").performClick() }
        visit("s-security") { compose.onNodeWithText("安全体检").performClick() }
        visit("s-accounts") { compose.onNodeWithText("切换或添加账号").performClick() }
        visit("s-spaces", back = false) { compose.onNodeWithText("当前空间").performClick() }
    }

    @Test fun welcomeComesFirstWithoutAnAccount() {
        open(signedIn = false)
        shoot("s-welcome")
    }

    @Test fun anEmptyFolderAndTheDetailsOfAFileStayUsable() {
        open(backup = BackupStatus(BackupState.Idle))
        folder("素材").performClick()
        settle()
        compose.onNodeWithText("这个文件夹是空的").assertIsDisplayed()
        shoot("s-empty")
        compose.onNodeWithContentDescription("返回").performClick()
        settle()
        folder("工作文档").performClick()
        settle()
        compose.onNodeWithContentDescription("更多操作：周报.docx").performClick()
        settle()
        shoot("s-details")
    }
}
