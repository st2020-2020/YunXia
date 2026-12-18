package app.yunxia.core.data.internal.vault

import app.yunxia.core.data.AppException
import app.yunxia.core.data.Location
import app.yunxia.core.data.internal.error.VaultErrors
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.OssGateway
import java.util.concurrent.ConcurrentHashMap

/** Largest marker object read; real markers are a few hundred bytes. */
internal const val MARKER_MAX_BYTES = 64L * 1024

/**
 * Finds vaults from their `.yunxia-vault` markers. Listing a folder discovers the vault rooted there; uploads,
 * quick upload and backup targets may point below a vault this device never listed (a typed path, an old setting),
 * so [find] also probes every ancestor folder. Folders found without a marker are remembered for the process
 * lifetime (one request per folder, not per upload); [forgetMisses] clears that when a vault is set up.
 */
internal class VaultDiscovery(private val manager: VaultManager) {
    private val misses = ConcurrentHashMap.newKeySet<String>()

    fun forgetMisses() = misses.clear()

    /**
     * Registers the vault whose marker is at [root] (a non-empty prefix ending with "/"); null when there is no
     * usable marker. AccessDenied / NoSuchKey count as no marker; other OSS errors propagate. Throws [AppException]
     * NotSupported for a marker written by a newer 云匣.
     */
    suspend fun discoverAt(accountId: String, gw: OssGateway, root: Location): VaultRecord? {
        val bytes = try {
            gw.readBytes(root.bucket, root.prefix + MARKER_NAME, MARKER_MAX_BYTES)
        } catch (e: OssException) {
            if (e.kind == OssErrorKind.AccessDenied || e.kind == OssErrorKind.NoSuchKey) return null
            throw e
        }
        val marker = try {
            VaultMarker.decode(bytes)
        } catch (e: VaultMarker.Invalid) {
            if (e.newerVersion) throw AppException(newerVersion())
            return null
        }
        return manager.discovered(accountId, root, marker)
    }

    /** Known vault containing [location] (root or below), probing the markers of [location] and its ancestors. */
    suspend fun find(accountId: String, gw: OssGateway, location: Location): VaultRecord? {
        manager.forLocation(accountId, location)?.let { return it }
        // A vault root is never the bucket root (see normalizeRoot), so "" is not probed.
        for (prefix in ancestorPrefixes(location.prefix)) {
            val miss = "$accountId|${location.bucket.name}|$prefix"
            if (miss in misses) continue
            val found = discoverAt(accountId, gw, Location(location.bucket, prefix))
            if (found != null) return manager.forLocation(accountId, location) ?: found
            misses.add(miss)
        }
        return null
    }

    companion object {
        fun newerVersion() = VaultErrors.notSupported("需要更新云匣", "这个保险箱由更新版本的云匣创建，请先升级到最新版本。")

        /** "a/b/c/" → ["a/", "a/b/", "a/b/c/"]; a key's last segment ("a/b.jpg") is not a folder. */
        internal fun ancestorPrefixes(prefix: String): List<String> {
            val out = ArrayList<String>()
            var end = prefix.indexOf('/')
            while (end >= 0) {
                out += prefix.substring(0, end + 1)
                end = prefix.indexOf('/', end + 1)
            }
            return out
        }
    }
}
