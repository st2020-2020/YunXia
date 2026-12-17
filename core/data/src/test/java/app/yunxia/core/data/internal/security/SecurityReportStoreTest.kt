package app.yunxia.core.data.internal.security

import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.data.fake.FakeSecurityData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SecurityReportStoreTest {
    @get:Rule val directory = TemporaryFolder()

    private val sample = FakeSecurityData.report

    @Test fun sampleCoversEveryKindOfFinding() {
        assertEquals(RiskLevel.High, sample.identity.level)
        assertTrue(sample.count(RiskLevel.Medium) >= 2) // public read + open referer
        assertTrue(sample.findings.any { it.fix is SecurityFix.EditReferer })
        assertTrue(sample.findings.any { it.level == RiskLevel.Unknown && it.error?.suggestedPolicy != null })
        assertTrue(sample.buckets.any { b -> b.findings.count { it.level == RiskLevel.Passed } >= 5 })
    }

    @Test fun jsonRoundTripKeepsEveryField() {
        val decoded = SecurityReportStore.decode(SecurityReportStore.encode(sample))
        assertEquals(sample, decoded)
    }

    @Test fun unknownLevelFromANewerVersionIsNeverPassed() {
        val json = SecurityReportStore.encode(sample).replace("\"level\":\"High\"", "\"level\":\"Critical\"")
        assertEquals(RiskLevel.Unknown, SecurityReportStore.decode(json)!!.identity.level)
    }

    @Test fun persistsPerAccountAndForgets() {
        val dir = File(directory.root, "security")
        val store = SecurityReportStore(dir)
        assertNull(store.read(sample.accountId))
        store.write(sample)
        assertEquals(sample, store.read(sample.accountId))
        assertNull(store.read("other"))
        store.write(sample.copy(checkedAtMillis = 42))
        assertEquals(42L, store.read(sample.accountId)!!.checkedAtMillis)
        store.forget(sample.accountId)
        assertNull(store.read(sample.accountId))
        assertFalse(File(dir, "${sample.accountId}.json").exists())
    }

    @Test fun corruptFileReadsAsNoReport() {
        val dir = directory.newFolder("security")
        File(dir, "acc.json").writeText("{not json")
        assertNull(SecurityReportStore(dir).read("acc"))
    }
}
