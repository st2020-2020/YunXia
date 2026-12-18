package app.yunxia.core.data

import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.BucketStat
import app.yunxia.core.oss.EndpointMode
import app.yunxia.core.oss.RefererConfig
import app.yunxia.core.oss.StorageClass

// ---------- Accounts ----------

enum class CredentialType { AccessKey, Sts }

data class Account(
    val id: String,
    val name: String,
    val type: CredentialType,
    /** e.g. "LTAI5t••••Kp3" — never the full id in UI. */
    val accessKeyIdMasked: String,
    /** Non-null when the account was set up with manually entered buckets (no ListBuckets permission). */
    val manualBuckets: List<BucketRef>?,
    val endpointMode: EndpointMode,
    /** STS only: epoch millis. */
    val stsExpiresAtMillis: Long?,
    /** 0..5, picks the avatar colour. */
    val colorIndex: Int,
    val createdAtMillis: Long,
)

data class AccountInput(
    val name: String,
    val accessKeyId: String,
    val accessKeySecret: String,
    val securityToken: String? = null,
    /** Epoch millis; optional for STS when the user knows it. */
    val stsExpiresAtMillis: Long? = null,
    val manualBuckets: List<BucketRef>? = null,
    val endpointMode: EndpointMode = EndpointMode.Public,
)

data class ConnectionTestResult(
    val ok: Boolean,
    val bucketCount: Int = 0,
    val regionCount: Int = 0,
    val canListBuckets: Boolean = false,
    val canReadObjects: Boolean = false,
    /** Device clock minus server clock, seconds (absolute value shown to the user). */
    val clockSkewSeconds: Long = 0,
    val error: UiError? = null,
    /** Auto-discovery only probes one bucket. Never imply that every bucket was readable. */
    val testedBucket: BucketRef? = null,
    val regionHint: String? = null,
    /** A successful connection may still lack ListObjects, e.g. an upload-only account. */
    val listError: UiError? = null,
)

// ---------- Buckets & files ----------

data class BucketSummary(
    val ref: BucketRef,
    val storageClass: StorageClass,
    /** Null while unknown or not permitted. */
    val acl: Acl?,
    val stat: BucketStat?,
)

/** A place in a bucket. [prefix] is "" for the root, otherwise ends with "/". */
data class Location(val bucket: BucketRef, val prefix: String = "") {
    /** Last path segment, or the bucket name at the root. */
    val displayName: String
        get() = if (prefix.isEmpty()) bucket.name else prefix.removeSuffix("/").substringAfterLast('/').ifEmpty { "/" }

    /** Preserve repeated slashes. OSS treats each one as part of the key. */
    val crumbs: List<Location>
        get() = buildList {
            add(Location(bucket))
            prefix.forEachIndexed { index, char ->
                if (char == '/') add(Location(bucket, prefix.substring(0, index + 1)))
            }
            if (prefix.isNotEmpty() && !prefix.endsWith('/')) add(this@Location)
        }

    val parent: Location?
        get() {
            if (prefix.isEmpty()) return null
            val end = prefix.removeSuffix("/").lastIndexOf('/') + 1
            return Location(bucket, prefix.take(end))
        }

    fun child(folderName: String) = Location(bucket, prefix + folderName.trim('/') + "/")

    /** oss://bucket/prefix */
    val ossPath: String get() = "oss://${bucket.name}/$prefix"
}

/** For files [location] is the parent. Old folder shortcuts have no object key. */
data class Favorite(val location: Location, val label: String, val fileKey: String? = null)

internal fun List<Favorite>.withFileFavorite(bucket: BucketRef, key: String, enabled: Boolean): List<Favorite> {
    val others = filterNot { it.location.bucket == bucket && it.fileKey == key }
    if (!enabled) return others
    val parent = Location(bucket, key.take(key.lastIndexOf('/') + 1))
    return others + Favorite(parent, key.substringAfterLast('/'), key)
}

enum class FileKind { Folder, Image, Video, Audio, Pdf, Text, Archive, Other, Spreadsheet }

sealed interface FileItem {
    val name: String

    /** [encrypted]: a vault root or a folder inside a vault (0.7). [location] uses plaintext names. */
    data class Folder(override val name: String, val location: Location, val encrypted: Boolean = false) : FileItem

