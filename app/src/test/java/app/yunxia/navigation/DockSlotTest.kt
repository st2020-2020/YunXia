package app.yunxia.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class DockSlotTest {
    @Test fun aReleasedDragPicksTheSlotUnderTheFingerAndClampsAtBothEnds() {
        for (i in 0..2) assertEquals(i, nearestSlot((i + .5f) / 3f, 3))
        assertEquals(0, nearestSlot(-.3f, 3))
        assertEquals(2, nearestSlot(1f, 3))
    }
}
