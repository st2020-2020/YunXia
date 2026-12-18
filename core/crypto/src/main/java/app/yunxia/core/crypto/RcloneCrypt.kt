package app.yunxia.core.crypto

import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom
import org.bouncycastle.crypto.generators.SCrypt

/*
 * Client-side encryption compatible with rclone crypt (https://rclone.org/crypt/).
 * Pure JVM code: no Android APIs, so everything here is unit-tested on the JVM against rclone's own
 * test vectors and against files produced by the real rclone binary.
 */

/**
 * Thrown for undecryptable data. [kind] tells the UI which message to show.
 *
 * It is an [IOException] because the decrypting streams throw it from `InputStream.read`, where Java callers
 * (players, image loaders, `copyTo`) only expect I/O errors. Catch it before a generic `IOException` handler
 * that retries network errors: retrying cannot fix a tampered block.
 */
class CryptoException(val kind: Kind, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Kind {
        /** Not an rclone crypt file (wrong magic) or shorter than the 32-byte header. */
        BadHeader,
        /** A Poly1305 tag did not match: wrong key, corrupted or tampered data. */
        AuthenticationFailed,
        /** The ciphertext ends in the middle of a block or its length is impossible. */
        Truncated,
        /** A file or folder name that is not valid for this vault's name encryption. */
        BadName,
    }
}

/**
 * The 80 bytes of key material rclone derives from the password: content key (32), name key (32)
 * and name tweak (16). Holds secrets: call [destroy] when the vault locks.
 */
class VaultKeys private constructor(private val material: ByteArray) {
    init {
        require(material.size == MATERIAL_SIZE) { "key material must be $MATERIAL_SIZE bytes" }
    }

    @Volatile
    private var destroyed = false

    /** True after [destroy]; every key accessor then throws [IllegalStateException]. */
    val isDestroyed: Boolean get() = destroyed

    /** XSalsa20-Poly1305 key for file contents. */
    val dataKey: ByteArray get() = slice(0, 32)
    /** AES-256 key for EME name encryption. */
    val nameKey: ByteArray get() = slice(32, 64)
    /** EME tweak for name encryption. */
    val nameTweak: ByteArray get() = slice(64, 80)

    /** Copy of the 80 bytes, for storing wrapped by the Android Keystore. */
    fun toBytes(): ByteArray = slice(0, MATERIAL_SIZE)

    /**
     * Overwrites the key material with zeros. The object is unusable afterwards: accessors throw instead of
     * silently handing out an all-zero key (which would "encrypt" with a publicly known key).
     * Streams and [NameCipher]s created earlier keep their own copies until they are closed / dropped.
     */
    fun destroy() {
        destroyed = true
        material.fill(0)
    }

    private fun slice(from: Int, to: Int): ByteArray {
        check(!destroyed) { "VaultKeys used after destroy()" }
        return material.copyOfRange(from, to)
    }

    companion object {
        const val MATERIAL_SIZE = 80

        /**
         * scrypt(password, salt, N=16384, r=8, p=1, 80 bytes), exactly like rclone.
         * [password] and [salt] are used as UTF-8 bytes ([salt] is rclone's "password2").
         * An empty [salt] uses rclone's built-in default salt. Takes ~100–300 ms: call off the main thread.
         */
        fun derive(password: String, salt: String): VaultKeys {
            // rclone turns an empty password into all-zero keys (only used by its tests). A vault must never
            // end up with a public key, so refuse instead.
            require(password.isNotEmpty()) { "password must not be empty" }
            val passwordBytes = password.toByteArray(Charsets.UTF_8)
            val saltBytes = if (salt.isEmpty()) DEFAULT_SALT.copyOf() else salt.toByteArray(Charsets.UTF_8)
            try {
                return VaultKeys(SCrypt.generate(passwordBytes, saltBytes, SCRYPT_N, SCRYPT_R, SCRYPT_P, MATERIAL_SIZE))
            } finally {
                passwordBytes.fill(0)
            }
        }

        /** rclone's built-in salt, used when `password2` is empty. */
        private val DEFAULT_SALT = byteArrayOf(
            0xA8.toByte(), 0x0D, 0xF4.toByte(), 0x3A, 0x8F.toByte(), 0xBD.toByte(), 0x03, 0x08,
            0xA7.toByte(), 0xCA.toByte(), 0xB8.toByte(), 0x3E, 0x58, 0x1F, 0x86.toByte(), 0xB1.toByte(),
        )
        private const val SCRYPT_N = 16384
        private const val SCRYPT_R = 8
        private const val SCRYPT_P = 1

        fun fromBytes(material: ByteArray): VaultKeys = VaultKeys(material.copyOf())
    }
}

