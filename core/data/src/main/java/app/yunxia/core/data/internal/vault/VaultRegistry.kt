package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.data.Location
import app.yunxia.core.data.Vault
import app.yunxia.core.data.internal.store.AppJson
import app.yunxia.core.data.internal.store.BucketRefDto
import app.yunxia.core.data.internal.store.toDto
import app.yunxia.core.oss.BucketRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.security.MessageDigest

/** A vault known on this device. No secrets: the salt is rclone's password2 and also sits in the cloud marker. */
@Serializable
internal data class VaultRecord(
    val id: String,
    val accountId: String,
    val bucket: BucketRefDto,
    /** Plaintext root prefix, ending with "/". */
    val rootPrefix: String,
    val nameEncryption: NameEncryption = NameEncryption.Standard,
    val encryptDirectoryNames: Boolean = true,
    val salt: String,
    /** Wrapped keys are stored in [VaultKeyStore]. */
    val remembered: Boolean = false,
    val createdAtMillis: Long = 0,
) {
    val bucketRef: BucketRef get() = bucket.toModel()
    val root: Location get() = Location(bucketRef, rootPrefix)

    fun sameBucket(other: BucketRef) = bucket.name == other.name

    fun toModel(unlocked: Boolean) = Vault(
        id = id, accountId = accountId, root = root, nameEncryption = nameEncryption,
        encryptDirectoryNames = encryptDirectoryNames, remembered = remembered, unlocked = unlocked,
    )
}

/** Same account + bucket + region + root always gives the same id, so a rediscovered vault keeps its keys. */
internal fun vaultIdOf(accountId: String, bucket: BucketRef, rootPrefix: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$accountId\u0000${bucket.name}\u0000${bucket.region}\u0000$rootPrefix".encodeToByteArray())
    return "v" + digest.joinToString("") { "%02x".format(it) }.take(31)
}

internal fun newVaultRecord(
    accountId: String, root: Location, nameEncryption: NameEncryption, encryptDirectoryNames: Boolean, salt: String,
    remembered: Boolean, now: Long = System.currentTimeMillis(),
) = VaultRecord(
    id = vaultIdOf(accountId, root.bucket, root.prefix),
    accountId = accountId,
    bucket = root.bucket.toDto(),
    rootPrefix = root.prefix,
    nameEncryption = nameEncryption,
    encryptDirectoryNames = encryptDirectoryNames && nameEncryption == NameEncryption.Standard,
    salt = salt,
    remembered = remembered,
    createdAtMillis = now,
)

/**
 * Vaults known on this device, for all accounts, persisted as one small JSON file in app-private storage.
 * Writes are synchronous and atomic (temp file + rename); the file is tiny.
 */
internal class VaultRegistry(private val file: File) {
    private val state = MutableStateFlow(load())
    val records: StateFlow<List<VaultRecord>> = state.asStateFlow()

    fun get(id: String): VaultRecord? = state.value.firstOrNull { it.id == id }

    fun ofAccount(accountId: String): List<VaultRecord> = state.value.filter { it.accountId == accountId }

    /**
     * Vault of [accountId] whose content includes the plaintext [prefixOrKey]; with [includeRoot] the root
     * prefix itself counts as inside (listing the root lists vault content), otherwise only keys strictly
     * below the root (the root folder is an ordinary plaintext item of its parent).
     */
    fun find(accountId: String, bucket: BucketRef, prefixOrKey: String, includeRoot: Boolean): VaultRecord? =
        state.value.filter {
            it.accountId == accountId && it.sameBucket(bucket) && prefixOrKey.startsWith(it.rootPrefix) &&
                (includeRoot || prefixOrKey != it.rootPrefix)
        }.maxByOrNull { it.rootPrefix.length }

    /** Adds or replaces (by id). */
    @Synchronized
    fun put(record: VaultRecord) {
        save(state.value.filterNot { it.id == record.id } + record)
    }

    @Synchronized
    fun update(id: String, change: (VaultRecord) -> VaultRecord): VaultRecord? {
        val current = get(id) ?: return null
        val next = change(current)
        if (next != current) save(state.value.map { if (it.id == id) next else it })
        return next
    }

    @Synchronized
    fun remove(id: String): VaultRecord? {
        val current = get(id) ?: return null
        save(state.value.filterNot { it.id == id })
        return current
    }

    @Synchronized
    fun removeAccount(accountId: String): List<VaultRecord> {
        val gone = ofAccount(accountId)
        if (gone.isNotEmpty()) save(state.value.filterNot { it.accountId == accountId })
        return gone
    }

    private fun save(next: List<VaultRecord>) {
        state.value = next
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(AppJson.encodeToString(SERIALIZER, next))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    private fun load(): List<VaultRecord> = runCatching {
        if (file.exists()) AppJson.decodeFromString(SERIALIZER, file.readText()) else emptyList()
    }.getOrDefault(emptyList())

    private companion object {
        val SERIALIZER = ListSerializer(VaultRecord.serializer())
    }
}
