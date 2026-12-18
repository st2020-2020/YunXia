package app.yunxia.navigation

import app.yunxia.core.data.Location
import app.yunxia.core.oss.BucketRef
import kotlinx.serialization.Serializable

@Serializable data object WelcomeRoute
@Serializable data class AddAccountRoute(val sts: Boolean = false, val editId: String? = null)
@Serializable data object BucketsRoute
@Serializable data object UpdateRoute
@Serializable data object HistoryRoute
@Serializable data class BrowserRoute(
    val bucket: String,
    val region: String,
    val prefix: String = "",
    val search: Boolean = false,
    val pickingShare: Boolean = false,
) {
    val location: Location get() = Location(BucketRef(bucket, region), prefix)
}
@Serializable data class PreviewRoute(val bucket: String, val region: String, val key: String)
@Serializable data class ShareLinkRoute(val bucket: String, val region: String, val key: String)
@Serializable data object AccountsRoute
@Serializable data object SecurityCheckRoute
@Serializable data object QuickUploadRoute
@Serializable data object BackupRoute

/** 新建加密保险箱: [parentPrefix] is where a new folder is made; [existingPrefix] turns that empty folder into the vault. */
@Serializable data class VaultCreateRoute(
    val bucket: String,
    val region: String,
    val parentPrefix: String = "",
    val existingPrefix: String? = null,
)
@Serializable data class VaultOpenExistingRoute(val bucket: String, val region: String, val prefix: String)
@Serializable data object VaultSettingsRoute

fun Location.toRoute() = BrowserRoute(bucket.name, bucket.region, prefix)
