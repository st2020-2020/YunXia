package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.NameCipher

/** Plaintext marker object at the root of every vault (see [VaultMarker]). */
internal const val MARKER_NAME = ".yunxia-vault"

/**
 * Name encryption of one vault, one path segment at a time. Implemented by [CipherNames] over the
 * rclone-compatible [NameCipher]; tests substitute a reversible fake.
 */
internal interface VaultNames {
    fun encryptFile(name: String): String
    fun encryptDir(name: String): String
    /** Null when [encrypted] is not a valid file name of this vault. */
    fun decryptFile(encrypted: String): String?
    fun decryptDir(encrypted: String): String?
}

internal class CipherNames(private val cipher: NameCipher) : VaultNames {
    // Empty segments come from repeated slashes; OSS keeps them as part of the key, so do we.
    override fun encryptFile(name: String) = if (name.isEmpty()) name else cipher.encryptFileName(name)
    override fun encryptDir(name: String) = if (name.isEmpty()) name else cipher.encryptDirName(name)
    override fun decryptFile(encrypted: String) = if (encrypted.isEmpty()) encrypted else safe { cipher.decryptFileName(encrypted) }
    override fun decryptDir(encrypted: String) = if (encrypted.isEmpty()) encrypted else safe { cipher.decryptDirName(encrypted) }

    private inline fun safe(block: () -> String?): String? = try {
        block()
    } catch (e: Exception) {
        null
    }
}

/**
 * Object keys inside a vault that are NOT encrypted: files and folders put there by other tools (OSS console,
 * ossutil…), learned from listings. Folder entries end with "/". In memory only; forgotten when the vault locks.
 */
internal class RawIndex {
    private val keys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun add(objectKey: String) {
        keys.add(objectKey)
    }

    fun remove(objectKey: String) {
        keys.remove(objectKey)
    }

    operator fun contains(objectKey: String) = objectKey in keys

    fun clear() = keys.clear()
}

/**
 * Maps the keys the rest of the app sees to object keys and back. Everything above the data layer sees
 * `root + "相册/a.jpg"`; OSS stores `root + encrypt("相册") + "/" + encrypt("a.jpg")`. The root prefix itself keeps
 * its plaintext name. Name encryption is deterministic, so no listing is needed.
 *
 * Vaults may also hold plain objects written by other tools. A segment whose object key is in [raw] keeps its raw
 * name; every other segment is encrypted, so new files and folders are always encrypted and an encrypted name wins
 * when both exist. Because encrypted names don't depend on their folder, raw and encrypted segments mix freely.
 */
internal class VaultPaths(val rootPrefix: String, private val names: VaultNames, val raw: RawIndex = RawIndex()) {
    init {
        require(rootPrefix.endsWith("/")) { "vault root must end with /" }
    }

    val markerKey: String get() = rootPrefix + MARKER_NAME

    /** True for keys/prefixes that belong to this vault, the root itself included. */
    fun contains(plainKeyOrPrefix: String) = plainKeyOrPrefix.startsWith(rootPrefix)

    /**
     * Object key of a file key ("root/a/b.jpg") or folder prefix ("root/a/"); the root maps to itself.
     * [rawLast] forces the last segment to be raw (true) or encrypted (false); null lets [raw] decide.
     * Throws [IllegalArgumentException] for keys outside the vault.
     */
    fun objectKey(plain: String, rawLast: Boolean? = null): String {
        require(contains(plain)) { "key outside vault" }
        val relative = plain.substring(rootPrefix.length)
        if (relative.isEmpty()) return rootPrefix
        val folder = relative.endsWith("/")
        val segments = (if (folder) relative.dropLast(1) else relative).split('/')
        val out = StringBuilder(rootPrefix.length + relative.length * 2).append(rootPrefix)
        for ((i, segment) in segments.withIndex()) {
            val last = i == segments.lastIndex
            val dir = !last || folder
            val rawKey = out.toString() + segment + if (dir) "/" else ""
            val keepRaw = segment.isEmpty() || if (last && rawLast != null) rawLast else rawKey in raw
            out.append(if (keepRaw) segment else if (dir) names.encryptDir(segment) else names.encryptFile(segment))
            if (dir) out.append('/')
        }
        return out.toString()
    }

    /** True when the content behind [plain] is encrypted: its own (last) segment is not a known raw name. */
    fun isEncrypted(plain: String): Boolean = plain != rootPrefix && objectKey(plain) != objectKey(plain, rawLast = true)

    /** Encrypted object name of one file name, for building keys under an already resolved object prefix. */
    fun encryptedFileName(name: String) = names.encryptFile(name)

    /**
     * Inverse of [objectKey] for a key from a listing: segments that don't decrypt are kept raw and recorded in
     * [raw]. Returns the visible key and whether the last segment was encrypted.
     */
    fun plainKeyLearning(objectKey: String): Pair<String, Boolean>? {
        if (!objectKey.startsWith(rootPrefix)) return null
        val relative = objectKey.substring(rootPrefix.length)
        if (relative.isEmpty()) return rootPrefix to false
        val folder = relative.endsWith("/")
        val segments = (if (folder) relative.dropLast(1) else relative).split('/')
        val objectSoFar = StringBuilder(rootPrefix)
        val out = StringBuilder(rootPrefix)
        var lastEncrypted = false
        for ((i, segment) in segments.withIndex()) {
            val last = i == segments.lastIndex
            val dir = !last || folder
            val decrypted = if (segment.isEmpty()) null else if (dir) names.decryptDir(segment) else names.decryptFile(segment)
            objectSoFar.append(segment).append(if (dir) "/" else "")
            if (decrypted == null && segment.isNotEmpty()) raw.add(objectSoFar.toString())
            out.append(decrypted ?: segment)
            if (dir) out.append('/')
            lastEncrypted = decrypted != null
        }
        return out.toString() to lastEncrypted
    }

    /** Strict inverse of [objectKey] without raw segments; null when any segment does not decrypt. */
    fun plainKey(objectKey: String): String? {
        if (!objectKey.startsWith(rootPrefix)) return null
        val relative = objectKey.substring(rootPrefix.length)
        if (relative.isEmpty()) return rootPrefix
        val folder = relative.endsWith("/")
        val segments = (if (folder) relative.dropLast(1) else relative).split('/')
        val out = StringBuilder(rootPrefix)
        for ((i, segment) in segments.withIndex()) {
            val last = i == segments.lastIndex
            val dir = !last || folder
            out.append((if (dir) names.decryptDir(segment) else names.decryptFile(segment)) ?: return null)
            if (dir) out.append('/')
        }
        return out.toString()
    }

    /** Plaintext name of a direct child: [encrypted] is one segment, a folder when [folder]. */
    fun plainName(encrypted: String, folder: Boolean): String? =
        if (folder) names.decryptDir(encrypted) else names.decryptFile(encrypted)

    /** True for objects that are bookkeeping, never content: the marker and folder markers. */
    fun isBookkeeping(objectKey: String) = objectKey == markerKey || objectKey.endsWith("/")
}
