package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.ContentCipher
import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.internal.store.AppJson
import kotlinx.serialization.Serializable
import java.util.Base64

@Serializable
private data class MarkerDto(
    val format: String = "",
    val version: Int = 0,
    val nameEncryption: String = "standard",
    val directoryNameEncryption: Boolean = true,
    val filenameEncoding: String = "base32",
    val salt: String = "",
    val check: String? = null,
)

/**
 * The plaintext `.yunxia-vault` object at a vault root. Holds nothing secret: the format, the name settings,
 * the salt (rclone's password2, not a secret) and a short ciphertext that lets unlock tell "wrong password"
 * apart from garbage. Never contains the password or derived keys.
 */
internal data class VaultMarker(
    val nameEncryption: NameEncryption,
    val encryptDirectoryNames: Boolean,
    val salt: String,
    /** rclone crypt ciphertext of [CHECK_TEXT]; null for a marker written without one. */
    val check: ByteArray?,
) {
    fun encode(): ByteArray = AppJson.encodeToString(
        MarkerDto.serializer(),
        MarkerDto(
            format = FORMAT,
            version = VERSION,
            nameEncryption = if (nameEncryption == NameEncryption.Standard) "standard" else "off",
            directoryNameEncryption = encryptDirectoryNames,
            filenameEncoding = "base32",
            salt = salt,
            check = check?.let { Base64.getEncoder().encodeToString(it) },
        ),
    ).encodeToByteArray()

    /**
     * True when [keys] decrypt [check] to the text that also names this marker's name settings; null when the
     * marker carries no check (cannot tell). The marker is plaintext JSON anyone with write access can edit: binding
     * the settings into the check keeps such an edit from silently downgrading name encryption (e.g. to "off").
     */
    fun verify(keys: VaultKeys): Boolean? {
        val c = check ?: return null
        return try {
            val text = ContentCipher.decrypt(keys, c.inputStream()).use { it.readBytes() }.decodeToString()
            text == checkText(nameEncryption, encryptDirectoryNames) ||
                // Early 0.7 builds wrote a check without settings; accept it only for the strongest settings.
                (text == CHECK_TEXT && nameEncryption == NameEncryption.Standard && encryptDirectoryNames)
        } catch (e: Exception) {
            false
        }
    }

    override fun equals(other: Any?) = other is VaultMarker && nameEncryption == other.nameEncryption &&
        encryptDirectoryNames == other.encryptDirectoryNames && salt == other.salt &&
        (check?.contentEquals(other.check) ?: (other.check == null))

    override fun hashCode() = salt.hashCode() * 31 + nameEncryption.hashCode()

    /** Unreadable or unsupported marker. [newerVersion]: written by a newer 云匣. */
    class Invalid(message: String, val newerVersion: Boolean = false) : Exception(message)

    companion object {
        const val FORMAT = "rclone-crypt"
        const val VERSION = 1
        const val CHECK_TEXT = "yunxia-vault-check-v1"

        /** Plaintext of the check: [CHECK_TEXT] plus the name settings it vouches for. */
        internal fun checkText(nameEncryption: NameEncryption, encryptDirectoryNames: Boolean): String {
            val names = if (nameEncryption == NameEncryption.Standard) "standard" else "off"
            val dirs = encryptDirectoryNames && nameEncryption == NameEncryption.Standard
            return "$CHECK_TEXT;names=$names;dirs=$dirs"
        }

        fun create(keys: VaultKeys, nameEncryption: NameEncryption, encryptDirectoryNames: Boolean, salt: String) =
            VaultMarker(
                nameEncryption, encryptDirectoryNames && nameEncryption == NameEncryption.Standard, salt,
                ContentCipher.encrypt(keys, checkText(nameEncryption, encryptDirectoryNames).encodeToByteArray().inputStream())
                    .use { it.readBytes() },
            )

        /** Throws [Invalid] for anything that is not a marker this version can use. */
        fun decode(bytes: ByteArray): VaultMarker {
            val dto = try {
                AppJson.decodeFromString(MarkerDto.serializer(), bytes.decodeToString())
            } catch (e: Exception) {
                throw Invalid("marker is not valid JSON")
            }
            if (dto.format != FORMAT) throw Invalid("unknown format")
            if (dto.version > VERSION) throw Invalid("newer marker version", newerVersion = true)
            val names = when (dto.nameEncryption.lowercase()) {
                "standard" -> NameEncryption.Standard
                "off" -> NameEncryption.Off
                else -> throw Invalid("unsupported name encryption", newerVersion = true)
            }
            if (!dto.filenameEncoding.equals("base32", ignoreCase = true)) {
                throw Invalid("unsupported filename encoding", newerVersion = true)
            }
            val check = dto.check?.let {
                try {
                    Base64.getDecoder().decode(it)
                } catch (e: IllegalArgumentException) {
                    null
                }
            }
            return VaultMarker(names, dto.directoryNameEncryption && names == NameEncryption.Standard, dto.salt, check)
        }
    }
}
