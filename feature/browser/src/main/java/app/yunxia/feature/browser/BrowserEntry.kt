package app.yunxia.feature.browser

import androidx.compose.runtime.Composable
import app.yunxia.core.data.Location
import app.yunxia.core.oss.BucketRef

/** Active bucket and its files, with a searchable switcher for spaces and accounts. */
@Composable
fun BucketsScreen(
    onOpenLocation: (Location) -> Unit,
    onOpenPreview: (BucketRef, String) -> Unit,
    onShareLink: (BucketRef, String) -> Unit,
    onUpload: (Location) -> Unit,
    onAddAccount: () -> Unit,
    onManageAccounts: () -> Unit,
    onSearch: (Location) -> Unit,
    chooseSpace: Boolean = false,
    /** 新建加密保险箱 in the 添加 menu of a bucket's root (0.7); hidden while null. */
    onCreateVault: ((parent: Location, existingFolder: Location?) -> Unit)? = null,
    /** The backup folder on the home page. */
    onOpenBackup: () -> Unit = {},
) {
    BucketsRoute(onOpenLocation, onAddAccount, onManageAccounts, onOpenPreview, onShareLink, onUpload, onSearch, chooseSpace,
        onCreateVault, onOpenBackup)
}

/**
 * One folder: breadcrumbs, type filter chips, sort, list/grid, multi-select, detail sheet,
 * rename / move / delete dialogs and the add menu.
 */
@Composable
fun BrowserScreen(
    location: Location,
    onNavigate: (Location) -> Unit,
    onBack: () -> Unit,
    onOpenPreview: (bucket: BucketRef, key: String) -> Unit,
    onShareLink: (bucket: BucketRef, key: String) -> Unit,
    onUpload: (Location) -> Unit,
    onSearch: (Location) -> Unit,
    searchMode: Boolean = false,
    pickingShare: Boolean = false,
    onManageHistory: () -> Unit = {},
    /** 新建加密保险箱: a new vault folder under [parent], or turn the empty [existingFolder] into one (0.7). */
    onCreateVault: (parent: Location, existingFolder: Location?) -> Unit = { _, _ -> },
    /** 作为加密文件夹打开: an rclone crypt folder without the vault marker (0.7). */
    onOpenExistingVault: (folder: Location) -> Unit = {},
) {
    BrowserRoute(location, onNavigate, onBack, onOpenPreview, onShareLink, onUpload, onSearch,
        searchMode = searchMode, pickingShare = pickingShare, onManageHistory = onManageHistory,
        onCreateVault = onCreateVault, onOpenExistingVault = onOpenExistingVault)
}

/**
 * Full-screen dialog to pick a folder (bucket list → folders, breadcrumbs, 新建文件夹, 「选择此文件夹」).
 * Used by 移动到 / 复制到 inside the browser and by the upload sheet's 更改.
 */
@Composable
fun FolderPickerDialog(
    title: String,
    initial: Location?,
    onPick: (Location) -> Unit,
    onDismiss: () -> Unit,
    uploadAccountId: String? = null,
) {
    FolderPickerRoute(title, initial, onPick, onDismiss, uploadAccountId = uploadAccountId)
}

/** Signed / public link with expiry, format, domain, QR code, copy and share. */
@Composable
fun ShareLinkScreen(
    bucket: BucketRef,
    key: String,
    onBack: () -> Unit,
) {
    ShareLinkRoute(bucket, key, onBack)
}
