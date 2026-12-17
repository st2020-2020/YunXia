package app.yunxia.core.data

import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.RefererConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Contracts used by the feature modules. All suspend functions are main-safe and throw
 * [AppException] (wrapping a [UiError]) on failure.
 */
class AppException(val error: UiError, cause: Throwable? = null) : Exception(error.title, cause)

interface AccountRepository {
    val accounts: StateFlow<List<Account>>
    val current: StateFlow<Account?>

    /** Tries ListBuckets (or HEAD on manual buckets), reads a test object list, measures clock skew. Never throws. */
    suspend fun testConnection(input: AccountInput): ConnectionTestResult

    /**
     * Edit screen variant: blank secret fields in [input] mean "use the stored value of account [id]",
     * with the same rules as [update]. Never throws.
     */
    suspend fun testConnection(id: String, input: AccountInput): ConnectionTestResult = testConnection(input)

    /** Saves secrets in the Keystore-backed vault and makes the new account current. */
    suspend fun add(input: AccountInput): Account

    /** Blank secret fields in [input] mean "keep the stored value". */
    suspend fun update(id: String, input: AccountInput): Account
    suspend fun remove(id: String)
    suspend fun switchTo(id: String)
}

interface BucketRepository {
    /** Buckets of the current account: cached value first, then refreshed. */
    val buckets: StateFlow<List<BucketSummary>>
    val loading: StateFlow<Boolean>
    /** Last refresh error, cleared on success. */
    val error: StateFlow<UiError?>
    suspend fun refresh()

    /** Read available spaces for a pending upload without changing the active account. */
    suspend fun spacesForUpload(accountId: String): List<BucketSummary>

    val favorites: StateFlow<List<Favorite>>
    suspend fun addFavorite(location: Location, label: String = location.displayName)
    suspend fun removeFavorite(location: Location)
    suspend fun setFileFavorite(bucket: BucketRef, key: String, enabled: Boolean)
}

interface ObjectRepository {
    /** Cached first page for instant display (memory, then disk); null when never loaded. */
    suspend fun cachedPage(location: Location): FilePage?

    /** One level under [location]; folders first. Updates the cache when token == null. */
    suspend fun listPage(location: Location, token: String? = null, pageSize: Int = 200): FilePage

    /** Read-only directory picker for the account selected in a pending upload. */
    suspend fun uploadPage(accountId: String, location: Location, token: String? = null): FilePage

    /** Match the beginning of an object key relative to [location], including any subpath in [query]. */
    suspend fun search(location: Location, query: String, token: String? = null): FilePage

    suspend fun details(bucket: BucketRef, key: String): FileDetails
    suspend fun createFolder(parent: Location, name: String): Location

    /** Counts everything that deleting these would remove (folders are expanded recursively). */
    suspend fun estimateDelete(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>): DeleteEstimate

    /** Small deletes run inline; returns the transfer task id when it was queued in the background. */
    suspend fun delete(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>): String?

    /** Always check taskId before announcing completion or using the new key. */
    suspend fun rename(bucket: BucketRef, key: String, newName: String): RenameResult
    suspend fun move(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>, target: Location): String?
    /** Keys ending in "/" are folder prefixes and are copied recursively (in the background). */
    suspend fun copy(bucket: BucketRef, keys: List<String>, target: Location): String?

    /** Presigned URL with image/resize for thumbnails; null when thumbnails are off or not an image. */
    fun thumbnailUrl(file: FileItem.File, sizePx: Int): String?

    /** Stable cache key for thumbnails ("bucket/key@etag"); presigned URLs change every call. */
    fun thumbnailCacheKey(file: FileItem.File, sizePx: Int): String

    /** Presigned URL for streaming/previewing the original (1 hour). */
    fun previewUrl(bucket: BucketRef, key: String, process: String? = null): String

    /** Fresh object ACL, resolved through the bucket only when inherited. Null means unverified. */
    suspend fun effectiveAcl(bucket: BucketRef, key: String): Acl? = details(bucket, key).effectiveAcl

