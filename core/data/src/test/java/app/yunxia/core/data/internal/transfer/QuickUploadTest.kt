package app.yunxia.core.data.internal.transfer

import app.yunxia.core.data.AppException
import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.Location
import app.yunxia.core.data.NamingRule
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.TransferDirection
import app.yunxia.core.data.TransferStatus
import app.yunxia.core.data.UploadOptions
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.SettingsDto
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.data.internal.transfer.db.TransferEntity
import app.yunxia.core.oss.BucketRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickUploadTest {
    private val target = Location(BucketRef("blog", "cn-shanghai"), "img/")

    // ---------- settings ----------

    private fun roundTrip(settings: AppSettings): AppSettings =
        AppJson.decodeFromString(SettingsDto.serializer(), AppJson.encodeToString(SettingsDto.serializer(), settings.toDto())).toModel()

    @Test fun quickUploadSettingsRoundTrip() {
        val settings = AppSettings(
            quickUpload = QuickUploadSettings("acc", target, NamingRule.Random, LinkFormat.Html, compressImages = true),
        )
        assertEquals(settings, roundTrip(settings))
        val noLink = AppSettings(quickUpload = QuickUploadSettings("acc", target, linkFormat = null))
        assertNull(roundTrip(noLink).quickUpload.linkFormat)
    }

    @Test fun settingsFromAnOlderVersionGetQuickUploadDefaults() {
        val old = """{"biometricLock":true,"gridColumns":4}"""
        val settings = AppJson.decodeFromString(SettingsDto.serializer(), old).toModel()
        assertTrue(settings.biometricLock)
        assertEquals(QuickUploadSettings(), settings.quickUpload)
        assertFalse(settings.quickUpload.configured)
        assertEquals(NamingRule.Timestamp, settings.quickUpload.naming)
        assertEquals(LinkFormat.Markdown, settings.quickUpload.linkFormat)
    }

    @Test fun halfConfiguredTargetIsNotConfigured() {
        val json = """{"quickUpload":{"accountId":"acc"}}"""
        val quick = AppJson.decodeFromString(SettingsDto.serializer(), json).toModel().quickUpload
        assertFalse(quick.configured)
        assertNull(quick.accountId)
    }

    // ---------- target ----------

    @Test fun notConfiguredThrowsWithGuidance() {
        val error = assertThrows(AppException::class.java) { quickUploadTarget(QuickUploadSettings()) { true } }
        assertEquals("还没有设置快速上传位置", error.error.title)
        assertTrue(error.error.message.contains("设置 → 快速上传"))
    }

    @Test fun removedAccountThrows() {
        val error = assertThrows(AppException::class.java) {
            quickUploadTarget(QuickUploadSettings("gone", target)) { false }
        }
        assertEquals("快速上传的账号已删除", error.error.title)
    }

    @Test fun configuredTargetIsReturned() {
        assertEquals("acc" to target, quickUploadTarget(QuickUploadSettings("acc", target)) { it == "acc" })
    }

    // ---------- payload & batch ----------

    @Test fun quickFlagSurvivesInThePayloadAndOldPayloadsAreNotQuick() {
        val quick = row("a", TransferStatus.Queued, quick = true)
        assertTrue(quick.isQuickUpload())
        assertFalse(row("b", TransferStatus.Queued, quick = false).isQuickUpload())
        val legacy = quick.copy(payloadJson = """{"targetPrefix":"img/","baseName":"a.png","options":{}}""")
        assertFalse(legacy.isQuickUpload())
    }

    @Test fun batchWaitsForEveryTask() {
        val rows = listOf(row("a", TransferStatus.Completed, link = "A"), row("b", TransferStatus.Paused))
        assertNull(QuickBatchResult.of(rows))
    }

    @Test fun batchWaitsForAWorkerThatHasNotStoredItsLinkYet() {
        // "a" is already Completed but its worker is still computing the link: settling now would copy only "B".
        val rows = listOf(row("a", TransferStatus.Completed, order = 1), row("b", TransferStatus.Completed, link = "B", order = 2))
        assertNull(QuickBatchResult.of(rows, inFlight = setOf("a")))
        val done = rows.map { if (it.id == "a") it.copy(copiedLink = "A") else it }
        assertEquals("A\nB", QuickBatchResult.of(done, inFlight = emptySet())!!.clipboardText)
    }

    @Test fun batchJoinsLinksInPickedOrder() {
        val rows = listOf(
            row("b", TransferStatus.Completed, link = "![b](https://x/b)", order = 2),
            row("a", TransferStatus.Completed, link = "![a](https://x/a)", order = 1),
            row("c", TransferStatus.Completed, link = "![c](https://x/c)", order = 3),
        )
        val result = QuickBatchResult.of(rows)!!
        assertEquals("![a](https://x/a)\n![b](https://x/b)\n![c](https://x/c)", result.clipboardText)
        assertEquals("已复制 3 个链接" to "可以直接粘贴使用", result.message())
    }

    @Test fun batchReportsFailures() {
        val mixed = QuickBatchResult.of(
            listOf(row("a", TransferStatus.Completed, link = "A"), row("b", TransferStatus.Failed), row("c", TransferStatus.Failed)),
        )!!
        assertEquals(listOf("A"), mixed.links)
        assertEquals("已复制 1 个链接" to "2 个上传失败，点按查看原因", mixed.message())
        val failed = QuickBatchResult.of(listOf(row("a", TransferStatus.Failed)))!!
        assertEquals("1 个上传失败", failed.message()!!.first)
        assertEquals("", failed.clipboardText)
    }

    @Test fun batchWithoutLinkFormatAnnouncesUploads() {
        val result = QuickBatchResult.of(listOf(row("a", TransferStatus.Completed), row("b", TransferStatus.Completed)))!!
        assertTrue(result.links.isEmpty())
        assertEquals("已上传 2 个文件", result.message()!!.first)
        assertNull(QuickBatchResult.of(listOf(row("a", TransferStatus.Cancelled)))!!.message())
    }

    private fun row(id: String, status: TransferStatus, link: String? = null, quick: Boolean = true, order: Int = 0) = TransferEntity(
        id = id, accountId = "acc", batchId = "batch", direction = TransferDirection.Upload.name, displayName = "$id.png",
        bucketName = target.bucket.name, bucketRegion = target.bucket.region, key = "img/$id.png", localUri = "file:///$id",
        mimeType = "image/png", totalBytes = 1, doneBytes = 0, bytesPerSecond = 0, partsDone = null, partsTotal = null,
        status = status.name, errorJson = null, copiedLink = link,
        payloadJson = AppJson.encodeToString(UploadPayload.serializer(), UploadPayload("img/", "$id.png", UploadOptions().toDto(), quick)),
        wifiOnly = false, createdAtMillis = order.toLong(), finishedAtMillis = null,
    )
}
