package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.BackupLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class BackupKeysTest {
    private val shanghai = ZoneId.of("Asia/Shanghai")
    private val utc = ZoneId.of("UTC")

    /** 2027-01-01 00:30 in Shanghai, still 2026-12-31 in UTC. */
    private val newYearShanghai = Instant.parse("2026-12-31T16:30:00Z").toEpochMilli()

    private fun item(name: String = "IMG_20261231_003000.jpg", taken: Long? = newYearShanghai, added: Long = newYearShanghai) =
        MediaItem(1, MediaKind.Image, "cam", name, 2_048, added, taken, 1_000, "image/jpeg")

    @Test fun yearMonthUsesTheDeviceTimeZone() {
        assertEquals("相册备份/Pixel/2027/01/IMG_20261231_003000.jpg", BackupKeys.key("相册备份/Pixel/", BackupLayout.YearMonth, item(), 1, shanghai))
        assertEquals("相册备份/Pixel/2026/12/IMG_20261231_003000.jpg", BackupKeys.key("相册备份/Pixel/", BackupLayout.YearMonth, item(), 1, utc))
    }

    @Test fun dateTakenWinsOverDateAdded() {
        val added = Instant.parse("2026-03-05T04:00:00Z").toEpochMilli()
        val key = BackupKeys.key("p/", BackupLayout.YearMonth, item(taken = newYearShanghai, added = added), 1, shanghai)
        assertEquals("p/2027/01/IMG_20261231_003000.jpg", key)
    }

    @Test fun missingOrZeroDateTakenFallsBackToDateAdded() {
        val added = Instant.parse("2026-03-05T04:00:00Z").toEpochMilli()
        assertEquals("p/2026/03/a.jpg", BackupKeys.key("p/", BackupLayout.YearMonth, item("a.jpg", taken = null, added = added), 1, shanghai))
        assertEquals("p/2026/03/a.jpg", BackupKeys.key("p/", BackupLayout.YearMonth, item("a.jpg", taken = 0, added = added), 1, shanghai))
    }

    @Test fun flatLayoutPutsEverythingInThePrefix() {
        assertEquals("相册备份/IMG_1.jpg", BackupKeys.key("相册备份/", BackupLayout.Flat, item("IMG_1.jpg"), 1, shanghai))
        assertEquals("IMG_1.jpg", BackupKeys.key("", BackupLayout.Flat, item("IMG_1.jpg"), 1, shanghai))
    }

    @Test fun prefixIsNormalizedToOneTrailingSlash() {
        assertEquals("", BackupKeys.normalizePrefix(""))
        assertEquals("相册备份/", BackupKeys.normalizePrefix("相册备份"))
        assertEquals("相册备份/", BackupKeys.normalizePrefix("相册备份/"))
        assertEquals("a/2026/12/x.jpg", BackupKeys.key("a", BackupLayout.YearMonth, item("x.jpg", taken = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli()), 1, shanghai))
    }

    @Test fun conflictSuffixStartsAtTwo() {
        assertEquals("IMG_1.jpg", BackupKeys.candidateName("IMG_1.jpg", 1))
        assertEquals("IMG_1 (2).jpg", BackupKeys.candidateName("IMG_1.jpg", 2))
        assertEquals("IMG_1 (3).jpg", BackupKeys.candidateName("IMG_1.jpg", 3))
        assertEquals("p/2026/12/IMG_1 (2).jpg", BackupKeys.key("p/", BackupLayout.YearMonth, item("IMG_1.jpg", taken = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli()), 2, shanghai))
    }

    @Test fun conflictSuffixWithoutExtensionAndForDotfiles() {
        assertEquals("README (2)", BackupKeys.candidateName("README", 2))
        assertEquals(".nomedia (2)", BackupKeys.candidateName(".nomedia", 2))
        assertEquals("archive.tar (2).gz", BackupKeys.candidateName("archive.tar.gz", 2))
        assertEquals("trailing. (2)", BackupKeys.candidateName("trailing.", 2))
    }

    @Test fun namesAreSanitizedIntoASingleSegment() {
        assertEquals("a_b.jpg", BackupKeys.candidateName("a/b.jpg", 1))
        assertEquals("未命名", BackupKeys.candidateName("  ", 1))
    }
}
