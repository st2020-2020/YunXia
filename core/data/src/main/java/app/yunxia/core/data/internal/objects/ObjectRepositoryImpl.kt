package app.yunxia.core.data.internal.objects

import app.yunxia.core.crypto.ContentCipher
import app.yunxia.core.data.AppException
import app.yunxia.core.data.DeleteEstimate
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.FileDetails
import app.yunxia.core.data.FileItem
import app.yunxia.core.data.FileKind
import app.yunxia.core.data.FileKinds
import app.yunxia.core.data.FilePage
import app.yunxia.core.data.LinkFormatter
import app.yunxia.core.data.Location
import app.yunxia.core.data.ObjectRepository
import app.yunxia.core.data.RenameResult
import app.yunxia.core.data.ShareLink
import app.yunxia.core.data.ShareRequest
import app.yunxia.core.data.internal.GB
import app.yunxia.core.data.internal.SharePolicy
import app.yunxia.core.data.internal.account.AccountRepositoryImpl
import app.yunxia.core.data.internal.bucket.effectiveObjectAcl
import app.yunxia.core.data.internal.bucket.isPublic
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.error.ErrorMapper
import app.yunxia.core.data.internal.error.VaultErrors
import app.yunxia.core.data.internal.error.appError
import app.yunxia.core.data.internal.error.mapErrors
import app.yunxia.core.data.internal.settings.SettingsRepositoryImpl
import app.yunxia.core.data.internal.transfer.TransferRepositoryImpl
import app.yunxia.core.data.internal.vault.DecryptServer
import app.yunxia.core.data.internal.vault.MARKER_NAME
import app.yunxia.core.data.internal.vault.PlainSource
import app.yunxia.core.data.internal.vault.ServedObject
import app.yunxia.core.data.internal.vault.VaultDiscovery
import app.yunxia.core.data.internal.vault.VaultListing
import app.yunxia.core.data.internal.vault.VaultManager
import app.yunxia.core.data.internal.vault.VaultPaths
import app.yunxia.core.data.internal.vault.VaultRecord
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.ListPage
import app.yunxia.core.oss.ObjectEntry
import app.yunxia.core.oss.ObjectMeta
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.OssGateway
import app.yunxia.core.oss.StorageClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** One file or folder to copy; folders are prefixes ending with "/" on both sides. */
internal data class CopySpec(val sourceKey: String, val targetKey: String)

/**
 * Long-running object operations that run as transfer tasks. For vault content (0.7) the keys are object keys
 * (encrypted names) and [plain] / [plainSpecs] carry the plaintext names the transfer list shows.
 */
internal interface BackgroundOps {
    suspend fun enqueueDelete(
        accountId: String, bucket: BucketRef, keys: List<String>, prefixes: List<String>,
        vaultId: String? = null, plain: List<String>? = null,
    ): String
    suspend fun enqueueCopy(
        accountId: String, bucket: BucketRef, specs: List<CopySpec>, deleteSource: Boolean, rename: Boolean = false,
        vaultId: String? = null, plainSpecs: List<CopySpec>? = null,
    ): String
}

internal const val INLINE_DELETE_LIMIT = 1000

/** Recursive listing cap for searching inside a vault: names are decrypted on the device. */
internal const val VAULT_SEARCH_LIMIT = 10_000

internal fun thumbnailProcess(sizePx: Int) = "image/resize,m_lfit,w_$sizePx,h_$sizePx/format,webp"

internal fun StorageClass.isArchive() =
    this == StorageClass.Archive || this == StorageClass.ColdArchive || this == StorageClass.DeepColdArchive

/** Parent prefix of a key or folder prefix: "a/b/c.txt" → "a/b/", "a/b/" → "a/", "x" → "". */
internal fun parentPrefixOf(keyOrPrefix: String): String {
    val t = keyOrPrefix.trimEnd('/')
    return if (t.contains('/')) t.substringBeforeLast('/') + "/" else ""
}

internal fun nameOf(keyOrPrefix: String) = keyOrPrefix.trimEnd('/').substringAfterLast('/')

/**
 * The vault that both [items] and [target] are in (null: all outside vaults). Anything crossing a vault boundary
 * (in → out, out → in, vault A → vault B) throws NotSupported: a server-side copy keeps the bytes as they are.
 * A vault root folder itself counts as outside (it is a plaintext item of its parent).
 */
