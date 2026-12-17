package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupState
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.UiError
import app.yunxia.core.oss.BucketRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupStatusDeriverTest {
    private val config = BackupConfig(
        enabled = true, accountId = "acc", location = Location(BucketRef("photos", "cn-hangzhou"), "相册备份/"),
        albumIds = setOf("cam"), wifiOnly = true, chargingOnly = false,
    )
    private val denied = UiError(ErrorKind.CredentialsExpired, "临时凭证已过期", "…")

    private fun inputs(
        config: BackupConfig = this.config,
        permissions: MediaPermissions = MediaPermissions.FULL,
        attention: UiError? = null,
        paused: Boolean = false,
        workRunning: Boolean = false,
        counts: BackupCounts = BackupCounts(done = 10),
        progress: RunProgress = RunProgress(),
        indexing: Boolean = false,
        device: DeviceConditions = DeviceConditions(online = true, unmetered = true, charging = false),
    ) = StatusInputs(config, permissions, attention, paused, workRunning, counts, progress, indexing, device, 1_000)

    private fun state(i: StatusInputs) = BackupStatusDeriver.derive(i).state

    private val everythingWrong = inputs(
        permissions = MediaPermissions.NONE, attention = denied, paused = true, workRunning = true,
        counts = BackupCounts(pending = 3), device = DeviceConditions(online = false, unmetered = false),
    )

    @Test fun precedenceOffFirst() {
        assertEquals(BackupState.Off, state(everythingWrong.copy(config = config.copy(enabled = false))))
        assertEquals(BackupState.NeedsPermission, state(everythingWrong))
        assertEquals(BackupState.NeedsAttention, state(everythingWrong.copy(permissions = MediaPermissions.FULL)))
        assertEquals(BackupState.Paused, state(everythingWrong.copy(permissions = MediaPermissions.FULL, attention = null)))
        assertEquals(
            BackupState.Running,
            state(everythingWrong.copy(permissions = MediaPermissions.FULL, attention = null, paused = false)),
        )
        assertEquals(
            BackupState.WaitingForWifi,
            state(everythingWrong.copy(permissions = MediaPermissions.FULL, attention = null, paused = false, workRunning = false)),
        )
    }

    @Test fun attentionCarriesTheError() {
        val status = BackupStatusDeriver.derive(inputs(attention = denied))
        assertEquals(BackupState.NeedsAttention, status.state)
        assertEquals(denied, status.error)
        // Disabled because the target account was deleted: Off, but the reason stays visible.
        val off = BackupStatusDeriver.derive(inputs(config = config.copy(enabled = false, accountId = null, location = null), attention = denied))
        assertEquals(BackupState.Off, off.state)
        assertEquals(denied, off.error)
    }

    @Test fun incompleteConfigNeedsAttention() {
        val status = BackupStatusDeriver.derive(inputs(config = config.copy(accountId = null, location = null)))
        assertEquals(BackupState.NeedsAttention, status.state)
        assertEquals(BackupStatusDeriver.INCOMPLETE_CONFIG, status.error)
    }

    @Test fun partialAccessStillRunsAndIsReported() {
        val partial = MediaPermissions(canReadImages = false, canReadVideos = false, partial = true, locationRedacted = true)
        val status = BackupStatusDeriver.derive(inputs(permissions = partial))
        assertEquals(BackupState.Idle, status.state)
        assertTrue(status.partialMediaAccess)
        assertTrue(status.locationRedacted)
    }

    @Test fun runningShowsRunProgress() {
        val status = BackupStatusDeriver.derive(
            inputs(workRunning = true, progress = RunProgress(active = true, done = 23, total = 120, currentName = "IMG_1.jpg")),
        )
        assertEquals(BackupState.Running, status.state)
        assertEquals(23, status.runDone)
        assertEquals(120, status.runTotal)
        assertEquals("IMG_1.jpg", status.currentName)
    }

    @Test fun scanningBeforeTheFirstItem() {
        assertEquals(BackupState.Scanning, state(inputs(workRunning = true, progress = RunProgress(active = true, scanning = true))))
        assertEquals(BackupState.Scanning, state(inputs(indexing = true, counts = BackupCounts())))
        // Known counts keep showing while the UI-side refresh runs.
        assertEquals(BackupState.Idle, state(inputs(indexing = true)))
    }

    @Test fun waitingReasons() {
        val pending = BackupCounts(pending = 3, pendingBytes = 30)
        val metered = DeviceConditions(online = true, unmetered = false, charging = true)
        assertEquals(BackupState.WaitingForWifi, state(inputs(counts = pending, device = metered)))
        assertEquals(BackupState.Idle, state(inputs(config = config.copy(wifiOnly = false), counts = pending, device = metered)))
        val offline = DeviceConditions(online = false, unmetered = false)
        assertEquals(BackupState.WaitingForWifi, state(inputs(counts = pending, device = offline)))
        assertEquals(BackupState.WaitingForNetwork, state(inputs(config = config.copy(wifiOnly = false), counts = pending, device = offline)))
        val unplugged = DeviceConditions(online = true, unmetered = true, charging = false)
        assertEquals(BackupState.WaitingForCharging, state(inputs(config = config.copy(chargingOnly = true), counts = pending, device = unplugged)))
    }

    @Test fun idleWhenNothingIsPendingWhateverTheNetwork() {
        val status = BackupStatusDeriver.derive(inputs(counts = BackupCounts(done = 1_284, failed = 2), device = DeviceConditions(online = false)))
        assertEquals(BackupState.Idle, status.state)
        assertEquals(1_284, status.backedUpCount)
        assertEquals(2, status.failedCount)
        assertEquals(1_000L, status.lastCompletedAtMillis)
    }

    @Test fun runFieldsAreZeroWhenNotRunning() {
        val status = BackupStatusDeriver.derive(inputs(paused = true, progress = RunProgress(active = false, done = 5, total = 9, currentName = "x")))
        assertEquals(0, status.runDone)
        assertEquals(0, status.runTotal)
        assertNull(status.currentName)
    }
}
