package app.yunxia.core.oss.internal

import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.RefererConfig
import app.yunxia.core.oss.VersioningStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Pure parsing / serialisation of the security sub-resource documents. */
class BucketSecurityXmlTest {
    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8)

    // ------------------------------------------------------------------ referer

    @Test
    fun referer_parsesWhitelistBlacklistAndFlags() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <RefererConfiguration>
              <AllowEmptyReferer>false</AllowEmptyReferer>
              <AllowTruncateQueryString>true</AllowTruncateQueryString>
              <TruncatePath>false</TruncatePath>
              <RefererList>
                <Referer>http://www.aliyun.com</Referer>
                <Referer>https://*.example.com</Referer>
              </RefererList>
              <RefererBlacklist><Referer>http://bad.example.net</Referer></RefererBlacklist>
            </RefererConfiguration>"""
        val config = BucketSecurityXml.parseReferer(bytes(xml))
        assertEquals(
            RefererConfig(
                allowEmptyReferer = false,
                allowTruncateQueryString = true,
                truncatePath = false,
                referers = listOf("http://www.aliyun.com", "https://*.example.com"),
                blacklist = listOf("http://bad.example.net"),
            ),
            config,
        )
        assertFalse(config.isOpen)
    }

    @Test
    fun referer_defaultOpenConfig() {
        val xml = "<RefererConfiguration><AllowEmptyReferer>true</AllowEmptyReferer><RefererList/></RefererConfiguration>"
        val config = BucketSecurityXml.parseReferer(bytes(xml))
        assertEquals(RefererConfig(), config)
        assertTrue(config.isOpen)
        assertNull(config.allowTruncateQueryString)
        assertNull(config.truncatePath)
    }

    @Test
    fun referer_roundTripKeepsEverything() {
        val original = RefererConfig(
            allowEmptyReferer = false,
            allowTruncateQueryString = false,
            truncatePath = true,
            referers = listOf("https://a.example.com", "https://b.example.com/?x=1&y=<2>"),
            blacklist = listOf("http://evil.example", "https://*.spam.example"),
        )
        val xml = BucketSecurityXml.refererXml(original)
        assertTrue(xml, xml.contains("<Referer>https://b.example.com/?x=1&amp;y=&lt;2&gt;</Referer>"))
        assertEquals(original, BucketSecurityXml.parseReferer(bytes(xml)))
    }

    @Test
    fun referer_serialisationOmitsUnsetOptionalElements() {
        val xml = BucketSecurityXml.refererXml(RefererConfig(allowEmptyReferer = true, referers = listOf(" https://a.com ", "")))
        assertEquals(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><RefererConfiguration><AllowEmptyReferer>true</AllowEmptyReferer>" +
                "<RefererList><Referer>https://a.com</Referer></RefererList></RefererConfiguration>",
            xml,
        )
        val empty = BucketSecurityXml.refererXml(RefererConfig())
        assertTrue(empty, empty.contains("<RefererList/>"))
        assertFalse(empty.contains("RefererBlacklist"))
        assertFalse(empty.contains("Truncate"))
    }

    // ------------------------------------------------------------------ versioning / encryption / logging

    @Test
    fun versioning_statusAbsentIsOff() {
        assertEquals(VersioningStatus.Off, BucketSecurityXml.parseVersioning(bytes("<VersioningConfiguration/>")))
        assertEquals(
            VersioningStatus.Enabled,
            BucketSecurityXml.parseVersioning(bytes("<VersioningConfiguration><Status>Enabled</Status></VersioningConfiguration>")),
        )
        assertEquals(
            VersioningStatus.Suspended,
            BucketSecurityXml.parseVersioning(bytes("<VersioningConfiguration><Status>Suspended</Status></VersioningConfiguration>")),
        )
    }

    @Test
    fun encryption_algorithmOrNull() {
        val kms = "<ServerSideEncryptionRule><ApplyServerSideEncryptionByDefault><SSEAlgorithm>KMS</SSEAlgorithm>" +
            "<KMSMasterKeyID>9468da86-3509-4f8d-a61e-6eab1eac****</KMSMasterKeyID></ApplyServerSideEncryptionByDefault></ServerSideEncryptionRule>"
        assertEquals("KMS", BucketSecurityXml.parseEncryption(bytes(kms)))
        assertEquals("AES256", BucketSecurityXml.parseEncryption(bytes(BucketSecurityXml.ENCRYPTION_AES256_XML)))
        assertNull(BucketSecurityXml.parseEncryption(bytes("<ServerSideEncryptionRule/>")))
    }

    @Test
    fun logging_enabledWhenLoggingEnabledElementExists() {
        assertTrue(
            BucketSecurityXml.parseLoggingEnabled(
                bytes("<BucketLoggingStatus><LoggingEnabled><TargetBucket>logs</TargetBucket><TargetPrefix>a/</TargetPrefix></LoggingEnabled></BucketLoggingStatus>"),
            ),
        )
        assertFalse(BucketSecurityXml.parseLoggingEnabled(bytes("<BucketLoggingStatus/>")))
    }

    @Test
    fun malformedXml_becomesOssException() {
        try {
            BucketSecurityXml.parseVersioning(bytes("<not-closed"))
            fail()
        } catch (e: OssException) {
            assertTrue(e.message!!.contains("GetBucketVersioning"))
        }
    }

    // ------------------------------------------------------------------ lifecycle

    private fun lifecycle(vararg rules: String) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<LifecycleConfiguration>\n${rules.joinToString("\n")}\n</LifecycleConfiguration>\n"

    private val expireLogs = """  <Rule>
    <ID>expire logs</ID>
    <Prefix>logs/</Prefix>
    <Status>Enabled</Status>
    <Expiration><Days>30</Days></Expiration>
  </Rule>"""

    @Test
    fun lifecycle_noConfigurationHasZeroRules() {
        val summary = BucketSecurityXml.lifecycleSummary(null)
        assertEquals(0, summary.ruleCount)
        assertFalse(summary.abortsIncompleteUploads)
    }

    @Test
    fun lifecycle_wholeBucketAbortRuleDetected() {
        val whole = "<Rule><ID>abort</ID><Prefix></Prefix><Status>Enabled</Status>" +
            "<AbortMultipartUpload><Days>7</Days></AbortMultipartUpload></Rule>"
        val summary = BucketSecurityXml.lifecycleSummary(lifecycle(expireLogs, whole))
        assertEquals(2, summary.ruleCount)
        assertTrue(summary.abortsIncompleteUploads)

        // Newer documents may omit Prefix entirely, or carry an empty Filter.
        val noPrefix = "<Rule><ID>a</ID><Status>Enabled</Status><Filter/><AbortMultipartUpload><Days>3</Days></AbortMultipartUpload></Rule>"
        assertTrue(BucketSecurityXml.lifecycleSummary(lifecycle(noPrefix)).abortsIncompleteUploads)
    }

    @Test
    fun lifecycle_prefixedTaggedFilteredDisabledOrDateOnlyRulesDoNotCount() {
        val prefixed = "<Rule><ID>p</ID><Prefix>tmp/</Prefix><Status>Enabled</Status><AbortMultipartUpload><Days>1</Days></AbortMultipartUpload></Rule>"
        val tagged = "<Rule><ID>t</ID><Prefix></Prefix><Status>Enabled</Status><Tag><Key>k</Key><Value>v</Value></Tag>" +
            "<AbortMultipartUpload><Days>1</Days></AbortMultipartUpload></Rule>"
        val filtered = "<Rule><ID>f</ID><Prefix></Prefix><Status>Enabled</Status><Filter><Not><Prefix>keep/</Prefix></Not></Filter>" +
            "<AbortMultipartUpload><Days>1</Days></AbortMultipartUpload></Rule>"
        val disabled = "<Rule><ID>d</ID><Prefix></Prefix><Status>Disabled</Status><AbortMultipartUpload><Days>1</Days></AbortMultipartUpload></Rule>"
        val dateOnly = "<Rule><ID>c</ID><Prefix></Prefix><Status>Enabled</Status>" +
            "<AbortMultipartUpload><CreatedBeforeDate>2020-01-01T00:00:00.000Z</CreatedBeforeDate></AbortMultipartUpload></Rule>"
        val summary = BucketSecurityXml.lifecycleSummary(lifecycle(prefixed, tagged, filtered, disabled, dateOnly, expireLogs))
        assertEquals(6, summary.ruleCount)
        assertFalse(summary.abortsIncompleteUploads)
    }

    @Test
    fun lifecycle_insertKeepsExistingRulesByteForByte() {
        val tagged = "  <Rule><ID>t</ID><Prefix></Prefix><Status>Enabled</Status><Tag><Key>k</Key><Value>v &amp; w</Value></Tag>" +
            "<Expiration><CreatedBeforeDate>2030-01-01T00:00:00.000Z</CreatedBeforeDate></Expiration></Rule>"
        val existing = lifecycle(expireLogs, tagged)
        val updated = BucketSecurityXml.withAbortRule(existing, 7)!!
        val closeAt = existing.lastIndexOf("</LifecycleConfiguration>")
        val rule = "<Rule><ID>yunxia-abort-incomplete-uploads</ID><Prefix></Prefix><Status>Enabled</Status>" +
            "<AbortMultipartUpload><Days>7</Days></AbortMultipartUpload></Rule>"
        assertEquals(existing.substring(0, closeAt) + rule + existing.substring(closeAt), updated)
        val summary = BucketSecurityXml.lifecycleSummary(updated)
        assertEquals(3, summary.ruleCount)
        assertTrue(summary.abortsIncompleteUploads)
    }

    @Test
    fun lifecycle_insertIsNoOpWhenRuleExists() {
        val whole = "<Rule><ID>x</ID><Prefix/><Status>Enabled</Status><AbortMultipartUpload><Days>30</Days></AbortMultipartUpload></Rule>"
        assertNull(BucketSecurityXml.withAbortRule(lifecycle(whole), 7))
    }

    @Test
    fun lifecycle_insertPicksUniqueIdWhenTaken() {
        // A disabled rule already uses our id (and "-2"): the new rule gets the next free one.
        val disabled = "<Rule><ID>yunxia-abort-incomplete-uploads</ID><Prefix></Prefix><Status>Disabled</Status>" +
            "<AbortMultipartUpload><Days>7</Days></AbortMultipartUpload></Rule>" +
            "<Rule><ID>yunxia-abort-incomplete-uploads-2</ID><Prefix>a/</Prefix><Status>Enabled</Status>" +
            "<Expiration><Days>7</Days></Expiration></Rule>"
        val updated = BucketSecurityXml.withAbortRule(lifecycle(disabled), 7)!!
        assertTrue(updated, updated.contains("<ID>yunxia-abort-incomplete-uploads-3</ID>"))
        assertTrue(BucketSecurityXml.lifecycleSummary(updated).abortsIncompleteUploads)
    }

    @Test
    fun lifecycle_freshDocumentAndSelfClosingRoot() {
        val fresh = BucketSecurityXml.withAbortRule(null, 7)!!
        assertEquals(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><LifecycleConfiguration><Rule><ID>yunxia-abort-incomplete-uploads</ID>" +
                "<Prefix></Prefix><Status>Enabled</Status><AbortMultipartUpload><Days>7</Days></AbortMultipartUpload></Rule>" +
                "</LifecycleConfiguration>",
            fresh,
        )
        val selfClosing = BucketSecurityXml.withAbortRule("<?xml version=\"1.0\"?><LifecycleConfiguration/>", 3)!!
        assertTrue(selfClosing, selfClosing.startsWith("<?xml version=\"1.0\"?><LifecycleConfiguration><Rule>"))
        assertEquals(1, BucketSecurityXml.lifecycleSummary(selfClosing).ruleCount)
    }

    // ------------------------------------------------------------------ multipart uploads

    @Test
    fun multipartUploads_parsesPageAndDecodesKeys() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <ListMultipartUploadsResult>
              <Bucket>bkt</Bucket>
              <EncodingType>url</EncodingType>
              <KeyMarker></KeyMarker>
              <UploadIdMarker></UploadIdMarker>
              <NextKeyMarker>dir%2F%E4%B8%AD.bin</NextKeyMarker>
              <NextUploadIdMarker>U2</NextUploadIdMarker>
              <MaxUploads>2</MaxUploads>
              <IsTruncated>true</IsTruncated>
              <Upload><Key>a%20b.zip</Key><UploadId>U1</UploadId><StorageClass>Standard</StorageClass>
                <Initiated>2024-12-01T08:00:00.000Z</Initiated></Upload>
              <Upload><Key>dir%2F%E4%B8%AD.bin</Key><UploadId>U2</UploadId><Initiated>2024-11-30T08:00:00.000Z</Initiated></Upload>
            </ListMultipartUploadsResult>"""
        val page = BucketSecurityXml.parseMultipartUploads(bytes(xml))
        assertEquals(
            listOf(
                MultipartUpload("a b.zip", "U1", 1_733_040_000_000L),
                MultipartUpload("dir/中.bin", "U2", 1_732_953_600_000L),
            ),
            page.uploads,
        )
        assertTrue(page.truncated)
        assertEquals("dir/中.bin", page.nextKeyMarker)
        assertEquals("U2", page.nextUploadIdMarker)

        val last = BucketSecurityXml.parseMultipartUploads(
            bytes("<ListMultipartUploadsResult><IsTruncated>false</IsTruncated><NextKeyMarker></NextKeyMarker></ListMultipartUploadsResult>"),
        )
        assertTrue(last.uploads.isEmpty())
        assertFalse(last.truncated)
        assertNull(last.nextKeyMarker)
    }
}