internal fun requireSameVault(
    vaults: VaultManager, accountId: String, bucket: BucketRef, items: List<String>, target: Location,
): VaultRecord? {
    val targetVault = vaults.forLocation(accountId, target)
    for (item in items) {
        if (vaults.forItem(accountId, bucket, item)?.id != targetVault?.id) throw AppException(VaultErrors.crossBoundary())
    }
    return targetVault
}

/**
 * Objects of the current account. Inside a vault (0.7) every method takes and returns plaintext keys; they are
 * mapped to encrypted object keys through [VaultManager] right before each OSS request.
 */
internal class ObjectRepositoryImpl(
    private val accounts: AccountRepositoryImpl,
    private val settings: SettingsRepositoryImpl,
    private val pageCache: PageCache,
    private val vaults: VaultManager,
    private val discovery: VaultDiscovery,
    private val server: DecryptServer,
    private val plain: PlainSource,
    /** Called after vault roots were deleted (or queued for deletion) so the device forgets them. */
    private val onVaultRootsDeleted: suspend (List<String>) -> Unit,
    private val background: () -> BackgroundOps,
) : ObjectRepository {

    private fun current() = accounts.pool.current()

    // ---------- listing ----------

    override suspend fun cachedPage(location: Location): FilePage? {
        val accountId = accounts.session.value?.accountId ?: return null
        vaults.forLocation(accountId, location)?.let { vault ->
            // Decrypted pages exist only in memory and only while the vault is unlocked.
            return if (vaults.isUnlocked(vault)) pageCache.getMemory(accountId, location) else null
        }
        return pageCache.get(accountId, location)?.let { markVaultRoots(accountId, it) }
    }

    override suspend fun listPage(location: Location, token: String?, pageSize: Int): FilePage =
        mapErrors(ErrorContext(location.bucket.name, location.prefix, "oss:ListObjects")) {
            val (record, gw) = current()
            list(record.id, gw, location, token, pageSize.coerceIn(1, 1000), cache = true)
        }

    override suspend fun uploadPage(accountId: String, location: Location, token: String?): FilePage =
        withContext(Dispatchers.IO) {
            mapErrors(ErrorContext(location.bucket.name, location.prefix, "oss:ListObjects")) {
                accounts.pool.acquire(accountId).use { lease ->
                    list(accountId, lease.gateway, location, token, 200, cache = false)
                }
            }
        }

    private suspend fun list(
        accountId: String, gw: OssGateway, location: Location, token: String?, pageSize: Int, cache: Boolean,
    ): FilePage {
        vaults.forLocation(accountId, location)?.let { return listVault(accountId, gw, location, it, token, pageSize, cache) }
        val page = gw.listObjects(location.bucket, location.prefix, "/", token, pageSize)
        if (location.prefix.isNotEmpty() && page.objects.any { it.key == location.prefix + MARKER_NAME }) {
            discoverVault(accountId, gw, location)?.let {
                if (cache) pageCache.invalidate(accountId, location.bucket.name, location.prefix)
                return listVault(accountId, gw, location, it, token, pageSize, cache)
            }
        }
        val result = markVaultRoots(accountId, toFilePage(location, page))
        if (cache && token == null) pageCache.put(accountId, location, result)
        return result
    }

    /**
     * Registers the vault whose marker sits in [location]; null when the marker is unreadable. A policy that may list
     * but not read (or a marker deleted meanwhile) keeps the plain listing this folder had before 0.7.
     */
    private suspend fun discoverVault(accountId: String, gw: OssGateway, location: Location): VaultRecord? =
        discovery.discoverAt(accountId, gw, location)

    private suspend fun listVault(
        accountId: String, gw: OssGateway, location: Location, vault: VaultRecord, token: String?, pageSize: Int,
        cache: Boolean,
    ): FilePage {
        val paths = vaults.paths(vault) ?: return lockedPage(vault)
        var objectPrefix = paths.objectKey(location.prefix)
        var page = gw.listObjects(location.bucket, objectPrefix, "/", token, pageSize)
        if (token == null && page.folders.isEmpty() && page.objects.isEmpty() && objectPrefix != location.prefix) {
            // Opened without a listing of its parent (e.g. a favorite): it may be a plain folder put there by another
            // tool. Encrypted wins, so only an empty encrypted folder falls back to the plain one.
            val plain = gw.listObjects(location.bucket, location.prefix, "/", null, pageSize)
            if (plain.folders.isNotEmpty() || plain.objects.isNotEmpty()) {
                learnRawChain(paths, location.prefix)
                objectPrefix = location.prefix
                page = plain
            }
        }
        val result = VaultListing.page(location, objectPrefix, paths, page)
        // Never on disk; and not at all if the vault locked while the request was running.
        if (cache && token == null && vaults.isUnlocked(vault)) pageCache.putMemory(accountId, location, result)
        return result
    }

    /** Records every folder from the vault root down to [prefix] as plain. */
    private fun learnRawChain(paths: VaultPaths, prefix: String) {
        var end = prefix.indexOf('/', paths.rootPrefix.length)
        while (end >= 0) {
            paths.raw.add(prefix.substring(0, end + 1))
            end = prefix.indexOf('/', end + 1)
        }
    }

    private fun lockedPage(vault: VaultRecord) = FilePage(emptyList(), null, lockedVault = vault.toModel(unlocked = false))

    /** Folders that are vault roots get the lock icon (also for pages read back from the disk cache). */
    private fun markVaultRoots(accountId: String, page: FilePage): FilePage {
        if (vaults.registry.ofAccount(accountId).isEmpty()) return page
        return page.copy(
            items = page.items.map { item ->
                if (item is FileItem.Folder && !item.encrypted &&
                    vaults.rootAt(accountId, item.location.bucket, item.location.prefix) != null
                ) item.copy(encrypted = true) else item
            },
        )
    }

    private fun toFilePage(location: Location, page: ListPage): FilePage {
        val folders = page.folders
            .filter { it != location.prefix && it.startsWith(location.prefix) }
            .map { FileItem.Folder(nameOf(it), Location(location.bucket, it)) }
        val files = page.objects
            .filter { it.key != location.prefix && !it.key.endsWith("/") }
            .map { it.toFile(location.bucket) }
        return FilePage(folders + files, page.nextContinuationToken, page.objects.any { it.key == location.prefix })
    }

    override suspend fun search(location: Location, query: String, token: String?): FilePage =
        mapErrors(ErrorContext(location.bucket.name, location.prefix, "oss:ListObjects")) {
            val q = query.trim().trimStart('/')
            if (q.isBlank()) return@mapErrors FilePage(emptyList(), null)
            val (record, gw) = current()
            vaults.forLocation(record.id, location)?.let { return@mapErrors searchVault(gw, location, it, q, token) }
            val page = gw.listObjects(location.bucket, location.prefix + q, null, token, 200)
            val items = page.objects
                .filter { it.key != location.prefix && vaults.forItem(record.id, location.bucket, it.key) == null }
                .map { e ->
                    if (e.key.endsWith("/")) FileItem.Folder(nameOf(e.key), Location(location.bucket, e.key))
                    else e.toFile(location.bucket)
                }
            val marked = markVaultRoots(record.id, FilePage(items, null)).items
            FilePage(marked.sortedBy { it !is FileItem.Folder }, page.nextContinuationToken)
        }

    /** Decrypts every name under [location] (up to [VAULT_SEARCH_LIMIT] objects) and matches on the device. */
    private suspend fun searchVault(gw: OssGateway, location: Location, vault: VaultRecord, q: String, token: String?): FilePage {
        val paths = vaults.paths(vault) ?: return lockedPage(vault)
        if (token != null) return FilePage(emptyList(), null)
        val entries = ArrayList<ObjectEntry>()
        forEachObjectWhile(gw, location.bucket, paths.objectKey(location.prefix)) { e ->
            entries += e
            entries.size < VAULT_SEARCH_LIMIT
        }
        return FilePage(VaultListing.search(location, q, paths, entries), null)
    }

    // ---------- single objects ----------

    /**
     * A visible key resolved to its object. Outside vaults the key is the object key. Inside, [encrypted] tells
     * whether the content is encrypted (plain objects written by other tools are served as they are).
     */
    private class Resolved(val vault: VaultRecord?, val paths: VaultPaths?, val objectKey: String, val encrypted: Boolean)

    /** Resolution from what this session learned from listings; unknown names count as encrypted. */
    private fun resolve(accountId: String, bucket: BucketRef, key: String): Resolved {
        val vault = vaults.forItem(accountId, bucket, key) ?: return Resolved(null, null, key, false)
        val paths = vaults.requirePaths(vault)
        return Resolved(vault, paths, paths.objectKey(key), paths.isEncrypted(key))
    }

    /**
     * [resolve] for a single file, confirmed with HEAD: when the encrypted object doesn't exist (e.g. a key opened
     * without listing its folder first), the plain object of the same name is used instead. Encrypted wins.
     */
    private suspend fun resolveFile(gw: OssGateway, accountId: String, bucket: BucketRef, key: String): Pair<Resolved, ObjectMeta> {
        val r = resolve(accountId, bucket, key)
        val paths = r.paths
        try {
            return r to gw.headObject(bucket, r.objectKey)
        } catch (e: OssException) {
            if (e.kind != OssErrorKind.NoSuchKey || paths == null || !r.encrypted) throw e
            for (candidate in listOf(paths.objectKey(key, rawLast = true), key).distinct()) {
                if (candidate == r.objectKey) continue
                val meta = try {
                    gw.headObject(bucket, candidate)
                } catch (miss: OssException) {
                    if (miss.kind == OssErrorKind.NoSuchKey) continue
                    throw miss
                }
                paths.raw.add(candidate)
                return Resolved(r.vault, paths, candidate, encrypted = false) to meta
            }
            throw e
        }
    }

    /** Object key of a visible key or folder prefix (identity outside vaults). */
    private fun objectKeyOf(accountId: String, bucket: BucketRef, key: String): String = resolve(accountId, bucket, key).objectKey

    override suspend fun details(bucket: BucketRef, key: String): FileDetails =
        mapErrors(ErrorContext(bucket.name, key, "oss:GetObject")) {
            val (record, gw) = current()
            val name = nameOf(key)
            val (r, meta) = resolveFile(gw, record.id, bucket, key)
            val acl = gw.effectiveObjectAcl(bucket, r.objectKey)
            if (r.encrypted) {
                val file = FileItem.File(
                    name, bucket, key, ContentCipher.decryptedSize(meta.size) ?: meta.size, meta.lastModifiedMillis,
                    meta.eTag, meta.storageClass, FileKinds.of(name), encrypted = true,
                )
                return@mapErrors FileDetails(
                    file = file,
                    // The stored type is always application/octet-stream; show what the plaintext is.
                    contentType = TransferRepositoryImpl.mimeOf(name) ?: meta.contentType,
                    crc64 = meta.crc64,
                    userMeta = meta.userMeta,
                    effectiveAcl = acl,
                    publicUrl = null,
                    imageSize = null,
                )
            }
            val file = FileItem.File(name, bucket, key, meta.size, meta.lastModifiedMillis, meta.eTag, meta.storageClass, FileKinds.of(name))
            FileDetails(
                file = file,
                contentType = meta.contentType,
                crc64 = meta.crc64,
                userMeta = meta.userMeta,
                effectiveAcl = acl,
                publicUrl = if (acl.isPublic()) gw.publicUrl(bucket, r.objectKey, settings.settings.value.customDomain) else null,
                imageSize = null,
            )
        }

    override suspend fun createFolder(parent: Location, name: String): Location {
        val clean = name.trim().trim('/')
        if (clean.isEmpty() || clean.contains('/') || clean == "." || clean == "..") {
            throw appError(ErrorKind.Unknown, "文件夹名称不可用", "名称不能为空，也不能包含「/」。请换一个名称。")
        }
        val target = parent.child(clean)
        return mapErrors(ErrorContext(parent.bucket.name, target.prefix, "oss:PutObject")) {
            val (record, gw) = current()
            // New folders inside a vault are always encrypted, also inside a plain folder of the vault.
            val objectKey = vaults.forLocation(record.id, parent)
                ?.let { vaults.requirePaths(it).objectKey(target.prefix, rawLast = false) }
                ?: target.prefix
            gw.putEmptyObject(parent.bucket, objectKey)
            pageCache.invalidate(record.id, parent.bucket.name, target.prefix)
            target
        }
    }

    override suspend fun estimateDelete(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>): DeleteEstimate =
        mapErrors(ErrorContext(bucket.name, folderPrefixes.firstOrNull() ?: keys.firstOrNull(), "oss:ListObjects")) {
            val (record, gw) = current()
            var count = 0L
            var bytes = 0L
            val resolved = keys.map { resolve(record.id, bucket, it) }
            val sizes = sizesOf(gw, bucket, resolved.map { it.objectKey })
            for (r in resolved) {
                val s = sizes[r.objectKey] ?: continue
                count++; bytes += if (r.encrypted) ContentCipher.decryptedSize(s) ?: s else s
            }
            for (prefix in folderPrefixes.distinct()) {
                val r = resolve(record.id, bucket, prefix)
                forEachObject(gw, bucket, r.objectKey) { e ->
                    count++
                    // Inside a vault, report plaintext sizes of encrypted files.
                    val encrypted = r.paths?.plainName(e.key.substringAfterLast('/'), folder = false) != null
                    bytes += if (encrypted) ContentCipher.decryptedSize(e.size) ?: e.size else e.size
                }
            }
            DeleteEstimate(count, bytes, versioningEnabled = null)
        }

    override suspend fun delete(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>): String? =
        mapErrors(ErrorContext(bucket.name, folderPrefixes.firstOrNull() ?: keys.firstOrNull(), "oss:DeleteObject")) {
            val (record, gw) = current()
            val objectKeys = keys.map { objectKeyOf(record.id, bucket, it) }
            val objectPrefixes = folderPrefixes.map { objectKeyOf(record.id, bucket, it) }
            val vaultId = (keys + folderPrefixes).firstNotNullOfOrNull { vaults.forItem(record.id, bucket, it) }?.id
            // Deleting a vault folder (or a folder holding one) needs no keys; the device forgets that vault after.
            val deletedRoots = folderPrefixes.flatMap { vaults.rootsWithin(record.id, bucket, it) }.map { it.id }
            val all = LinkedHashSet(objectKeys)
            var tooMany = all.size > INLINE_DELETE_LIMIT
            for (prefix in objectPrefixes.distinct()) {
                if (tooMany) break
                all += prefix
                tooMany = !forEachObjectWhile(gw, bucket, prefix) { e -> all += e.key; all.size <= INLINE_DELETE_LIMIT }
            }
            if (tooMany) {
                val id = background().enqueueDelete(
                    record.id, bucket, objectKeys, objectPrefixes,
                    vaultId = vaultId, plain = if (vaultId != null) keys + folderPrefixes else null,
                )
                if (deletedRoots.isNotEmpty()) onVaultRootsDeleted(deletedRoots)
                return@mapErrors id
            }
            if (all.isNotEmpty()) {
                val result = gw.deleteObjects(bucket, all.toList())
                result.failed.entries.firstOrNull()?.let { (key, code) ->
                    throw OssException(ErrorMapper.kindFromCode(code), code = code, message = "删除 ${nameOf(key)} 失败", deniedAction = "oss:DeleteObject")
                }
            }
            (keys + folderPrefixes).forEach { pageCache.invalidate(record.id, bucket.name, it) }
            if (deletedRoots.isNotEmpty()) onVaultRootsDeleted(deletedRoots)
            null
        }

    override suspend fun rename(bucket: BucketRef, key: String, newName: String): RenameResult {
        val clean = newName.trim()
        if (clean.isEmpty() || clean.contains('/') || clean == "." || clean == "..") {
            throw appError(ErrorKind.Unknown, "名称不可用", "名称不能为空，也不能包含「/」。请换一个名称。")
        }
        val newKey = parentPrefixOf(key) + clean + if (key.endsWith("/")) "/" else ""
        if (newKey == key) return RenameResult(key)
        return mapErrors(ErrorContext(bucket.name, newKey, "oss:PutObject")) {
            val accountId = current().first.id
            if (key.endsWith("/")) requireNoVaultRoots(accountId, bucket, listOf(key), "重命名")
            val r = resolve(accountId, bucket, key)
            val paths = r.paths
            // Even a small rename may lose delete permission after copying. Keep a durable receipt.
            val id = if (r.vault != null && paths != null) {
                // An encrypted item gets its new name encrypted; a plain one (from another tool) stays plain.
                val target = paths.objectKey(newKey, rawLast = !r.encrypted)
                if (!r.encrypted) paths.raw.add(target)
                background().enqueueCopy(
                    accountId, bucket, listOf(CopySpec(r.objectKey, target)),
                    deleteSource = true, rename = true, vaultId = r.vault.id, plainSpecs = listOf(CopySpec(key, newKey)),
                )
            } else {
                background().enqueueCopy(accountId, bucket, listOf(CopySpec(key, newKey)), deleteSource = true, rename = true)
            }
            RenameResult(newKey, id)
        }
    }

    override suspend fun move(bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>, target: Location): String? =
        transfer(bucket, keys, folderPrefixes, target, deleteSource = true)

    /** Keys ending in "/" are folders and are copied recursively (the contract has no separate folder list). */
    override suspend fun copy(bucket: BucketRef, keys: List<String>, target: Location): String? =
        transfer(bucket, keys.filterNot { it.endsWith("/") }, keys.filter { it.endsWith("/") }, target, deleteSource = false)

    private suspend fun transfer(
        bucket: BucketRef, keys: List<String>, folderPrefixes: List<String>, target: Location, deleteSource: Boolean,
    ): String? {
        if (target.bucket.name != bucket.name) {
            throw appError(ErrorKind.Unknown, "暂不支持跨 Bucket 操作", "目前只能在同一个 Bucket 内移动或复制。请选择「${bucket.name}」里的文件夹。")
        }
        folderPrefixes.firstOrNull { target.prefix.startsWith(it) }?.let {
            throw appError(ErrorKind.Unknown, "不能放到自己里面", "不能把文件夹「${nameOf(it)}」移动或复制到它自己或它的子文件夹里。请选择其他位置。")
        }
        val plainSpecs = keys.map { CopySpec(it, target.prefix + nameOf(it)) } +
            folderPrefixes.map { CopySpec(it, target.prefix + nameOf(it) + "/") }
        val effectivePlain = plainSpecs.filter { it.sourceKey != it.targetKey }
        if (effectivePlain.isEmpty()) return null
        val action = if (deleteSource) "oss:DeleteObject" else "oss:PutObject"
        return mapErrors(ErrorContext(bucket.name, target.prefix, action)) {
            val (record, gw) = current()
            // Server-side copies keep bytes as they are: crossing a vault boundary would leave ciphertext outside a
            // vault (or plaintext inside one).
            val targetVault = requireSameVault(vaults, record.id, bucket, keys + folderPrefixes, target)
            if (deleteSource) requireNoVaultRoots(record.id, bucket, folderPrefixes, "移动")
            val paths = targetVault?.let { vaults.requirePaths(it) }
            val effective = if (paths == null) effectivePlain else {
                // Encrypted names don't depend on their folder, so each item keeps its object name (encrypted or plain).
                val targetPrefix = paths.objectKey(target.prefix)
                effectivePlain.map { spec ->
                    val source = paths.objectKey(spec.sourceKey)
                    val moved = targetPrefix + nameOf(source) + if (source.endsWith("/")) "/" else ""
                    if (!paths.isEncrypted(spec.sourceKey)) paths.raw.add(moved)
                    CopySpec(source, moved)
                }
            }
            val sourceFiles = effective.map { it.sourceKey }.filterNot { it.endsWith("/") }
            val needsBackground = deleteSource || folderPrefixes.isNotEmpty() || effective.size > 20 ||
                sizesOf(gw, bucket, sourceFiles).values.any { it >= GB }
            if (needsBackground) {
                return@mapErrors background().enqueueCopy(
                    record.id, bucket, effective, deleteSource,
                    vaultId = targetVault?.id, plainSpecs = if (targetVault != null) effectivePlain else null,
                )
            }
            for (spec in effective) gw.copyObject(bucket, spec.sourceKey, spec.targetKey, forbidOverwrite = true)
            effectivePlain.forEach {
                pageCache.invalidate(record.id, bucket.name, it.sourceKey)
                pageCache.invalidate(record.id, bucket.name, it.targetKey)
            }
            null
        }
    }

    /** Moving or renaming a vault folder would orphan this device's record of it (and its remembered keys). */
    private fun requireNoVaultRoots(accountId: String, bucket: BucketRef, prefixes: List<String>, verb: String) {
        val root = prefixes.firstNotNullOfOrNull { vaults.rootsWithin(accountId, bucket, it).firstOrNull() } ?: return
        throw AppException(
            VaultErrors.notSupported(
                "暂不支持${verb}保险箱文件夹",
                "「${root.root.displayName}」是加密保险箱，${verb}后本机会认不出它。可以${verb}保险箱里面的文件和文件夹。",
            ),
        )
    }

    // ---------- URLs ----------

    override fun thumbnailUrl(file: FileItem.File, sizePx: Int): String? {
        if (!settings.settings.value.showThumbnails) return null
        if (file.kind != FileKind.Image || file.storageClass.isArchive()) return null
        return try {
            val accountId = accounts.session.value?.accountId ?: return null
            val vault = vaults.forItem(accountId, file.bucket, file.key)
            var objectKey = file.key
            if (vault != null) {
                val paths = vaults.paths(vault) ?: return null
                if (file.encrypted) {
                    // OSS image processing only sees ciphertext: decode on the device, served over loopback.
                    val served = ServedObject(
                        accountId, file.bucket, paths.objectKey(file.key, rawLast = false), vault.id, file.name, file.eTag,
                    )
                    return server.thumbnailUrlFor(served, sizePx.coerceIn(16, 2048))
                }
                objectKey = paths.objectKey(file.key, rawLast = true)
            } else if (file.encrypted) {
                return null
            }
            val (_, gw) = accounts.pool.currentOrNull() ?: return null
            gw.presignGet(file.bucket, objectKey, 86_400, thumbnailProcess(sizePx.coerceIn(16, 4096)))
        } catch (t: Throwable) {
            null
        }
    }

    override fun thumbnailCacheKey(file: FileItem.File, sizePx: Int): String {
        val base = "${file.bucket.name}/${file.key}@${file.eTag.orEmpty()}#$sizePx"
        return if (file.encrypted) "vault:$base" else base
    }

    override fun previewUrl(bucket: BucketRef, key: String, process: String?): String = try {
        val (record, gw) = current()
        val r = resolve(record.id, bucket, key)
        val paths = r.paths
        if (r.vault != null && paths != null && r.encrypted) {
            // [process] (OSS image processing) cannot apply to ciphertext; the original is served decrypted. If the
            // encrypted object turns out not to exist, the server falls back to a plain object of the same name.
            val fallback = paths.objectKey(key, rawLast = true)
            server.urlFor(ServedObject(record.id, bucket, r.objectKey, r.vault.id, nameOf(key), rawKey = fallback))
        } else {
            gw.presignGet(bucket, r.objectKey, 3_600, process)
        }
    } catch (t: Throwable) {
        throw if (t is AppException) t
        else AppException(ErrorMapper.map(t, ErrorContext(bucket.name, key, "oss:GetObject")), t)
    }

    override suspend fun effectiveAcl(bucket: BucketRef, key: String): Acl? =
        mapErrors(ErrorContext(bucket.name, key, "oss:GetObjectAcl")) {
            val (record, gw) = current()
            gw.effectiveObjectAcl(bucket, objectKeyOf(record.id, bucket, key))
        }

    override suspend fun shareLink(bucket: BucketRef, key: String, request: ShareRequest): ShareLink =
        mapErrors(ErrorContext(bucket.name, key, "oss:GetObject")) {
            val (record, gw) = current()
            // Plain files inside a vault (from other tools) can be shared like any other file.
            val objectKey = if (vaults.forItem(record.id, bucket, key) != null) {
                val (r, _) = resolveFile(gw, record.id, bucket, key)
                if (r.encrypted) throw AppException(VaultErrors.noShareLink())
                r.objectKey
            } else key
            val max = maxShareExpirySeconds()
            val domain = request.customDomain?.trim()?.takeIf { it.isNotEmpty() }
            val name = nameOf(key)
            if (request.expirySeconds == null) {
                val acl = gw.effectiveObjectAcl(bucket, objectKey)
                if (!acl.isPublic()) {
                    throw appError(
                        ErrorKind.AccessDenied, "无法生成公开地址",
                        if (acl == Acl.Private) "文件的访问权限为私有，请使用限时链接。"
                        else "无法确认文件允许公开读取，请使用限时链接或重新检查权限。",
                    )
                }
                val url = gw.publicUrl(bucket, objectKey, domain)
                ShareLink(url, LinkFormatter.format(url, name, request.format), null, max)
            } else {
                if (max <= 0) {
                    throw appError(
                        ErrorKind.CredentialsExpired, "临时凭证已过期",
                        "STS 临时凭证已失效，无法生成链接。请到「账号管理」里粘贴新的 AccessKey ID、Secret 和 Security Token。",
                    )
                }
                val seconds = SharePolicy.cap(request.expirySeconds, max)
                val url = gw.presignGet(bucket, objectKey, seconds, null, domain)
                ShareLink(url, LinkFormatter.format(url, name, request.format), System.currentTimeMillis() + seconds * 1000, max)
            }
        }

    override fun maxShareExpirySeconds(): Long =
        SharePolicy.maxExpirySeconds(accounts.stsRemainingMillis(accounts.session.value?.record))

    override suspend fun readText(bucket: BucketRef, key: String, maxBytes: Long): String =
        mapErrors(ErrorContext(bucket.name, key, "oss:GetObject")) {
            val (record, gw) = current()
            if (vaults.forItem(record.id, bucket, key) == null) return@mapErrors decodeUtf8Prefix(gw.readBytes(bucket, key, maxBytes))
            val (r, _) = resolveFile(gw, record.id, bucket, key)
            val vault = r.vault
            if (!r.encrypted || vault == null) return@mapErrors decodeUtf8Prefix(gw.readBytes(bucket, r.objectKey, maxBytes))
            val served = ServedObject(record.id, bucket, r.objectKey, vault.id, nameOf(key))
            // Only the blocks covering the first maxBytes are fetched and decrypted.
            val bytes = withContext(Dispatchers.IO) {
                val stat = plain.stat(served)
                val end = minOf(maxBytes, stat.size) - 1
                if (end < 0) ByteArray(0) else plain.open(served, stat, 0, end).use { it.readBytes() }
            }
            decodeUtf8Prefix(bytes)
        }

    // ---------- helpers ----------

    /** Sizes of [keys], read by listing their parent folders (one request per 1000 entries, not per key). */
    private suspend fun sizesOf(gw: OssGateway, bucket: BucketRef, keys: List<String>): Map<String, Long> {
        val out = HashMap<String, Long>()
        val wanted = keys.filterNot { it.endsWith("/") }
        for ((parent, group) in wanted.groupBy { parentPrefixOf(it) }) {
            if (group.size <= 3) {
                for (k in group) {
                    try {
                        out[k] = gw.headObject(bucket, k).size
                    } catch (e: OssException) {
                        if (e.kind != OssErrorKind.NoSuchKey) throw e
                    }
                }
                continue
            }
            val remaining = group.toHashSet()
            var token: String? = null
            do {
                val page = gw.listObjects(bucket, parent, "/", token, 1000)
                for (e in page.objects) if (remaining.remove(e.key)) out[e.key] = e.size
                token = page.nextContinuationToken
            } while (token != null && remaining.isNotEmpty())
        }
        return out
    }

    private suspend fun forEachObject(gw: OssGateway, bucket: BucketRef, prefix: String, action: (ObjectEntry) -> Unit) {
        forEachObjectWhile(gw, bucket, prefix) { action(it); true }
    }

    /** Lists everything under [prefix] recursively; returns false if [action] asked to stop early. */
    private suspend fun forEachObjectWhile(gw: OssGateway, bucket: BucketRef, prefix: String, action: (ObjectEntry) -> Boolean): Boolean {
        var token: String? = null
        do {
            val page = gw.listObjects(bucket, prefix, null, token, 1000)
            for (e in page.objects) if (!action(e)) return false
            token = page.nextContinuationToken
        } while (token != null)
        return true
    }

    private fun ObjectEntry.toFile(bucket: BucketRef): FileItem.File {
        val name = nameOf(key)
        return FileItem.File(name, bucket, key, size, lastModifiedMillis, eTag, storageClass, FileKinds.of(name))
    }

    companion object {
        /** UTF-8 decode that drops a multi-byte character cut off at the end of a ranged read. */
        fun decodeUtf8Prefix(bytes: ByteArray): String {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            var end = bytes.size
            // Back off over an incomplete trailing sequence (at most 3 bytes).
            var i = end - 1
            var cont = 0
            while (i >= 0 && cont < 3 && (bytes[i].toInt() and 0xC0) == 0x80) { i--; cont++ }
            if (i >= 0) {
                val lead = bytes[i].toInt() and 0xFF
                val need = when {
                    lead >= 0xF0 -> 3
                    lead >= 0xE0 -> 2
                    lead >= 0xC0 -> 1
                    else -> 0
                }
                if (need > cont) end = i
            }
            return decoder.decode(ByteBuffer.wrap(bytes, 0, end)).toString()
        }
    }
}
