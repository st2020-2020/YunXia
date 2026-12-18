package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.NameCipher
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.AppException
import app.yunxia.core.data.Location
import app.yunxia.core.data.internal.error.VaultErrors
import app.yunxia.core.oss.BucketRef

/**
 * Shared vault state for the object repository, the transfer code and [VaultRepositoryImpl]: which vaults
 * exist (registry), which are unlocked (session) and which have remembered keys (key store).
 */
internal class VaultManager(
    val registry: VaultRegistry,
    val keyStore: VaultKeyStore,
    val session: VaultSession = VaultSession(::cipherNames),
) {
    /** Vault whose content [prefix] lists: the root itself or anything below it. */
    fun forLocation(accountId: String, bucket: BucketRef, prefix: String): VaultRecord? =
        registry.find(accountId, bucket, prefix, includeRoot = true)

    fun forLocation(accountId: String, location: Location) = forLocation(accountId, location.bucket, location.prefix)

    /** Vault containing an item (file key or folder prefix) strictly below its root. The root folder is outside. */
    fun forItem(accountId: String, bucket: BucketRef, keyOrPrefix: String): VaultRecord? =
        registry.find(accountId, bucket, keyOrPrefix, includeRoot = false)

    /** The vault rooted exactly at [prefix], if any. */
    fun rootAt(accountId: String, bucket: BucketRef, prefix: String): VaultRecord? =
        registry.ofAccount(accountId).firstOrNull { it.sameBucket(bucket) && it.rootPrefix == prefix }

    /** Vault roots at or below the folder [prefix] (moving such a folder would orphan the registry entry). */
    fun rootsWithin(accountId: String, bucket: BucketRef, prefix: String): List<VaultRecord> =
        registry.ofAccount(accountId).filter { it.sameBucket(bucket) && it.rootPrefix.startsWith(prefix) }

    fun isUnlocked(record: VaultRecord) = session.isUnlocked(record.id)

    /** The vault a served object belongs to. */
    internal fun forLocationOf(obj: ServedObject): VaultRecord? = registry.get(obj.vaultId)

    /** Path mapping of an unlocked vault; null while locked. */
    fun paths(record: VaultRecord): VaultPaths? = session.paths(record)

    /** Path mapping of an unlocked vault; throws [AppException] VaultLocked otherwise. */
    fun requirePaths(record: VaultRecord): VaultPaths = paths(record) ?: throw AppException(VaultErrors.locked())

    /**
     * Keys for background work, owned (and destroyed) by the caller: a copy of the unlocked session's keys, or the
     * remembered keys while locked. Null when neither is available.
     */
    fun transferKeys(record: VaultRecord): VaultKeys? =
        session.copyKeys(record.id) ?: if (record.remembered) keyStore.load(record.id) else null

    /**
     * Registers the vault whose marker was found at [root]. A known vault keeps its record (and remembered keys)
     * unless [verified]: only a marker whose check was just proven with the password may replace it (salt or name
     * settings changed, i.e. set up again elsewhere); the vault then starts over as not remembered. The marker is
     * plaintext anyone with write access can edit, so an unverified one never wipes anything.
     */
    @Synchronized
    fun discovered(accountId: String, root: Location, marker: VaultMarker, verified: Boolean = false): VaultRecord {
        val fresh = newVaultRecord(
            accountId, root, marker.nameEncryption, marker.encryptDirectoryNames, marker.salt, remembered = false,
        )
        val known = registry.get(fresh.id)
        if (known != null && (!verified || known.sameSettings(marker))) return known
        if (known != null) {
            session.lock(known.id)
            keyStore.delete(known.id)
        }
        registry.put(fresh)
        return fresh
    }

    companion object {
        fun cipherNames(record: VaultRecord, keys: VaultKeys): VaultNames =
            CipherNames(NameCipher(keys, record.nameEncryption, record.encryptDirectoryNames))
    }
}

/** True when [marker] describes this record's salt and name settings. */
internal fun VaultRecord.sameSettings(marker: VaultMarker): Boolean =
    salt == marker.salt && nameEncryption == marker.nameEncryption &&
        encryptDirectoryNames == (marker.encryptDirectoryNames && marker.nameEncryption == NameEncryption.Standard)