    suspend fun shareLink(bucket: BucketRef, key: String, request: ShareRequest): ShareLink

    /** Max share expiry for the current account (7 days, or STS remaining time). */
    fun maxShareExpirySeconds(): Long

    /** First [maxBytes] decoded as UTF-8 (text preview). */
    suspend fun readText(bucket: BucketRef, key: String, maxBytes: Long = 512 * 1024): String
}

interface TransferRepository {
    /** Current account only, newest first. */
    val tasks: Flow<List<TransferTask>>

    suspend fun enqueueUploads(
        items: List<UploadItem>, target: Location, options: UploadOptions, expectedAccountId: String? = null,
    ): List<String>
    suspend fun enqueueDownload(file: FileItem.File): String

    /**
     * Uploads to settings.quickUpload (its account, even when that is not the current account), using its
     * naming / compression / link options and AutoRename on conflicts. When the batch finishes, the links of
     * all uploaded files are copied together, one per line. Throws [AppException] when quick upload is not
     * configured or its account no longer exists.
     */
    suspend fun enqueueQuickUpload(items: List<UploadItem>): List<String>

    /** True when downloading [bytes] now should ask the user first (size threshold or metered network). */
    fun shouldConfirmDownload(bytes: Long): Boolean

    suspend fun pause(id: String)
    suspend fun resume(id: String)
    suspend fun retry(id: String)
    /** Explicitly confirmed cleanup of a copied but unfinished move/rename. */
    suspend fun retrySourceDelete(id: String)
    /** End an unfinished move without any further OSS requests. */
    suspend fun keepBoth(id: String)
    suspend fun cancel(id: String)
    suspend fun pauseAll()
    suspend fun resumeAll()
    suspend fun clearFinished()
}

interface SettingsRepository {
    val settings: StateFlow<AppSettings>
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

/** App lock driven by settings.biometricLock; the app shows BiometricPrompt while locked. */
interface AppLock {
    val locked: StateFlow<Boolean>
    fun unlock()
}

/** Storage security checkup of the current account (0.5). */
interface SecurityRepository {
    /** Last report of the current account (persisted on device, no secrets); null when never checked. */
    val report: StateFlow<SecurityReport?>
    val running: StateFlow<Boolean>
    /** 0..1 while [running]. */
    val progress: StateFlow<Float>

    /**
     * Checks the current account and all of its buckets (only the manual buckets for such accounts).
     * A check that cannot run becomes an Unknown finding; throws [AppException] only when nothing could be
     * checked (e.g. offline, invalid credentials, bucket list unavailable).
     */
    suspend fun runCheck()

    /**
     * Applies [finding].fix (for [SecurityFix.EditReferer] pass the edited [referer]), re-checks that one
     * finding, updates [report] and returns the fresh finding. Throws [AppException].
     */
    suspend fun applyFix(finding: SecurityFinding, referer: RefererConfig? = null): SecurityFinding
}

/** Automatic photo & video backup to OSS (0.6). Never deletes anything locally or in the cloud. */
interface BackupRepository {
    val config: StateFlow<BackupConfig>
    val status: StateFlow<BackupStatus>
    /** Items that failed permanently or are waiting for their next automatic retry. */
    val failures: Flow<List<BackupFailure>>

    /** Saves the config and (re)schedules or cancels background work. Turning it on starts a run. */
    suspend fun updateConfig(transform: (BackupConfig) -> BackupConfig)

    /** Albums on the device with counts; empty without media read permission. */
    suspend fun albums(): List<MediaAlbum>

    /** What [config] would upload right now (items not yet backed up). */
    suspend fun estimate(config: BackupConfig): BackupEstimate

    /** Starts a run now (still honouring Wi-Fi / charging constraints). */
    fun backupNow()

    /** Pauses until [resume]; persisted across restarts. */
    suspend fun pause()
    suspend fun resume()

    /** Clears failures and schedules them again. */
    suspend fun retryFailed()

    /** Re-reads permission state, e.g. after the UI's permission request returns. */
    fun refreshPermissions()
}
