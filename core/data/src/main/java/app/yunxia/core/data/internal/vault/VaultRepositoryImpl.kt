package app.yunxia.core.data.internal.vault

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.yunxia.core.crypto.ContentCipher
import app.yunxia.core.crypto.CryptoException
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.PasswordStrength
import app.yunxia.core.crypto.Passwords
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.data.UiError
import app.yunxia.core.data.Vault
import app.yunxia.core.data.VaultOptions
import app.yunxia.core.data.VaultRepository
import app.yunxia.core.data.internal.account.AccountRepositoryImpl
import app.yunxia.core.data.internal.error.ErrorContext
import app.yunxia.core.data.internal.error.VaultErrors
import app.yunxia.core.data.internal.error.appError
import app.yunxia.core.data.internal.error.mapErrors
import app.yunxia.core.data.internal.objects.PageCache
import app.yunxia.core.data.internal.settings.SettingsRepositoryImpl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.OssGateway
import app.yunxia.core.oss.UploadRequest
import app.yunxia.core.oss.UploadSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * [VaultRepository] over [VaultManager]. Network work goes through the current account's gateway (or the
 * vault's own account for unlock), key derivation runs on [Dispatchers.Default].
 */
internal class VaultRepositoryImpl(
    private val accounts: AccountRepositoryImpl,
    private val settings: SettingsRepositoryImpl,
    val manager: VaultManager,
    private val discovery: VaultDiscovery,
    private val pageCache: PageCache,
    val server: DecryptServer,
    val thumbnails: VaultThumbnails,
    private val reader: PlainRangeReader,
    /** App-private scratch directory for uploading the small marker object. */
    private val scratch: File,
    private val scope: CoroutineScope,
) : VaultRepository {

    private val registry get() = manager.registry
    private val events = MutableSharedFlow<String>(extraBufferCapacity = 64)
    private val autoLocker = AutoLocker(
        scope, { settings.settings.value.vaultAutoLockMinutes }, { android.os.SystemClock.elapsedRealtime() }, ::lockAll,
    )

    override val lockEvents: SharedFlow<String> = events.asSharedFlow()

    override val vaults: StateFlow<List<Vault>> = combine(
        accounts.session.map { it?.accountId }, registry.records, manager.session.unlocked,
    ) { accountId, records, unlocked -> models(accountId, records, unlocked) }
        .stateIn(scope, SharingStarted.Eagerly, models(currentId(), registry.records.value, manager.session.unlocked.value))

    private fun models(accountId: String?, records: List<VaultRecord>, unlocked: Set<String>) =
        records.filter { it.accountId == accountId }.sortedBy { it.root.ossPath }.map { it.toModel(it.id in unlocked) }

    private fun currentId(): String? = accounts.session.value?.accountId

    /** Wires auto-lock to the process lifecycle and wipes thumbnails left by the previous process. */
    fun start() {
        if (settings.settings.value.vaultClearThumbnailsOnLock) scope.launch(Dispatchers.IO) { thumbnails.clearAll() }
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = autoLocker.onForeground()
            override fun onStop(owner: LifecycleOwner) = autoLocker.onBackground()
        }
        val register = { ProcessLifecycleOwner.get().lifecycle.addObserver(observer) }
        if (Looper.myLooper() == Looper.getMainLooper()) register() else Handler(Looper.getMainLooper()).post { register() }
    }

    override fun vaultOf(location: Location): Vault? {
        val accountId = currentId() ?: return null
        return manager.forLocation(accountId, location)?.let { it.toModel(manager.isUnlocked(it)) }
    }

    override fun vaultOf(bucket: BucketRef, key: String): Vault? {
        val accountId = currentId() ?: return null
        return manager.forLocation(accountId, bucket, key)?.let { it.toModel(manager.isUnlocked(it)) }
    }

    // ---------- create / open ----------

    override suspend fun create(root: Location, password: String, options: VaultOptions): Vault {
        val location = normalizeRoot(root)
        if (passwordStrength(password) == PasswordStrength.Weak) {
            throw AppException(VaultErrors.notSupported("密码太弱", "这个密码很容易被猜到或离线暴力破解。请使用生成的密码，或至少 12 位、不含常见规律的密码。"))
        }
        return mapErrors(ErrorContext(location.bucket.name, location.prefix, "oss:PutObject")) {
            val (record, gw) = accounts.pool.current()
            requireFreeRoot(manager, record.id, location)
            requireEmptyFolder(gw, location)
            val salt = Passwords.generateSalt()
            val keys = derive(password, salt)
            val vault = try {
                val marker = VaultMarker.create(keys, options.nameEncryption, options.encryptDirectoryNames, salt)
                writeMarker(gw, location, marker, overwriteOk = false)
                val fresh = newVaultRecord(
                    record.id, location, options.nameEncryption, options.encryptDirectoryNames, salt, remembered = false,
                )
                discovery.forgetMisses()
                finishOpen(fresh, keys, options.remember)
            } catch (t: Throwable) {
                keys.destroy()
                throw t
            }
            // The folder may have been listed before it became a vault.
            pageCache.invalidate(record.id, location.bucket.name, location.prefix)
            pageCache.purge(record.id, location.bucket.name, location.prefix)
            vault
        }
    }

    override suspend fun openExisting(root: Location, password: String, salt: String, options: VaultOptions): Vault {
        val location = normalizeRoot(root)
        if (password.isEmpty()) throw AppException(VaultErrors.wrongPasswordOrSalt())
        return mapErrors(ErrorContext(location.bucket.name, location.prefix, "oss:GetObject")) {
            val (record, gw) = accounts.pool.current()
            requireFreeRoot(manager, record.id, location, allowSameRoot = true)
            val found = readMarkerState(gw, location)
            // A marker without a check (not written by 云匣) or one that can't be read proves nothing: the settings
            // entered now decide, and a complete marker replaces it.
            val existing = found.marker?.takeIf { it.check != null }
            if (existing != null && existing.salt != salt) throw AppException(VaultErrors.wrongPasswordOrSalt())
            val nameEncryption = existing?.nameEncryption ?: options.nameEncryption
            val encryptDirs = existing?.encryptDirectoryNames ?: options.encryptDirectoryNames
            val keys = derive(password, salt)
            val vault = try {
                val ok = existing?.verify(keys) ?: verifyByContent(record.id, gw, location, nameEncryption, encryptDirs, keys)
                if (ok == false) throw AppException(VaultErrors.wrongPasswordOrSalt())
                if (existing == null) {
                    // Write the marker so the next device recognises the folder by itself.
                    writeMarker(gw, location, VaultMarker.create(keys, nameEncryption, encryptDirs, salt), overwriteOk = found.present)
                }
                val fresh = newVaultRecord(record.id, location, nameEncryption, encryptDirs, salt, remembered = false)
                manager.session.lock(fresh.id)
                discovery.forgetMisses()
                finishOpen(fresh, keys, options.remember)
            } catch (t: Throwable) {
                keys.destroy()
                throw t
            }
            pageCache.invalidate(record.id, location.bucket.name, location.prefix)
            pageCache.purge(record.id, location.bucket.name, location.prefix)
            vault
        }
    }

    /** Registers [vault], stores the keys when asked, and leaves it unlocked with [keys] (ownership moves on). */
    private fun finishOpen(vault: VaultRecord, keys: VaultKeys, remember: Boolean): Vault {
        val stored = remember && manager.keyStore.store(vault.id, keys)
        if (!stored) manager.keyStore.delete(vault.id)
        val saved = vault.copy(remembered = stored)
        registry.put(saved)
        manager.session.unlock(saved, keys)
        warmUpServer()
        return saved.toModel(unlocked = true)
    }

    // ---------- unlock / lock ----------

    override suspend fun unlock(vaultId: String, password: String, remember: Boolean): Vault {
        val known = registry.get(vaultId) ?: throw notKnown()
        if (password.isEmpty()) throw AppException(VaultErrors.wrongPassword())
        return mapErrors(ErrorContext(known.bucket.name, known.rootPrefix, "oss:GetObject")) {
            accounts.pool.acquire(known.accountId).use { lease ->
                val gw = lease.gateway
                val marker = readMarker(gw, known.root)
                // 云匣 always writes a check. Without one nothing vouches for the name settings (anyone with write access
                // can edit the plaintext marker), so the user re-enters them through "open as encrypted folder".
                if (marker != null && marker.check == null) throw AppException(VaultErrors.incompleteMarker())
                // A marker with other settings means the folder was set up again (e.g. on another phone) — or that
                // someone edited it. Its settings are adopted only once its check proves them with this password;
                // nothing changes on this device (the remembered keys stay) before that.
                val changed = marker != null && !known.sameSettings(marker)
                val settings = if (marker != null && changed) {
                    newVaultRecord(known.accountId, known.root, marker.nameEncryption, marker.encryptDirectoryNames, marker.salt, remembered = false)
                } else known
                val keys = derive(password, settings.salt)
                try {
                    val ok = marker?.verify(keys)
                        ?: verifyByContent(settings.accountId, gw, settings.root, settings.nameEncryption, settings.encryptDirectoryNames, keys)
                    if (ok == false) throw AppException(VaultErrors.wrongPassword())
                    val record = if (marker != null && changed) {
                        manager.discovered(known.accountId, known.root, marker, verified = true)
                    } else known
                    finishOpen(registry.get(record.id) ?: record, keys, remember)
                } catch (t: Throwable) {
                    keys.destroy()
                    throw t
                }
            }
        }
    }

    override suspend fun unlockRemembered(vaultId: String): Vault {
        val record = registry.get(vaultId) ?: throw notKnown()
        val keys = withContext(Dispatchers.IO) { if (record.remembered) manager.keyStore.load(vaultId) else null }
        if (keys == null) {
            registry.update(vaultId) { it.copy(remembered = false) }
            throw AppException(
                UiError(
                    kind = ErrorKind.VaultLocked,
                    title = "需要输入保险箱密码",
                    message = "本机保存的密钥已失效（例如修改过锁屏密码或指纹），请输入保险箱密码解锁。",
                ),
            )
        }
        manager.session.unlock(record, keys)
        warmUpServer()
        return record.toModel(unlocked = true)
    }

    override fun lock(vaultId: String) {
        val record = registry.get(vaultId)
        val wasUnlocked = manager.session.lock(vaultId)
        if (record != null) afterLock(record)
        if (wasUnlocked) events.tryEmit(vaultId)
    }

    override fun lockAll() {
        for (id in manager.session.unlockedIds()) lock(id)
    }

    /** Everything decrypted that a lock must take away, besides the keys. */
    private fun afterLock(record: VaultRecord) {
        server.invalidateVault(record.id)
        pageCache.purge(record.accountId, record.bucket.name, record.rootPrefix)
        if (settings.settings.value.vaultClearThumbnailsOnLock) scope.launch(Dispatchers.IO) { thumbnails.clear(record.id) }
    }

    override suspend fun forget(vaultId: String) {
        val record = registry.get(vaultId) ?: return
        manager.session.lock(vaultId)
        afterLock(record)
        withContext(Dispatchers.IO) {
            manager.keyStore.delete(vaultId)
            thumbnails.clear(vaultId)
        }
        registry.remove(vaultId)
        events.tryEmit(vaultId)
    }

    /** The account is gone: so are its vaults on this device. */
    fun forgetAccount(accountId: String) {
        for (record in registry.ofAccount(accountId)) {
            val wasUnlocked = manager.session.lock(record.id)
            server.invalidateVault(record.id)
            manager.keyStore.delete(record.id)
            thumbnails.clear(record.id)
            if (wasUnlocked) events.tryEmit(record.id)
        }
        registry.removeAccount(accountId)
    }

    // ---------- recovery ----------

    override suspend fun recoveryText(vaultId: String, password: String): String {
        val record = registry.get(vaultId) ?: throw notKnown()
        if (password.isEmpty()) throw AppException(VaultErrors.wrongPassword())
        mapErrors(ErrorContext(record.bucket.name, record.rootPrefix, "oss:GetObject")) {
            accounts.pool.acquire(record.accountId).use { lease ->
                val keys = derive(password, record.salt)
                try {
                    val ok = readMarker(lease.gateway, record.root)?.takeIf { record.sameSettings(it) }?.verify(keys)
                        ?: verifyByContent(record.accountId, lease.gateway, record.root, record.nameEncryption, record.encryptDirectoryNames, keys)
                    if (ok == false) throw AppException(VaultErrors.wrongPassword())
                } finally {
                    keys.destroy()
                }
            }
        }
        return recoveryCard(record, password)
    }

    override fun generatePassword(): String = Passwords.generate()

    override fun passwordStrength(password: String): PasswordStrength = Passwords.strength(password)

    // ---------- helpers ----------

    private fun warmUpServer() {
        // Binding the loopback socket is quick, but keep it off the main thread anyway.
        scope.launch(Dispatchers.IO) { runCatching { server.port } }
    }

    private suspend fun derive(password: String, salt: String): VaultKeys =
        withContext(Dispatchers.Default) { VaultKeys.derive(password, salt) }

    private suspend fun readMarker(gw: OssGateway, root: Location): VaultMarker? = readMarkerState(gw, root).marker

    /** [marker]: the usable marker, if any; [present]: an object exists at the marker key (usable or not). */
    private class MarkerState(val marker: VaultMarker?, val present: Boolean)

    private suspend fun readMarkerState(gw: OssGateway, root: Location): MarkerState {
        val bytes = try {
            gw.readBytes(root.bucket, root.prefix + MARKER_NAME, MARKER_MAX_BYTES)
        } catch (e: OssException) {
            if (e.kind == OssErrorKind.NoSuchKey) return MarkerState(null, present = false)
            throw e
        }
        return try {
            MarkerState(VaultMarker.decode(bytes), present = true)
        } catch (e: VaultMarker.Invalid) {
            if (e.newerVersion) throw AppException(VaultDiscovery.newerVersion())
            MarkerState(null, present = true)
        }
    }

    private suspend fun writeMarker(gw: OssGateway, root: Location, marker: VaultMarker, overwriteOk: Boolean) {
        val dir = File(scratch, UUID.randomUUID().toString())
        try {
            val file = File(dir, MARKER_NAME)
            withContext(Dispatchers.IO) {
                dir.mkdirs()
                file.writeBytes(marker.encode())
            }
            gw.upload(
                UploadRequest(
                    bucket = root.bucket, key = root.prefix + MARKER_NAME, source = UploadSource.LocalFile(file),
                    contentType = "application/json", forbidOverwrite = !overwriteOk, checkpointDir = File(dir, "cp"),
                ),
            ) { _, _ -> }
        } catch (e: OssException) {
            if (e.kind == OssErrorKind.ObjectAlreadyExists) {
                throw appError(ErrorKind.AlreadyExists, "这里已经是保险箱", "这个文件夹刚被设为保险箱（可能在另一台设备上）。请刷新后直接解锁。")
            }
            throw e
        } finally {
            withContext(Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    /** True / false when the files under [root] prove or disprove [keys]; null when there is nothing to check. */
    private suspend fun verifyByContent(
        accountId: String, gw: OssGateway, root: Location, nameEncryption: NameEncryption, encryptDirs: Boolean,
        keys: VaultKeys,
    ): Boolean? {
        val names = VaultManager.cipherNames(
            newVaultRecord("", root, nameEncryption, encryptDirs, "", remembered = false), keys,
        )
        val page = gw.listObjects(root.bucket, root.prefix, null, null, 200)
        return withContext(Dispatchers.IO) {
            verifyVaultContent(VaultPaths(root.prefix, names), nameEncryption, page.objects.map { it.key to it.size }) { key, size ->
                val obj = CipherObject(accountId, root.bucket, key)
                val stat = reader.stat(obj, size)
                reader.open(keys, obj, stat, 0, minOf(stat.size, ContentCipher.BLOCK_DATA_SIZE.toLong()) - 1).use { it.readBytes() }
            }
        }
    }

    private fun notKnown() = appError(ErrorKind.NotFound, "保险箱不在本机列表中", "请回到这个文件夹重新打开保险箱。")

}

// ---------- pure checks (unit-tested) ----------

/** A vault root is a non-empty prefix ending with "/". */
internal fun normalizeRoot(root: Location): Location {
    val prefix = root.prefix.trimStart('/')
    if (prefix.isBlank()) {
        throw AppException(VaultErrors.notSupported("不能把整个 Bucket 设为保险箱", "请在 Bucket 里选择或新建一个文件夹作为保险箱。"))
    }
    return Location(root.bucket, if (prefix.endsWith("/")) prefix else "$prefix/")
}

/** Vaults never nest: [root] may be neither inside a known vault nor contain one. */
internal fun requireFreeRoot(manager: VaultManager, accountId: String, root: Location, allowSameRoot: Boolean = false) {
    val owner = manager.forLocation(accountId, root)
    if (owner != null && !(allowSameRoot && owner.rootPrefix == root.prefix)) {
        throw AppException(
            VaultErrors.notSupported(
                if (owner.rootPrefix == root.prefix) "这里已经是保险箱" else "不能在保险箱里再建保险箱",
                if (owner.rootPrefix == root.prefix) "这个文件夹已经是保险箱，直接解锁即可。"
                else "「${owner.root.displayName}」已经是保险箱，里面的内容都会加密。请选择保险箱以外的位置。",
            ),
        )
    }
    val inner = manager.rootsWithin(accountId, root.bucket, root.prefix).firstOrNull { it.rootPrefix != root.prefix }
    if (inner != null) {
        throw AppException(
            VaultErrors.notSupported("里面已经有保险箱", "这个文件夹里的「${inner.root.displayName}」已经是保险箱。保险箱不能嵌套，请选择其他位置。"),
        )
    }
}

/** A new vault starts empty: only the folder's own marker object ("root/") may exist. */
internal suspend fun requireEmptyFolder(gw: OssGateway, root: Location) {
    val page = gw.listObjects(root.bucket, root.prefix, null, null, 2)
    if (page.objects.any { it.key != root.prefix }) {
        throw appError(
            ErrorKind.AlreadyExists, "文件夹不是空的",
            "只能把空文件夹设为保险箱。加密已有文件的功能将在后续版本提供；现在可以新建一个空文件夹，再把文件上传进去。",
        )
    }
}

/**
 * Decides whether the objects ([key] to [size]) under a vault root belong to keys behind [paths]: names must
 * decrypt (standard name encryption) and the first block of the smallest non-empty file must authenticate
 * ([readFirstBlock] throws [CryptoException] otherwise). Null when there is nothing to check (empty folder).
 */
internal fun verifyVaultContent(
    paths: VaultPaths,
    nameEncryption: NameEncryption,
    objects: List<Pair<String, Long>>,
    readFirstBlock: (key: String, size: Long) -> Unit,
): Boolean? {
    val candidates = objects.filter { (key, _) -> key != paths.rootPrefix && !paths.isBookkeeping(key) }
    if (candidates.isEmpty()) return null
    val valid = candidates.filter { (_, size) -> ContentCipher.decryptedSize(size) != null }
    if (valid.isEmpty()) return false
    // Off mode names prove nothing about keys, but a vault where no name fits the mode at all is not this vault
    // (e.g. a marker edited to claim "off" over standard-encrypted files).
    if (candidates.none { paths.plainKey(it.first) != null }) return false
    val sample = valid.filter { (_, size) -> size > ContentCipher.HEADER_SIZE + ContentCipher.BLOCK_OVERHEAD }
        .minByOrNull { it.second }
        ?: return if (nameEncryption == NameEncryption.Standard) true else null
    return try {
        readFirstBlock(sample.first, sample.second)
        true
    } catch (e: CryptoException) {
        false
    }
}

/** Plain text of the recovery card. Never contains obscured rclone values: rclone asks for both passwords itself. */
internal fun recoveryCard(record: VaultRecord, password: String): String {
    val bucket = record.bucket.name
    val region = record.bucket.region.ifBlank { "<地域>" }
    val endpoint = "oss-$region.aliyuncs.com"
    val remotePath = "$bucket/${record.rootPrefix.trimEnd('/')}"
    val names = if (record.nameEncryption == NameEncryption.Standard) "standard" else "off"
    val dirs = record.encryptDirectoryNames && record.nameEncryption == NameEncryption.Standard
    val salt = record.salt.ifEmpty { "（未设置，使用 rclone 默认值）" }
    return """
        |云匣加密保险箱 · 应急恢复卡
        |请妥善保管：任何拿到这张卡的人都能解密保险箱。忘记密码后，任何人（包括云匣）都无法恢复文件。
        |
        |位置：oss://${bucket}/${record.rootPrefix}
        |地域：$region（Endpoint：$endpoint）
        |密码（password）：$password
        |盐（password2）：$salt
        |文件名加密：$names
        |文件夹名加密：${if (dirs) "是（true）" else "否（false）"}
        |文件名编码：base32
        |加密格式：rclone crypt
        |
        |在电脑上用 rclone 解密：
        |1. 安装 rclone（https://rclone.org），运行 rclone config。
        |2. 新建远程「oss」：类型选 s3，provider 选 Alibaba，填入你的 AccessKey ID 和 Secret，endpoint 填 $endpoint。
        |3. 再新建远程「vault」：类型选 crypt，按提示填写：
        |   remote = oss:$remotePath
        |   filename_encryption = $names
        |   directory_name_encryption = $dirs
        |   被问到 password 时选择自己输入，填上面的「密码」；
        |   被问到 password2 时选择自己输入，填上面的「盐」。
        |4. 查看文件：rclone ls vault:
        |   下载解密：rclone copy vault: ./保险箱
        |
        |说明：rclone 会把保险箱里的 .yunxia-vault 记为一个无法解密的文件名并打印提示，这是云匣的标记文件，不影响使用。
    """.trimMargin()
}
