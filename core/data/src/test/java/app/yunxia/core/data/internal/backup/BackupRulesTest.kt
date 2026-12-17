package app.yunxia.core.data.internal.backup

import app.yunxia.core.data.AppException
import app.yunxia.core.data.BackupConfig
import app.yunxia.core.data.BackupEstimate
import app.yunxia.core.data.BackupLayout
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.UiError
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.StorageClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class BackupRulesTest {
    private val ctx = ErrorContext(bucket = "photos", path = "相册备份/Pixel/", action = "oss:PutObject")

    private fun media(
        id: Long, bucket: String = "cam", kind: MediaKind = MediaKind.Image, added: Long = 1_000_000,
        modified: Long = 100, size: Long = 10, name: String = "IMG_$id.jpg",
    ) = MediaItem(id, kind, bucket, name, size, added, null, modified, if (kind == MediaKind.Image) "image/jpeg" else "video/mp4")

    private fun row(item: MediaItem, status: ItemStatus = ItemStatus.Done) = IndexedRow(
        item.id, item.kind, item.bucketId, item.displayName, item.size, item.dateModified, item.dateAddedMillis,
        item.dateTakenMillis, item.mimeType, status,
    )

    private val camOnly = BackupScope(setOf("cam"), setOf(MediaKind.Image, MediaKind.Video), Long.MIN_VALUE)

    // ---------- dedupe ----------

    @Test fun headDecisions() {
        assertEquals(NameDecision.Upload, BackupRules.decide(HeadResult.Missing, 10))
        assertEquals(NameDecision.Upload, BackupRules.decide(HeadResult.Unknown, 10))
        assertEquals(NameDecision.AlreadyBackedUp, BackupRules.decide(HeadResult.Exists(10), 10))
        assertEquals(NameDecision.NextName, BackupRules.decide(HeadResult.Exists(11), 10))
    }

    // ---------- error classification ----------

    @Test fun transientErrorsAreRetried() {
        for (kind in listOf(OssErrorKind.Network, OssErrorKind.Timeout, OssErrorKind.Server, OssErrorKind.ClockSkew, OssErrorKind.Unknown)) {
            val outcome = BackupRules.classify(OssException(kind), ctx)
            assertTrue("$kind", outcome is ItemOutcome.Retry && outcome.error.retryable)
        }
        assertTrue(BackupRules.classify(java.net.SocketTimeoutException(), ctx) is ItemOutcome.Retry)
        assertTrue(BackupRules.classify(IOException("busy"), ctx) is ItemOutcome.Retry)
    }

    @Test fun credentialAndBucketErrorsStopTheRun() {
        for (kind in listOf(OssErrorKind.InvalidAccessKey, OssErrorKind.SignatureMismatch, OssErrorKind.TokenExpired, OssErrorKind.NoSuchBucket)) {
            assertTrue("$kind", BackupRules.classify(OssException(kind), ctx) is ItemOutcome.StopRun)
        }
        val expired = BackupRules.classify(OssException(OssErrorKind.TokenExpired), ctx) as ItemOutcome.StopRun
        assertEquals(ErrorKind.CredentialsExpired, expired.error.kind)
        val deleted = AppException(UiError(ErrorKind.InvalidCredentials, "账号已被删除", "…"))
        assertTrue(BackupRules.classify(deleted, ctx) is ItemOutcome.StopRun)
    }

    @Test fun accessDeniedSuggestsPutObjectOnTheBackupFolder() {
        val outcome = BackupRules.classify(OssException(OssErrorKind.AccessDenied, code = "AccessDenied"), ctx) as ItemOutcome.StopRun
        assertEquals(ErrorKind.AccessDenied, outcome.error.kind)
        val policy = requireNotNull(outcome.error.suggestedPolicy)
        assertTrue(policy, policy.contains("\"oss:PutObject\""))
        assertTrue(policy, policy.contains("acs:oss:*:*:photos/相册备份/Pixel/*"))
    }

    @Test fun deletedPhotoReportedThroughTheSdkIsVanishedNotANetworkError() {
        // The SDK opens the content URI itself; a deleted photo comes back as a network-looking OssException.
        val sdkError = OssException(OssErrorKind.Network, message = "gone", cause = IOException("sdk", FileNotFoundException("gone")))
        assertEquals(ItemOutcome.Vanished, BackupRules.classify(sdkError, ctx) { false })
        // Still readable: the error says nothing about the photo, so it is retried, never skipped silently.
        assertTrue(BackupRules.classify(sdkError, ctx) { true } is ItemOutcome.Retry)
        val denied = OssException(OssErrorKind.Unknown, cause = IOException("sdk", SecurityException("revoked")))
        assertTrue(BackupRules.classify(denied, ctx) is ItemOutcome.LocalAccessDenied)
        // A plain network error is unaffected.
        assertTrue(BackupRules.classify(OssException(OssErrorKind.Network, cause = IOException("reset")), ctx) is ItemOutcome.Retry)
    }

    @Test fun exhaustedNameSuffixesFailInsteadOfRetrying() {
        val outcome = BackupRules.classify(OssException(OssErrorKind.ObjectAlreadyExists, message = "目标文件夹里同名文件过多"), ctx)
        assertTrue(outcome is ItemOutcome.Failed)
    }

    @Test fun sameTargetComparesAccountLocationAndLayout() {
        val a = BackupConfig(accountId = "a", location = Location(BucketRef("b", "oss-cn-hangzhou"), "x/"), albumIds = setOf("1"))
        assertTrue(BackupRules.sameTarget(a, a.copy(albumIds = setOf("2"), wifiOnly = false, enabled = false)))
        assertTrue(!BackupRules.sameTarget(a, a.copy(accountId = "b")))
        assertTrue(!BackupRules.sameTarget(a, a.copy(location = a.location!!.copy(prefix = "y/"))))
        assertTrue(!BackupRules.sameTarget(a, a.copy(layout = BackupLayout.Flat)))
        assertTrue(!BackupRules.sameTarget(a, a.copy(accountId = null, location = null)))
    }

    @Test fun localProblemsArePerItem() {
        assertEquals(ItemOutcome.Vanished, BackupRules.classify(FileNotFoundException("gone"), ctx))
        assertTrue(BackupRules.classify(SecurityException("denied"), ctx) is ItemOutcome.LocalAccessDenied)
        assertTrue(BackupRules.classify(OssException(OssErrorKind.ArchiveNotRestored), ctx) is ItemOutcome.Failed)
        val notRetryable = AppException(UiError(ErrorKind.NotFound, "x", "y", retryable = false))
        assertTrue(BackupRules.classify(notRetryable, ctx) is ItemOutcome.Failed)
    }

    @Test fun retryBudgetEndsInFailedAfterFiveAttempts() {
        assertEquals(RetryUpdate(ItemStatus.Pending, 1), BackupRules.afterRetryableError(0))
        assertEquals(RetryUpdate(ItemStatus.Pending, 4), BackupRules.afterRetryableError(3))
        assertEquals(RetryUpdate(ItemStatus.Failed, 5), BackupRules.afterRetryableError(4))
    }

    // ---------- index reconciliation ----------

    @Test fun newMediaAreInsertedAndUnchangedOnesLeftAlone() {
        val known = media(1)
        val fresh = media(2)
        val plan = BackupRules.plan(listOf(row(known)), listOf(known, fresh), camOnly, completeListing = true)
        assertEquals(SyncPlan(inserts = listOf(fresh)), plan)
    }

    @Test fun editedPhotoIsBackedUpAgain() {
        val before = media(1, modified = 100, size = 10)
        val edited = before.copy(dateModified = 200, size = 12)
        val plan = BackupRules.plan(listOf(row(before)), listOf(edited), camOnly, completeListing = true)
        assertEquals(listOf(edited), plan.resets)
        assertTrue(plan.inserts.isEmpty() && plan.deletes.isEmpty())
    }

    @Test fun movedOrRenamedFileKeepsItsStatus() {
        val before = media(1, bucket = "cam")
        val moved = before.copy(bucketId = "cam2", displayName = "renamed.jpg")
        val scope = camOnly.copy(albumIds = setOf("cam", "cam2"))
        val plan = BackupRules.plan(listOf(row(before)), listOf(moved), scope, completeListing = true)
        assertEquals(SyncPlan(updates = listOf(moved)), plan)
    }

    @Test fun deletedMediaInScopeAreForgottenButOutOfScopeRowsKept() {
        val deleted = media(1)
        val otherAlbum = media(2, bucket = "wechat")
        val oldOne = media(3, added = 10)
        val video = media(4, kind = MediaKind.Video)
        val scope = BackupScope(setOf("cam"), setOf(MediaKind.Image), minAddedMillis = 500)
        val plan = BackupRules.plan(listOf(row(deleted), row(otherAlbum), row(oldOne), row(video)), emptyList(), scope, completeListing = true)
        assertEquals(listOf(1L), plan.deletes)
    }

    @Test fun partialAccessNeverDeletes() {
        val plan = BackupRules.plan(listOf(row(media(1))), emptyList(), camOnly, completeListing = false)
        assertTrue(plan.isEmpty)
    }

    @Test fun scannedItemsOutsideTheScopeAreIgnored() {
        val scope = camOnly.copy(minAddedMillis = 2_000_000)
        val plan = BackupRules.plan(emptyList(), listOf(media(1, added = 1_000_000)), scope, completeListing = true)
        assertTrue(plan.isEmpty)
    }

    // ---------- scope & estimate ----------

    @Test fun scopeFollowsConfigAndVideoPermission() {
        val config = BackupConfig(albumIds = setOf("cam"), includeVideos = true, onlyAfterMillis = 42)
        assertEquals(BackupScope(setOf("cam"), setOf(MediaKind.Image, MediaKind.Video), 42), BackupScope.of(config))
        assertEquals(setOf(MediaKind.Image), BackupScope.of(config, canReadVideos = false).kinds)
        assertEquals(setOf(MediaKind.Image), BackupScope.of(config.copy(includeVideos = false)).kinds)
        assertEquals(Long.MIN_VALUE, BackupScope.of(config.copy(onlyAfterMillis = null)).minAddedMillis)
    }

    @Test fun estimateRespectsOnlyAfterMillis() {
        val old = media(1, added = 1_000, size = 100)
        val new = media(2, added = 5_000, size = 200)
        val all = BackupScope.of(BackupConfig(albumIds = setOf("cam")))
        val onlyNew = BackupScope.of(BackupConfig(albumIds = setOf("cam"), onlyAfterMillis = 5_000))
        assertEquals(BackupEstimate(2, 300), BackupRules.estimate(listOf(old, new), all, emptyMap()))
        assertEquals(BackupEstimate(1, 200), BackupRules.estimate(listOf(old, new), onlyNew, emptyMap()))
    }

    @Test fun estimateSkipsDoneItemsButCountsEditedOnes() {
        val done = media(1, size = 100)
        val edited = media(2, size = 200, modified = 300)
        val pending = media(3, size = 50)
        val records = mapOf(1L to done.identity, 2L to MediaIdentity(100, 150))
        val estimate = BackupRules.estimate(listOf(done, edited, pending), camOnly, records)
        assertEquals(BackupEstimate(2, 250), estimate)
    }

    @Test fun estimateExcludesVideosWhenTurnedOff() {
        val scope = BackupScope.of(BackupConfig(albumIds = setOf("cam"), includeVideos = false))
        val estimate = BackupRules.estimate(listOf(media(1), media(2, kind = MediaKind.Video, size = 999)), scope, emptyMap())
        assertEquals(BackupEstimate(1, 10), estimate)
    }

    // ---------- persistence ----------

    @Test fun configDtoRoundTrip() {
        val config = BackupConfig(
            enabled = true, accountId = "acc", location = Location(BucketRef("photos", "cn-hangzhou"), "相册备份/Pixel/"),
            albumIds = setOf("-1739773001", "42"), includeVideos = false, layout = BackupLayout.Flat,
            storageClass = StorageClass.IA, wifiOnly = false, chargingOnly = true, onlyAfterMillis = 1_796_900_000_000,
        )
        assertEquals(config, BackupStore.decodeConfig(BackupStore.encodeConfig(config)))
        assertEquals(BackupConfig(), BackupStore.decodeConfig(BackupStore.encodeConfig(BackupConfig())))
    }

    @Test fun configDecodingToleratesMissingFieldsAndGarbage() {
        assertEquals(BackupConfig(), BackupStore.decodeConfig(null))
        assertEquals(BackupConfig(), BackupStore.decodeConfig("not json"))
        val partial = BackupStore.decodeConfig("""{"enabled":true,"albumIds":["1"],"layout":"Somewhere","future":1}""")
        assertEquals(BackupConfig(enabled = true, albumIds = setOf("1")), partial)
        // The DTO is the only persisted shape: it must stay decodable by the shared AppJson.
        assertTrue(AppJson.encodeToString(BackupConfigDto.serializer(), BackupConfig().toDto()).contains("\"wifiOnly\":true"))
    }
}
