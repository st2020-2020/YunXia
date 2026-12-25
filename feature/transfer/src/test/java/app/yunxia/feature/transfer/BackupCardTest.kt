package app.yunxia.feature.transfer

import app.yunxia.core.data.BackupState
import app.yunxia.core.data.BackupStatus
import app.yunxia.core.data.BackupToggle
import app.yunxia.core.data.backupCardOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCardTest {
    @Test
    fun hiddenWhenNothingIsHappening() {
        listOf(BackupState.Off, BackupState.Idle, BackupState.NeedsPermission).forEach {
            assertNull(backupCardOf(BackupStatus(it)))
        }
    }

    @Test
    fun runningShowsProgressAndPause() {
        val ui = backupCardOf(BackupStatus(BackupState.Running, runDone = 30, runTotal = 120))!!
        assertEquals("正在备份 30 / 120", ui.stateText)
        assertEquals(0.25f, ui.progress!!, 0.0001f)
        assertEquals(BackupToggle.Pause, ui.toggle)
    }

    @Test
    fun runningWithoutTotalHasNoProgress() {
        val ui = backupCardOf(BackupStatus(BackupState.Running))!!
        assertEquals("正在备份", ui.stateText)
        assertNull(ui.progress)
    }

    @Test
    fun pausedOffersResumeAndWaitingOffersPause() {
        assertEquals(BackupToggle.Resume, backupCardOf(BackupStatus(BackupState.Paused, pendingCount = 7))!!.toggle)
        assertEquals("已暂停 · 待备份 7", backupCardOf(BackupStatus(BackupState.Paused, pendingCount = 7))!!.stateText)
        assertEquals("等待 Wi-Fi", backupCardOf(BackupStatus(BackupState.WaitingForWifi))!!.stateText)
        assertEquals(BackupToggle.Pause, backupCardOf(BackupStatus(BackupState.WaitingForCharging))!!.toggle)
    }

    @Test
    fun attentionHasNoToggle() {
        val ui = backupCardOf(BackupStatus(BackupState.NeedsAttention))!!
        assertTrue(ui.attention)
        assertNull(ui.toggle)
    }
}
