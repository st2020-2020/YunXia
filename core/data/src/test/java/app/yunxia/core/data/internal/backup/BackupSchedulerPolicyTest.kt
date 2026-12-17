package app.yunxia.core.data.internal.backup

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo.State
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupSchedulerPolicyTest {
    @Test fun aChangeDuringARunQueuesOneFollowUp() {
        // The running run may already have done its last rescan: KEEP alone would lose the new photo.
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, BackupScheduler.triggerPolicy(listOf(State.RUNNING)))
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, BackupScheduler.triggerPolicy(listOf(State.SUCCEEDED, State.RUNNING)))
    }

    @Test fun anAlreadyQueuedRunIsKept() {
        // One follow-up is enough; a run waiting for Wi-Fi or in retry backoff is not restarted or starved.
        assertEquals(ExistingWorkPolicy.KEEP, BackupScheduler.triggerPolicy(listOf(State.RUNNING, State.BLOCKED)))
        assertEquals(ExistingWorkPolicy.KEEP, BackupScheduler.triggerPolicy(listOf(State.ENQUEUED)))
        assertEquals(ExistingWorkPolicy.KEEP, BackupScheduler.triggerPolicy(emptyList()))
        assertEquals(ExistingWorkPolicy.KEEP, BackupScheduler.triggerPolicy(listOf(State.SUCCEEDED)))
        assertEquals(ExistingWorkPolicy.KEEP, BackupScheduler.triggerPolicy(listOf(State.FAILED, State.CANCELLED)))
    }
}