    data class File(
        override val name: String,
        val bucket: BucketRef,
        val key: String,
        val size: Long,
        val lastModifiedMillis: Long?,
        val eTag: String?,
        val storageClass: StorageClass,
        val kind: FileKind,
        /**
         * Inside a vault (0.7): [name] and [key] are the decrypted plaintext path and [size] the plaintext
         * size; the data layer maps them to the encrypted object. Links/sharing don't apply to such files.
         */
        val encrypted: Boolean = false,
    ) : FileItem
}

data class FilePage(
    val items: List<FileItem>,
    val nextToken: String?,
    /** True when a live listing included an explicit object for this otherwise empty folder. */
    val hasFolderMarker: Boolean = false,
    /** Non-null when the location is inside a vault that is locked: [items] is empty, show the unlock UI. */
    val lockedVault: Vault? = null,
    /** Objects inside an unlocked vault whose names could not be decrypted (not shown in [items]). */
    val undecryptableCount: Int = 0,
)

enum class SortField { Name, Modified, Size }
data class SortOrder(val field: SortField = SortField.Name, val ascending: Boolean = true)

data class FileDetails(
    val file: FileItem.File,
    val contentType: String?,
    val crc64: String?,
    val userMeta: Map<String, String>,
    /** ACL inherited from the bucket when the object has none of its own. */
    val effectiveAcl: Acl?,
    /** Unsigned URL only when public read access is confirmed for the file. */
    val publicUrl: String?,
    /** Image width x height when known (via image/info), else null. */
    val imageSize: Pair<Int, Int>?,
)

data class DeleteEstimate(val objectCount: Long, val totalBytes: Long, val versioningEnabled: Boolean?)

enum class ShareExpiry(val seconds: Long) { OneHour(3_600), OneDay(86_400), SevenDays(604_800) }

enum class LinkFormat { Url, Markdown, Html }

data class ShareRequest(
    val expirySeconds: Long?,          // null → public URL (only for confirmed public-read objects)
    val format: LinkFormat,
    val customDomain: String? = null,
)

data class ShareLink(
    val url: String,
    /** url wrapped in the requested format. */
    val formatted: String,
    /** Epoch millis; null when it never expires. */
    val expiresAtMillis: Long?,
    /** Max seconds allowed for this account (7 days, or STS remaining time). */
    val maxExpirySeconds: Long,
)

// ---------- Transfers ----------

/** A non-null taskId means the target key is only planned, not yet available. */
data class RenameResult(val key: String, val taskId: String? = null)

enum class TransferDirection(val label: String) {
    Upload("上传"), Download("下载"), Delete("删除"), Copy("复制"), Move("移动"), Rename("重命名")
}

enum class TransferStatus { Queued, Running, Paused, WaitingForWifi, WaitingForNetwork, Failed, Completed, Cancelled }

data class TransferTask(
    val id: String,
    val direction: TransferDirection,
    val displayName: String,
    val bucket: BucketRef,
    /** Object key for single-object tasks, prefix for folder tasks. */
    val key: String,
    /** content:// or file:// for uploads; saved MediaStore Uri for finished downloads. */
    val localUri: String?,
    val totalBytes: Long,
    val doneBytes: Long,
    val bytesPerSecond: Long,
    val partsDone: Int?,
    val partsTotal: Int?,
    val status: TransferStatus,
    val error: UiError?,
    /** Formatted link copied to the clipboard after upload, if any. */
    val copiedLink: String?,
    val createdAtMillis: Long,
    val finishedAtMillis: Long?,
    val batchId: String? = null,
    /** Original keys for a server-side copy, move or rename. */
    val sourceKeys: List<String> = emptyList(),
    val pendingSourceDelete: Boolean = false,
    val keptBoth: Boolean = false,
    val uploadLinkFormat: LinkFormat? = null,
    val accountId: String? = null,
    /** Encrypted on upload / decrypted on download (vault transfer, 0.7). */
    val encrypted: Boolean = false,
)

data class UploadItem(val uri: String, val displayName: String, val size: Long, val mimeType: String?)

enum class NamingRule { Keep, Timestamp, Random }
enum class ConflictPolicy { AutoRename, Overwrite, Skip }

data class UploadOptions(
    val naming: NamingRule = NamingRule.Keep,
    val conflict: ConflictPolicy = ConflictPolicy.AutoRename,
    val storageClass: StorageClass = StorageClass.Standard,
    val compressImages: Boolean = false,
    /** Null: don't copy a link after upload. */
    val copyLinkFormat: LinkFormat? = LinkFormat.Markdown,
)

// ---------- Settings ----------

enum class ThemeMode { System, Light, Dark }

