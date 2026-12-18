package app.yunxia.core.crypto

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.fail

/** Zero keys: what rclone's own tests use (its `Key("", "")`), so its expected outputs apply verbatim. */
internal fun zeroKeys(): VaultKeys = VaultKeys.fromBytes(ByteArray(VaultKeys.MATERIAL_SIZE))

internal fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

internal fun InputStream.readAllAndClose(): ByteArray = use { it.readBytes() }

internal fun ByteArray.stream(): InputStream = ByteArrayInputStream(this)

/** Asserts [block] throws a [CryptoException] of [kind]. */
internal fun assertCrypto(kind: CryptoException.Kind, message: String = "", block: () -> Unit) {
    try {
        block()
    } catch (e: CryptoException) {
        assertEquals(message, kind, e.kind)
        return
    }
    fail("expected CryptoException($kind) $message")
}

/** Deterministic pseudo-random bytes (rclone's randomSource uses counter % 257). */
internal fun patternBytes(size: Int, seed: Int = 0) = ByteArray(size) { ((it + 1 + seed) % 257).toByte() }

internal object Fixtures {
    val root: File by lazy {
        val url = Fixtures::class.java.classLoader!!.getResource("rclone-interop/README.md")
            ?: error("rclone-interop fixtures not on the test classpath")
        File(url.toURI()).parentFile
    }
    val plain: File get() = File(root, "plain")

    /** Relative '/'-separated paths of every plain file. */
    fun plainFiles(): List<String> = plain.walkTopDown().filter { it.isFile }
        .map { it.relativeTo(plain).invariantSeparatorsPath }.sorted().toList()

    fun relativeFiles(dir: File): Set<String> = dir.walkTopDown().filter { it.isFile }
        .map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
}
