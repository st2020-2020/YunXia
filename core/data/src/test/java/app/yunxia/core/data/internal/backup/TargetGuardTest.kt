package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.Location
import app.yunxia.core.oss.BucketRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetGuardTest {
    private val old = BackupConfig(enabled = true, accountId = "a", location = Location(BucketRef("b", "oss-cn-hangzhou"), "old/"), albumIds = setOf("1"))
    private val new = old.copy(location = Location(BucketRef("b", "oss-cn-hangzhou"), "new/"))

    /** Stand-in for backup.db: id -> "Done"/"Pending". */
    private val rows = mutableMapOf(1L to "Pending")

    @Test fun resultOfARunOnTheOldTargetIsDroppedAfterTheSwitch() = runTest {
        var config = old
        val guard = TargetGuard { config }
        guard.switchTarget { config = new; rows.replaceAll { _, _ -> "Pending" } }
        val written = guard.record(old) { rows[1L] = "Done" }
        assertFalse(written)
        assertEquals("Pending", rows[1L])
        // A run on the new target records normally.
        assertTrue(guard.record(new) { rows[1L] = "Done" })
        assertEquals("Done", rows[1L])
    }

    @Test fun switchWaitsForAResultBeingWrittenSoTheResetWins() = runTest {
        var config = old
        val guard = TargetGuard { config }
        val inWrite = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val write = async {
            guard.record(old) {
                inWrite.complete(Unit)
                release.await()
                rows[1L] = "Done"
            }
        }
        inWrite.await()
        val switch = launch { guard.switchTarget { config = new; rows.replaceAll { _, _ -> "Pending" } } }
        yield()
        assertEquals("old", config.location!!.prefix.removeSuffix("/")) // switch is waiting
        release.complete(Unit)
        assertTrue(write.await())
        switch.join()
        // The old target's "Done" was written first and then reset with everything else.
        assertEquals(new, config)
        assertEquals("Pending", rows[1L])
    }
}