/** File contents: 32-byte header ("RCLONE\0\0" + 24-byte nonce), then 64 KiB blocks sealed with NaCl SecretBox. */
object ContentCipher {
    const val HEADER_SIZE = 32
    const val NONCE_SIZE = 24
    const val BLOCK_DATA_SIZE = 64 * 1024
    const val BLOCK_OVERHEAD = 16

    /** 32 + n + 16 × ceil(n / 65536); 32 for an empty file. */
    fun encryptedSize(plainSize: Long): Long {
        require(plainSize >= 0) { "negative size" }
        val blocks = plainSize / BLOCK_DATA_SIZE
        val residue = plainSize % BLOCK_DATA_SIZE
        var size = HEADER_SIZE + blocks * (BLOCK_DATA_SIZE + BLOCK_OVERHEAD)
        if (residue != 0L) size += BLOCK_OVERHEAD + residue
        return size
    }

    /** Inverse of [encryptedSize]; null when no plaintext size maps to [cipherSize]. */
    fun decryptedSize(cipherSize: Long): Long? {
        val size = cipherSize - HEADER_SIZE
        if (size < 0) return null
        val blockSize = (BLOCK_DATA_SIZE + BLOCK_OVERHEAD).toLong()
        val blocks = size / blockSize
        var residue = size % blockSize
        if (residue != 0L) {
            // A trailing block must hold its 16-byte tag plus at least one byte.
            residue -= BLOCK_OVERHEAD
            if (residue <= 0) return null
        }
        return blocks * BLOCK_DATA_SIZE + residue
    }

    /** A fresh random nonce from SecureRandom. */
    fun newNonce(): ByteArray = ByteArray(NONCE_SIZE).also { random.nextBytes(it) }

    private val random = SecureRandom()

    /**
     * Ciphertext of [plain] as a stream, produced lazily block by block (constant memory).
     * The same [nonce], keys and plaintext always give the same bytes, so an interrupted upload
     * can regenerate its ciphertext instead of storing it.
     */
    fun encrypt(keys: VaultKeys, plain: InputStream, nonce: ByteArray = newNonce()): InputStream {
        require(nonce.size == NONCE_SIZE) { "nonce must be $NONCE_SIZE bytes" }
        return keys.dataKey.let { key -> EncryptingInputStream(key, plain, nonce).also { key.fill(0) } }
    }

    /**
     * Plaintext of a whole ciphertext stream (starting with the header). Throws [CryptoException] while reading:
     * BadHeader (checked lazily on the first read), AuthenticationFailed as soon as a block's tag fails (no byte
     * of that block is returned, and the error is sticky), Truncated for a last block shorter than its tag.
     * Closing the result closes [cipher].
     *
     * Like rclone, the format cannot notice whole trailing blocks being cut off (the result is a valid shorter
     * file): compare the decrypted length with [decryptedSize] of the object's size when that matters.
     */
    fun decrypt(keys: VaultKeys, cipher: InputStream): InputStream =
        keys.dataKey.let { key -> DecryptingInputStream(key, cipher, null, readHeader = true).also { key.fill(0) } }

    /** Nonce of a file from its first [HEADER_SIZE] bytes; throws [CryptoException] (BadHeader). */
    fun readHeader(header: ByteArray): ByteArray {
        if (header.size < HEADER_SIZE) {
            throw CryptoException(CryptoException.Kind.BadHeader, "file is too short to be encrypted")
        }
        for (i in FILE_MAGIC.indices) {
            if (header[i] != FILE_MAGIC[i]) {
                throw CryptoException(CryptoException.Kind.BadHeader, "not an encrypted file - bad magic string")
            }
        }
        return header.copyOfRange(FILE_MAGIC.size, HEADER_SIZE)
    }

    /** Index of the block holding plaintext byte [plainOffset]. */
    fun blockIndexOf(plainOffset: Long): Long = plainOffset / BLOCK_DATA_SIZE

    /** Ciphertext offset (from the start of the object, header included) where block [blockIndex] begins. */
    fun cipherOffsetOfBlock(blockIndex: Long): Long =
        HEADER_SIZE + blockIndex * (BLOCK_DATA_SIZE + BLOCK_OVERHEAD)

    /**
     * Random access. [blocks] is ciphertext starting exactly at [cipherOffsetOfBlock] ([firstBlock]);
     * [nonce] comes from [readHeader]. Returns the plaintext from the start of [firstBlock] onward;
     * the caller skips `plainOffset - firstBlock * BLOCK_DATA_SIZE` bytes.
     */
    fun decryptBlocks(keys: VaultKeys, nonce: ByteArray, firstBlock: Long, blocks: InputStream): InputStream {
        require(nonce.size == NONCE_SIZE) { "nonce must be $NONCE_SIZE bytes" }
        require(firstBlock >= 0) { "negative block index" }
        val blockNonce = nonce.copyOf().also { Nonces.add(it, firstBlock) }
        return keys.dataKey.let { key ->
            DecryptingInputStream(key, blocks, blockNonce, readHeader = false).also { key.fill(0) }
        }
    }
}

