package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.OssGateway
import java.io.File
import java.lang.reflect.Proxy

internal val BUCKET = BucketRef("photos", "cn-hangzhou")

/** Reversible stand-in for name encryption: "a.jpg" → "f.gpj.a", "dir" → "d.rid"; anything else is undecryptable. */
internal object FakeNames : VaultNames {
    override fun encryptFile(name: String) = if (name.isEmpty()) name else "f." + name.reversed()
    override fun encryptDir(name: String) = if (name.isEmpty()) name else "d." + name.reversed()
    override fun decryptFile(encrypted: String) = when {
        encrypted.isEmpty() -> encrypted
        encrypted.startsWith("f.") -> encrypted.removePrefix("f.").reversed()
        else -> null
    }
    override fun decryptDir(encrypted: String) = when {
        encrypted.isEmpty() -> encrypted
        encrypted.startsWith("d.") -> encrypted.removePrefix("d.").reversed()
        else -> null
    }
}

/** Not secret, so XOR is enough to prove that stored bytes are not the plain key material. */
internal class FakeWrapper : KeyWrapper {
    var failUnwrap = false
    override fun wrap(plain: ByteArray) = java.util.Base64.getEncoder().encodeToString(plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray())
    override fun unwrap(blob: String): ByteArray {
        if (failUnwrap) throw IllegalStateException("key permanently invalidated")
        return java.util.Base64.getDecoder().decode(blob).map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }
}

internal fun testKeys(seed: Int = 1) = VaultKeys.fromBytes(ByteArray(VaultKeys.MATERIAL_SIZE) { (it * 7 + seed).toByte() })

internal fun record(
    accountId: String = "acc", rootPrefix: String = "私密/", bucket: BucketRef = BUCKET, remembered: Boolean = false,
) = newVaultRecord(
    accountId, app.yunxia.core.data.Location(bucket, rootPrefix), app.yunxia.core.crypto.NameEncryption.Standard,
    true, "salt1234salt1234", remembered,
)

internal fun manager(dir: File, vararg records: VaultRecord): VaultManager {
    val registry = VaultRegistry(File(dir, "vaults.json"))
    records.forEach { registry.put(it) }
    return VaultManager(registry, VaultKeyStore(File(dir, "keys"), FakeWrapper()), VaultSession { _, _ -> FakeNames })
}

/** Any OSS call not overridden by a test is a failure. */
internal fun unsupportedGateway(): OssGateway = Proxy.newProxyInstance(
    OssGateway::class.java.classLoader, arrayOf(OssGateway::class.java),
) { _, method, _ -> error("Unexpected OSS call: ${method.name}") } as OssGateway
