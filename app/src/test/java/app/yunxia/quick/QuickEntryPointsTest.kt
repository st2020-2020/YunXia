package app.yunxia.quick

import app.yunxia.feature.upload.PhotoAccess
import app.yunxia.feature.upload.Screenshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardOfferGateTest {
    private var stored = 0L
    private val gate = ClipboardOfferGate({ stored }, { stored = it })

    @Test fun aClipIsOfferedUntilItHasBeenShown() {
        assertTrue(gate.shouldOffer(1_000))
        gate.markShown(1_000)
        assertFalse(gate.shouldOffer(1_000))
    }

    @Test fun aNewerClipIsOfferedAgain() {
        gate.markShown(1_000)
        assertTrue(gate.shouldOffer(2_000))
        gate.markShown(2_000)
        assertFalse(gate.shouldOffer(2_000))
        // Copying the older picture again is a new clip with a new timestamp, not the old one.
        assertTrue(gate.shouldOffer(3_000))
    }

    @Test fun clipsWithoutATimestampAreNeverOffered() {
        assertFalse(gate.shouldOffer(0))
        assertFalse(gate.shouldOffer(-1))
    }

    @Test fun onlyImageTypesCount() {
        assertTrue(isImageClip(listOf("image/png")))
        assertTrue(isImageClip(listOf("text/html", "IMAGE/JPEG")))
        assertFalse(isImageClip(listOf("text/plain", "text/uri-list")))
        assertFalse(isImageClip(emptyList()))
    }
}

class ScreenshotDialogStateTest {
    private val shot = Screenshot("content://media/1", "a.png", 10, "image/png", 1_000)

    private fun decide(
        configured: Boolean = true, accountExists: Boolean = true, noAccount: Boolean = false,
        access: PhotoAccess = PhotoAccess.Full, asked: Boolean = false, latest: Screenshot? = shot,
    ) = screenshotDialogState(configured, accountExists, noAccount, access, asked, latest)

    @Test fun unsetTargetComesFirstEvenWithoutPermission() {
        assertEquals(ScreenshotDialogState.NotConfigured(false), decide(configured = false, access = PhotoAccess.None))
        assertEquals(ScreenshotDialogState.NotConfigured(false), decide(accountExists = false))
        assertEquals(ScreenshotDialogState.NotConfigured(true), decide(configured = false, noAccount = true))
    }

    @Test fun missingPermissionAsksBeforeLookingForAScreenshot() {
        assertEquals(ScreenshotDialogState.NeedPermission(false), decide(access = PhotoAccess.None, latest = null))
        assertEquals(ScreenshotDialogState.NeedPermission(true), decide(access = PhotoAccess.None, asked = true, latest = null))
    }

    @Test fun nothingFoundMentionsPartialAccessOnlyWhenItApplies() {
        assertEquals(ScreenshotDialogState.NoScreenshot(false), decide(latest = null))
        assertEquals(ScreenshotDialogState.NoScreenshot(true), decide(access = PhotoAccess.Partial, latest = null))
    }

    @Test fun foundScreenshotIsReady() {
        assertEquals(ScreenshotDialogState.Ready(shot), decide())
        assertEquals(ScreenshotDialogState.Ready(shot), decide(access = PhotoAccess.Partial))
    }

    @Test fun oldScreenshotsAreFlaggedAfterThirtyMinutes() {
        assertFalse(isStaleScreenshot(0, 30 * 60_000L))
        assertTrue(isStaleScreenshot(0, 30 * 60_000L + 1))
    }
}

class QuickOutcomeMessageTest {
    @Test fun startedMessageFollowsTheLinkSetting() {
        assertEquals("已开始上传 3 个文件，完成后自动复制链接", QuickOutcome.Started(3, true).message())
        assertEquals("已开始上传 1 个文件", QuickOutcome.Started(1, false).message())
    }

    @Test fun notConfiguredExplainsThatTheUserMustTryAgain() {
        assertTrue(QuickOutcome.NotConfigured(false).message().contains("请再试一次"))
        assertTrue(QuickOutcome.NotConfigured(true).message().contains("添加账号"))
        assertEquals("出错了", QuickOutcome.Failed("出错了").message())
    }
}