/** How names are stored. Only the modes 云匣 can create are listed; rclone's "obfuscate" is not supported. */
enum class NameEncryption {
    /** EME (AES-256) per path segment, PKCS#7 padding, lowercase base32 without padding (rclone default). */
    Standard,
    /** Names kept in plain text; files get the ".bin" suffix (rclone `filename_encryption = off`). */
    Off,
}

/**
 * Names inside a vault, one path segment at a time. Deterministic: the same name always encrypts
 * to the same string, so a plaintext path maps to its object key without listing.
 */
class NameCipher(keys: VaultKeys, val mode: NameEncryption, val encryptDirectoryNames: Boolean) {
    // EME and its JCA ciphers are stateful; names are short, so a lock is cheaper than a cipher per call.
    private val eme = keys.nameKey.let { key -> Eme(key).also { key.fill(0) } }
    private val tweak = keys.nameTweak
    private val lock = Any()

    /**
     * Encrypted file name segment (Standard), or name + ".bin" (Off).
     *
     * Like rclone, a trailing version timestamp (`name-v2001-02-03-040506-123.ext`) stays in plain text in
     * Standard mode. Throws [IllegalArgumentException] for an empty name or one containing '/', and
     * [CryptoException] (BadName) for a name longer than 2047 UTF-8 bytes, which rclone cannot encrypt.
     */
    fun encryptFileName(name: String): String {
        requireSegment(name)
        require(name.isNotEmpty()) { "file name must not be empty" }
        return when (mode) {
            NameEncryption.Off -> name + OFF_SUFFIX
            NameEncryption.Standard -> {
                val versioned = NameVersion.remove(name)
                if (versioned == null) {
                    encryptSegment(name)
                } else {
                    NameVersion.add(encryptSegment(versioned.first), versioned.second)
                }
            }
        }
    }

    /** Encrypted directory segment; unchanged when [encryptDirectoryNames] is false or mode is Off. */
    fun encryptDirName(name: String): String {
        requireSegment(name)
        return if (encryptsDirs) encryptSegment(name) else name
    }

    /**
     * Null when [encrypted] is not a valid name of this vault (e.g. a plain file put there by another tool).
     * Upper-case base32 is accepted, as in rclone. Names that decrypt to something unusable as a path segment
     * (empty, ".", "..", containing '/', or invalid UTF-8) are rejected too.
     */
    fun decryptFileName(encrypted: String): String? {
        if (encrypted.isEmpty() || '/' in encrypted) return null
        val plain = when (mode) {
            NameEncryption.Off -> {
                if (encrypted.length <= OFF_SUFFIX.length || !encrypted.endsWith(OFF_SUFFIX)) return null
                val name = encrypted.substring(0, encrypted.length - OFF_SUFFIX.length)
                if (NameVersion.remove(name)?.first?.isEmpty() == true) return null
                name
            }
            NameEncryption.Standard -> decryptFileSegment(encrypted)
        }
        return plain?.takeIf(::isUsableName)
    }

    /** Inverse of [encryptDirName]; null when [encrypted] cannot be decrypted. */
    fun decryptDirName(encrypted: String): String? {
        if ('/' in encrypted) return null
        if (!encryptsDirs || encrypted.isEmpty()) return encrypted
        // rclone before v1.76 kept a version-like suffix of directory names in plain text (file style).
        val plain = decryptSegment(encrypted)
            ?: if (NameVersion.matches(encrypted)) decryptFileSegment(encrypted) else null
        return plain?.takeIf(::isUsableName)
    }

    /**
     * Relative path inside the vault ("a/b/c.jpg", or "a/b/" for a folder) to the relative object key.
     * Empty segments (repeated slashes) are kept as they are.
     */
    fun encryptPath(relativePath: String): String {
        val segments = relativePath.split('/')
        return segments.mapIndexed { i, segment ->
            when {
                segment.isEmpty() -> segment
                i == segments.lastIndex -> encryptFileName(segment)
                else -> encryptDirName(segment)
            }
        }.joinToString("/")
    }

