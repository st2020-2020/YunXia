package app.yunxia.core.data.internal.store

import app.yunxia.core.data.AppSettings
import app.yunxia.core.data.BucketSummary
import app.yunxia.core.data.ConflictPolicy
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Favorite
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKinds
import app.yunxia.core.data.FilePage
import app.yunxia.core.data.LinkFormat
import app.yunxia.core.data.Location
import app.yunxia.core.data.NamingRule
import app.yunxia.core.data.QuickUploadSettings
import app.yunxia.core.data.ShareExpiry
import app.yunxia.core.data.SortField
import app.yunxia.core.data.SortOrder
import app.yunxia.core.data.ThemeMode
import app.yunxia.core.data.UiError
import app.yunxia.core.data.UploadOptions
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.BucketStat
import app.yunxia.core.oss.StorageClass
import kotlinx.serialization.Serializable

// Models.kt classes cannot carry @Serializable, so persistence goes through these DTOs.

@Serializable
internal data class BucketRefDto(val name: String, val region: String = "") {
    fun toModel() = BucketRef(name, region)
}

internal fun BucketRef.toDto() = BucketRefDto(name, region)

@Serializable
internal data class LocationDto(val bucket: BucketRefDto, val prefix: String = "") {
    fun toModel() = Location(bucket.toModel(), prefix)
}

internal fun Location.toDto() = LocationDto(bucket.toDto(), prefix)

@Serializable
internal data class UploadOptionsDto(
    val naming: NamingRule = NamingRule.Keep,
    val conflict: ConflictPolicy = ConflictPolicy.AutoRename,
    val storageClass: StorageClass = StorageClass.Standard,
    val compressImages: Boolean = false,
    val copyLink: Boolean = true,
    val copyLinkFormat: LinkFormat = LinkFormat.Markdown,
) {
    fun toModel() = UploadOptions(naming, conflict, storageClass, compressImages, if (copyLink) copyLinkFormat else null)
}

internal fun UploadOptions.toDto() = UploadOptionsDto(
    naming, conflict, storageClass, compressImages, copyLinkFormat != null, copyLinkFormat ?: LinkFormat.Markdown,
)

@Serializable
internal data class QuickUploadDto(
    val accountId: String? = null,
    val location: LocationDto? = null,
    val naming: NamingRule = NamingRule.Timestamp,
    val copyLink: Boolean = true,
    val linkFormat: LinkFormat = LinkFormat.Markdown,
    val compressImages: Boolean = false,
) {
    fun toModel() = QuickUploadSettings(
        // A half-configured target (account without location or vice versa) is treated as not configured.
        accountId = accountId?.takeIf { location != null },
        location = location?.toModel()?.takeIf { accountId != null },
        naming = naming,
        linkFormat = if (copyLink) linkFormat else null,
        compressImages = compressImages,
    )
}

internal fun QuickUploadSettings.toDto() = QuickUploadDto(
    accountId, location?.toDto(), naming, linkFormat != null, linkFormat ?: LinkFormat.Markdown, compressImages,
)

private val D = AppSettings()

@Serializable
internal data class SettingsDto(
    val biometricLock: Boolean = D.biometricLock,
    val autoLockMinutes: Int = D.autoLockMinutes,
    val bigDownloadWifiOnly: Boolean = D.bigDownloadWifiOnly,
    val wifiOnlyThresholdMb: Int = D.wifiOnlyThresholdMb,
    val concurrentTransfers: Int = D.concurrentTransfers,
    val showThumbnails: Boolean = D.showThumbnails,
    val downloadConfirmMb: Int = D.downloadConfirmMb,
    val defaultShareExpiry: ShareExpiry = D.defaultShareExpiry,
    val defaultLinkFormat: LinkFormat = D.defaultLinkFormat,
    val customDomain: String? = D.customDomain,
    val themeMode: ThemeMode = D.themeMode,
    val dynamicColor: Boolean = D.dynamicColor,
    val uploadOptions: UploadOptionsDto = D.uploadOptions.toDto(),
    val sortField: SortField = D.sortOrder.field,
    val sortAscending: Boolean = D.sortOrder.ascending,
    val gridColumns: Int = D.gridColumns,
    val quickUpload: QuickUploadDto = D.quickUpload.toDto(),
    val vaultAutoLockMinutes: Int = D.vaultAutoLockMinutes,
    val vaultClearThumbnailsOnLock: Boolean = D.vaultClearThumbnailsOnLock,
) {
    fun toModel() = AppSettings(
        biometricLock = biometricLock,
        autoLockMinutes = autoLockMinutes,
        bigDownloadWifiOnly = bigDownloadWifiOnly,
        wifiOnlyThresholdMb = wifiOnlyThresholdMb,
        concurrentTransfers = concurrentTransfers,
        showThumbnails = showThumbnails,
        downloadConfirmMb = downloadConfirmMb,
        defaultShareExpiry = defaultShareExpiry,
        defaultLinkFormat = defaultLinkFormat,
        customDomain = customDomain,
        themeMode = themeMode,
        dynamicColor = dynamicColor,
        uploadOptions = uploadOptions.toModel(),
        sortOrder = SortOrder(sortField, sortAscending),
        gridColumns = gridColumns,
        quickUpload = quickUpload.toModel(),
        vaultAutoLockMinutes = vaultAutoLockMinutes,
        vaultClearThumbnailsOnLock = vaultClearThumbnailsOnLock,
    )
}