data class AppSettings(
    val biometricLock: Boolean = false,
    val autoLockMinutes: Int = 1,
    val bigDownloadWifiOnly: Boolean = true,
    val wifiOnlyThresholdMb: Int = 200,
    val concurrentTransfers: Int = 3,
    val showThumbnails: Boolean = true,
    val downloadConfirmMb: Int = 500,
    val defaultShareExpiry: ShareExpiry = ShareExpiry.OneDay,
    val defaultLinkFormat: LinkFormat = LinkFormat.Url,
    val customDomain: String? = null,
    val themeMode: ThemeMode = ThemeMode.System,
    val dynamicColor: Boolean = false,
    val uploadOptions: UploadOptions = UploadOptions(),
    val sortOrder: SortOrder = SortOrder(),
    val gridColumns: Int = 3,
    val quickUpload: QuickUploadSettings = QuickUploadSettings(),
    /** Vaults lock this many minutes after the app goes to the background; 0 = at once, -1 = never. */
    val vaultAutoLockMinutes: Int = 5,
    /** Delete locally generated vault thumbnails whenever a vault locks. */
    val vaultClearThumbnailsOnLock: Boolean = true,
)

/** Default target and options for the "快传" share target, the screenshot tile and shortcuts. */
data class QuickUploadSettings(
    val accountId: String? = null,
    val location: Location? = null,
    val naming: NamingRule = NamingRule.Timestamp,
    /** Null: don't copy links after upload. */
    val linkFormat: LinkFormat? = LinkFormat.Markdown,
    val compressImages: Boolean = false,
) {
    val configured: Boolean get() = accountId != null && location != null
}

// ---------- Errors ----------

enum class ErrorKind {
    Network, AccessDenied, InvalidCredentials, CredentialsExpired, NotFound,
    ClockSkew, AlreadyExists, ArchiveNotRestored, Cancelled, Server, Unknown,
    /** Vault (0.7): locked and its keys are not available on this device. */
    VaultLocked,
    /** Vault (0.7): the password (or password + salt) does not open this vault. */
    WrongPassword,
    /** Vault (0.7): authentication failed while decrypting — the object is corrupted or was tampered with. */
    Tampered,
    /** An action that cannot apply here, e.g. a share link to an encrypted file or moving across a vault boundary. */
    NotSupported,
}

/** What the UI shows: what happened (title), why (message + code), and whether retry can help. */
data class UiError(
    val kind: ErrorKind,
    val title: String,
    val message: String,
    val code: String? = null,
    val requestId: String? = null,
    val retryable: Boolean = false,
    /** For AccessDenied: a ready-to-copy RAM policy JSON granting the missing action. */
    val suggestedPolicy: String? = null,
)

// ---------- Security checkup (0.5) ----------

/** Ordered from most to least severe; [Unknown] means the check could not run. */
enum class RiskLevel { High, Medium, Low, Info, Unknown, Passed }

enum class SecurityCheck { Identity, BucketAcl, Referer, IncompleteUploads, AbortUploadsRule, Versioning, Encryption, Logging }

/** One-tap fixes. Every fix is applied only after the user confirms [SecurityFinding.fixConfirm]. */
sealed interface SecurityFix {
    /** PutBucketAcl private. */
    data object MakePrivate : SecurityFix
    /** Edit the hotlink whitelist; [current] pre-fills the editor and keeps fields the editor doesn't show. */
    data class EditReferer(val current: RefererConfig) : SecurityFix
    /** Abort every incomplete multipart upload now. */
    data object AbortIncompleteUploads : SecurityFix
    /** Append a lifecycle rule that aborts incomplete multipart uploads after 7 days. */
    data object AddAbortUploadsRule : SecurityFix
    data object EnableVersioning : SecurityFix
    data object EnableEncryption : SecurityFix
}

/** All copy is Simplified Chinese, produced by the data layer (like [UiError]). */
data class SecurityFinding(
    val check: SecurityCheck,
    /** Null for account-level checks ([SecurityCheck.Identity]). */
    val bucket: BucketRef?,
    val level: RiskLevel,
    /** Short statement, e.g. 「任何人都能写入和删除文件」 or 「已设为私有」 when passed. */
    val title: String,
    /** What was found and what can go wrong. */
    val detail: String,
    /** How to fix it by hand; null when passed. */
    val advice: String? = null,
    val fix: SecurityFix? = null,
    /** Body of the confirmation dialog shown before applying [fix]. */
    val fixConfirm: String? = null,
    /** Aliyun console page for manual fixes. */
    val consoleUrl: String? = null,
    /** Why the check could not run (level == Unknown), incl. a suggested RAM policy for AccessDenied. */
    val error: UiError? = null,
)