    /** Inverse of [encryptPath]; null when any segment cannot be decrypted. */
    fun decryptPath(relativeKey: String): String? {
        val segments = relativeKey.split('/')
        val out = ArrayList<String>(segments.size)
        for ((i, segment) in segments.withIndex()) {
            out += when {
                segment.isEmpty() -> segment
                i == segments.lastIndex -> decryptFileName(segment) ?: return null
                else -> decryptDirName(segment) ?: return null
            }
        }
        return out.joinToString("/")
    }

    private val encryptsDirs: Boolean get() = mode == NameEncryption.Standard && encryptDirectoryNames

    private fun requireSegment(name: String) = require('/' !in name) { "a name must not contain '/'" }

    private fun isUsableName(name: String) = name.isNotEmpty() && name != "." && name != ".." && '/' !in name

    /** rclone `encryptSegment`: PKCS#7 to 16 bytes, EME-AES-256 under the name tweak, base32hex. */
    private fun encryptSegment(plain: String): String {
        if (plain.isEmpty()) return ""
        val bytes = plain.toByteArray(Charsets.UTF_8)
        if (bytes.size >= MAX_NAME_CIPHER_BYTES) {
            throw CryptoException(CryptoException.Kind.BadName, "name is too long to encrypt")
        }
        val padded = Pkcs7.pad(Eme.BLOCK, bytes)
        val cipher = synchronized(lock) { eme.encrypt(tweak, padded) }
        return Base32Hex.encode(cipher)
    }

    /** rclone `decryptSegment`; null instead of its errors. */
    private fun decryptSegment(encrypted: String): String? {
        if (encrypted.isEmpty()) return ""
        val raw = Base32Hex.decode(encrypted) ?: return null
        if (raw.isEmpty() || raw.size % Eme.BLOCK != 0 || raw.size > MAX_NAME_CIPHER_BYTES) return null
        val padded = synchronized(lock) { eme.decrypt(tweak, raw) }
        return Pkcs7.unpad(Eme.BLOCK, padded)?.decodeUtf8OrNull()
    }

    /** Standard-mode file segment: a valid version suffix is kept in plain text around the encrypted part. */
    private fun decryptFileSegment(encrypted: String): String? {
        val versioned = NameVersion.remove(encrypted) ?: return decryptSegment(encrypted)
        val plain = decryptSegment(versioned.first) ?: return null
        return NameVersion.add(plain, versioned.second)
    }

    private companion object {
        const val OFF_SUFFIX = ".bin"
        /** EME handles at most 128 AES blocks; rclone refuses longer ciphertexts. */
        const val MAX_NAME_CIPHER_BYTES = Eme.BLOCK * Eme.MAX_BLOCKS
    }
}

enum class PasswordStrength { Weak, Fair, Strong }

object Passwords {
    /** 24 characters from an unambiguous 32-character alphabet in groups of 4 ("k7mq-x2fp-…"): 120 bits. */
    fun generate(): String = buildString {
        repeat(GROUPS) { g ->
            if (g > 0) append('-')
            repeat(GROUP_LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
        }
    }

    /** A random 16-character salt from the same alphabet, used as rclone's password2. */
    fun generateSalt(): String = buildString {
        repeat(SALT_LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    /**
     * Conservative estimate. Weak (refused): under 12 characters, or under ~50 bits, or a common /
     * repetitive / sequential pattern. Strong: about 80 bits or more. Generated passwords are Strong.
     */
    fun strength(password: String): PasswordStrength {
        if (password.codePointCount(0, password.length) < MIN_LENGTH) return PasswordStrength.Weak
        if (PasswordEstimator.isCommon(password)) return PasswordStrength.Weak
        val bits = PasswordEstimator.estimateBits(password)
        // The generated format carries 120 bits by construction; a per-character estimate cannot see that
        // (random groups can look like words), so trust the format unless the content is visibly patterned.
        if (GENERATED_FORMAT.matches(password) && bits >= WEAK_BELOW_BITS) return PasswordStrength.Strong
        return when {
            bits < WEAK_BELOW_BITS -> PasswordStrength.Weak
            bits < STRONG_FROM_BITS -> PasswordStrength.Fair
            else -> PasswordStrength.Strong
        }
    }

    /**
     * 32 symbols without the look-alikes 0/o and 1/l, so a password copied from a recovery card by hand
     * survives. Each symbol is exactly 5 bits.
     */
    const val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
    const val MIN_LENGTH = 12
    private const val GROUPS = 6
    private const val GROUP_LENGTH = 4
    private const val SALT_LENGTH = 16
    private const val WEAK_BELOW_BITS = 50.0
    private const val STRONG_FROM_BITS = 80.0
    private val random = SecureRandom()
    private val GENERATED_FORMAT = Regex("[$ALPHABET]{$GROUP_LENGTH}(-[$ALPHABET]{$GROUP_LENGTH}){${GROUPS - 1}}")
}