internal fun AppSettings.toDto() = SettingsDto(
    biometricLock, autoLockMinutes, bigDownloadWifiOnly, wifiOnlyThresholdMb, concurrentTransfers, showThumbnails,
    downloadConfirmMb, defaultShareExpiry, defaultLinkFormat, customDomain, themeMode, dynamicColor,
    uploadOptions.toDto(), sortOrder.field, sortOrder.ascending, gridColumns, quickUpload.toDto(),
    vaultAutoLockMinutes, vaultClearThumbnailsOnLock,
)

@Serializable
internal data class UiErrorDto(
    val kind: ErrorKind = ErrorKind.Unknown,
    val title: String,
    val message: String,
    val code: String? = null,
    val requestId: String? = null,
    val retryable: Boolean = false,
    val suggestedPolicy: String? = null,
) {
    fun toModel() = UiError(kind, title, message, code, requestId, retryable, suggestedPolicy)
}

internal fun UiError.toDto() = UiErrorDto(kind, title, message, code, requestId, retryable, suggestedPolicy)

@Serializable
internal data class FavoriteDto(val location: LocationDto, val label: String, val fileKey: String? = null) {
    fun toModel() = Favorite(location.toModel(), label, fileKey)
}

internal fun Favorite.toDto() = FavoriteDto(location.toDto(), label, fileKey)

@Serializable
internal data class BucketSummaryDto(
    val ref: BucketRefDto,
    val storageClass: StorageClass = StorageClass.Standard,
    val acl: Acl? = null,
    val storageBytes: Long? = null,
    val objectCount: Long? = null,
) {
    fun toModel() = BucketSummary(
        ref.toModel(), storageClass, acl,
        if (storageBytes != null && objectCount != null) BucketStat(storageBytes, objectCount) else null,
    )
}

internal fun BucketSummary.toDto() = BucketSummaryDto(ref.toDto(), storageClass, acl, stat?.storageBytes, stat?.objectCount)

@Serializable
internal data class FileItemDto(
    val folder: Boolean,
    val name: String,
    /** Prefix for folders, key for files. */
    val path: String,
    val size: Long = 0,
    val lastModifiedMillis: Long? = null,
    val eTag: String? = null,
    val storageClass: StorageClass = StorageClass.Standard,
)

@Serializable
internal data class FilePageDto(
    val bucket: BucketRefDto,
    val items: List<FileItemDto>,
    val nextToken: String? = null,
    val hasFolderMarker: Boolean = false,
) {
    fun toModel(): FilePage {
        val b = bucket.toModel()
        return FilePage(
            items = items.map {
                if (it.folder) FileItem.Folder(it.name, Location(b, it.path))
                else FileItem.File(it.name, b, it.path, it.size, it.lastModifiedMillis, it.eTag, it.storageClass, FileKinds.of(it.name))
            },
            nextToken = nextToken,
            hasFolderMarker = hasFolderMarker,
        )
    }
}

internal fun FilePage.toDto(bucket: BucketRef) = FilePageDto(
    bucket.toDto(),
    items.map {
        when (it) {
            is FileItem.Folder -> FileItemDto(folder = true, name = it.name, path = it.location.prefix)
            is FileItem.File -> FileItemDto(false, it.name, it.key, it.size, it.lastModifiedMillis, it.eTag, it.storageClass)
        }
    },
    nextToken,
    hasFolderMarker,
)
