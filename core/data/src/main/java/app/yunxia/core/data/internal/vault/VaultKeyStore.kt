package app.yunxia.core.data.internal.vault

import android.util.Log
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.internal.account.SecretVault
import java.io.File

/** Wraps small secrets; [SecretVault] (Android Keystore AES-256-GCM) in the app, a fake in tests. */
internal interface KeyWrapper {
    fun wrap(plain: ByteArray): String
    fun unwrap(blob: String): ByteArray
}

/**
 * Not bound to user authentication on purpose: background uploads must be able to use remembered keys.
 * The UI gates unlocking with BiometricPrompt instead (see the threat model in the 0.7 spec).
 */
internal class KeystoreWrapper(alias: String = "yunxia.vault.wrap") : KeyWrapper {
    private val vault = SecretVault(alias)
    override fun wrap(plain: ByteArray) = vault.encrypt(plain)
    override fun unwrap(blob: String) = vault.decrypt(blob)
}

/**
 * The 80-byte key material of remembered vaults, one file per vault, wrapped by a non-exportable Keystore key.
 * Kept in noBackupFilesDir: wrapped keys are useless on another device anyway.
 */
internal class VaultKeyStore(private val dir: File, private val wrapper: KeyWrapper) {

    private fun file(vaultId: String) = File(dir, "$vaultId.key")

    fun has(vaultId: String) = file(vaultId).exists()

    /** False when wrapping failed (Keystore unavailable); the vault then simply isn't remembered. */
    @Synchronized
    fun store(vaultId: String, keys: VaultKeys): Boolean {
        val material = keys.toBytes()
        return try {
            val blob = wrapper.wrap(material)
            dir.mkdirs()
            val tmp = File(dir, "$vaultId.key.tmp")
            tmp.writeText(blob)
            if (!tmp.renameTo(file(vaultId))) {
                file(vaultId).delete()
                tmp.renameTo(file(vaultId))
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not store vault keys (${e.javaClass.simpleName})")
            false
        } finally {
            material.fill(0)
        }
    }

    /**
     * Fresh [VaultKeys] the caller owns (and destroys), or null when nothing usable is stored. A key that cannot
     * be unwrapped (Keystore key invalidated or deleted, e.g. after a lock-screen reset) is deleted.
     */
    @Synchronized
    fun load(vaultId: String): VaultKeys? {
        val f = file(vaultId)
        if (!f.exists()) return null
        var material: ByteArray? = null
        return try {
            material = wrapper.unwrap(f.readText())
            if (material.size != VaultKeys.MATERIAL_SIZE) error("bad size")
            VaultKeys.fromBytes(material)
        } catch (e: Exception) {
            Log.w(TAG, "stored vault keys unusable (${e.javaClass.simpleName}); forgetting them")
            f.delete()
            null
        } finally {
            material?.fill(0)
        }
    }

    @Synchronized
    fun delete(vaultId: String) {
        file(vaultId).delete()
    }

    private companion object {
        const val TAG = "VaultKeyStore"
    }
}
