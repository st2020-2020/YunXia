package app.yunxia.feature.browser

import android.app.Application
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FilePage
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.fake.FakeData
import app.yunxia.core.data.fake.FakeObjectRepository
import app.yunxia.core.data.fake.FakeVaults
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class FolderPeekTest {
    private val folder = FileItem.Folder("旅行", FakeData.root.child("旅行"))

    private class Objects(var page: FilePage, var cached: FilePage? = null) : ObjectRepository by FakeObjectRepository() {
        var listed = 0
        override suspend fun cachedPage(location: Location) = cached
        override suspend fun listPage(location: Location, token: String?, pageSize: Int): FilePage {
            listed++
            return page.also { cached = it }
        }
    }

    private fun peeks(objects: Objects) = FolderPeeks(
        RuntimeEnvironment.getApplication(), objects, ThumbnailSource({ _, _ -> null }, { f, px -> "${f.key}@$px" }),
    )

    @Test fun picksTheFirstPhotosAndNeverEncryptedOnes() {
        val secret = FakeData.file("0.jpg", 1).copy(encrypted = true)
        val page = FilePage(listOf(folder, secret, FakeData.file("a.pdf", 1)) + listOf("1.jpg", "2.png", "3.jpg").map { FakeData.file(it, 1) }, null)
        assertEquals(listOf("1.jpg", "2.png"), peekPhotos(page).map { it.name })
    }

    @Test fun captionSaysWhenThereIsMore() {
        assertEquals("空文件夹", peekCaption(0, false))
        assertEquals("7 项", peekCaption(7, false))
        assertEquals("100+ 项", peekCaption(100, true))
    }

    @Test fun listsOnceAndAgainOnlyAfterARefresh() = runTest {
        val objects = Objects(FilePage(listOf(FakeData.file("a.pdf", 1)), null))
        val peeks = peeks(objects)
        assertNull(peeks.known(folder.location))
        val first = peeks.load(folder, photos = true)!!
        assertEquals("1 项", first.caption)
        assertEquals(1, first.papers)
        assertSame(first, peeks.load(folder, photos = true))
        assertSame(first, peeks.known(folder.location))
        assertEquals(1, objects.listed)

        objects.page = FilePage(emptyList(), null)
        peeks.refresh()
        assertEquals("空文件夹", peeks.load(folder, photos = true)!!.caption)
        assertEquals(2, objects.listed)
    }

    @Test fun aFolderChangedElsewhereShowsItsNewContent() = runTest {
        val objects = Objects(FilePage(emptyList(), null))
        val peeks = peeks(objects)
        peeks.load(folder, photos = true)
        // Opening the folder updated the shared page cache.
        objects.cached = FilePage(listOf(FakeData.file("a.pdf", 1), FakeData.file("b.pdf", 1)), "next")
        assertEquals("2+ 项", peeks.load(folder, photos = true)!!.caption)
    }

    @Test fun encryptedFoldersAreNeverListed() = runTest {
        val objects = Objects(FilePage(listOf(FakeData.file("a.jpg", 1)), null))
        assertNull(peeks(objects).load(folder.copy(encrypted = true), photos = true))
        assertEquals(0, objects.listed)
        objects.page = FilePage(emptyList(), null, lockedVault = FakeVaults.locked)
        assertNull(peeks(objects).load(folder, photos = true))
    }

    @Test fun aFailedListingLeavesTheFolderClosed() = runTest {
        val failing = object : ObjectRepository by FakeObjectRepository() {
            override suspend fun cachedPage(location: Location): FilePage? = null
            override suspend fun listPage(location: Location, token: String?, pageSize: Int): FilePage = error("offline")
        }
        val peeks = FolderPeeks(RuntimeEnvironment.getApplication(), failing, ThumbnailSource({ _, _ -> null }, { f, _ -> f.key }))
        assertNull(peeks.load(folder, photos = true))
    }
}