data class BucketSecurity(val bucket: BucketRef, val findings: List<SecurityFinding>)

data class SecurityReport(
    val accountId: String,
    val checkedAtMillis: Long,
    val identity: SecurityFinding,
    /** Findings sorted by [RiskLevel] (most severe first) within each bucket. */
    val buckets: List<BucketSecurity>,
) {
    val findings: List<SecurityFinding> get() = listOf(identity) + buckets.flatMap { it.findings }
    fun count(level: RiskLevel): Int = findings.count { it.level == level }
}

// ---------- Photo backup (0.6) ----------

enum class BackupLayout { YearMonth, Flat }

/** Persisted backup preferences (device-wide, one backup per device). */
data class BackupConfig(
    val enabled: Boolean = false,
    val accountId: String? = null,
    /** Destination folder; the year/month subfolders are created under it. */
    val location: Location? = null,
    /** MediaStore BUCKET_ID values of the albums to back up. */
    val albumIds: Set<String> = emptySet(),
    val includeVideos: Boolean = true,
    val layout: BackupLayout = BackupLayout.YearMonth,
    val storageClass: StorageClass = StorageClass.Standard,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    /** Media added before this moment are not backed up; null backs up existing media too. */
    val onlyAfterMillis: Long? = null,
) {
    val configured: Boolean get() = accountId != null && location != null && albumIds.isNotEmpty()
}

data class MediaAlbum(
    /** MediaStore BUCKET_ID. */
    val id: String,
    val name: String,
    val imageCount: Int,
    val videoCount: Int,
    val totalBytes: Long,
    /** DCIM/Camera (or the device's camera folder). */
    val isCamera: Boolean,
    /** content:// URI of the newest item, for a cover thumbnail. */
    val coverUri: String?,
)

enum class BackupState {
    /** Backup is turned off. */
    Off,
    /** Everything selected is backed up. */
    Idle,
    Scanning,
    Running,
    WaitingForWifi,
    WaitingForCharging,
    WaitingForNetwork,
    /** Paused by the user. */
    Paused,
    /** Media read permission is missing; nothing can run. */
    NeedsPermission,
    /** Stopped by a problem the user must fix (credentials, target gone, no write permission); see [BackupStatus.error]. */
    NeedsAttention,
}

data class BackupStatus(
    val state: BackupState = BackupState.Off,
    /** Items of the selected albums already in the cloud. */
    val backedUpCount: Int = 0,
    /** Items still to upload (not counting failures). */
    val pendingCount: Int = 0,
    val pendingBytes: Long = 0,
    val failedCount: Int = 0,
    /** Progress of the current run (0/0 when not running). */
    val runDone: Int = 0,
    val runTotal: Int = 0,
    val currentName: String? = null,
    val lastCompletedAtMillis: Long? = null,
    /** Android 14+ "selected photos only" access: backup cannot see everything. */
    val partialMediaAccess: Boolean = false,
    /** Location (EXIF GPS) will be stripped because ACCESS_MEDIA_LOCATION is not granted. */
    val locationRedacted: Boolean = false,
    /** Why the backup stopped, for [BackupState.NeedsAttention]. */
    val error: UiError? = null,
)

data class BackupFailure(
    val mediaId: Long,
    val displayName: String,
    val error: UiError,
    val attempts: Int,
    val lastAttemptMillis: Long,
)

data class BackupEstimate(val count: Int, val bytes: Long)

// ---------- Encrypted vaults (0.7) ----------

/**
 * A folder whose contents are encrypted on the device (rclone crypt format). Everything under [root] is
 * encrypted; [root] itself keeps its plaintext name and holds the `.yunxia-vault` marker object.
 */
data class Vault(
    /** Stable id: same account + bucket + root always gives the same id. */
    val id: String,
    val accountId: String,
    /** Plaintext location of the vault folder; prefix ends with "/". */
    val root: Location,
    val nameEncryption: NameEncryption,
    val encryptDirectoryNames: Boolean,
    /**
     * Keys are kept on this device (wrapped by an Android Keystore key), so background transfers work
     * while the vault is locked and unlocking needs only the device's biometric / screen lock.
     */
    val remembered: Boolean,
    /** Browsing, previews and new transfers are allowed right now. */
    val unlocked: Boolean,
)

data class VaultOptions(
    val nameEncryption: NameEncryption = NameEncryption.Standard,
    val encryptDirectoryNames: Boolean = true,
    val remember: Boolean = true,
)
