package app.yunxia.core.crypto

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Round trips through the real rclone binary with a fresh password, salt and random nonces:
 * our ciphertext must decrypt (and `cryptcheck`) in rclone, and rclone's must decrypt here.
 *
 * Skipped unless the environment variable `YUNXIA_RCLONE` points at an rclone executable, so CI and other
 * developers are unaffected. Example (git-bash):
 * `YUNXIA_RCLONE=/c/path/to/rclone.exe ./gradlew :core:crypto:testDebugUnitTest --tests '*RcloneBinaryInteropTest*'`
 */
class RcloneBinaryInteropTest {
    private val rclone: String? = System.getenv("YUNXIA_RCLONE")?.takeIf { File(it).canExecute() }

    private class Variant(val label: String, val mode: NameEncryption, val encryptDirs: Boolean, val options: String)

    private val variants = listOf(
        Variant("standard", NameEncryption.Standard, true, ""),
        Variant("standard-plaindirs", NameEncryption.Standard, false, ",directory_name_encryption=false"),
        Variant("off", NameEncryption.Off, true, ",filename_encryption=off"),
    )

    private fun run(vararg args: String): String {
        val process = ProcessBuilder(listOf(rclone!!) + args)
            .redirectErrorStream(true)
            .also { it.environment()["RCLONE_CONFIG"] = "" } // in-memory config: no "config file not found" notice
            .start()
        val output = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
        check(process.waitFor(5, TimeUnit.MINUTES)) { "rclone timed out" }
        check(process.exitValue() == 0) { "rclone ${args.first()} failed (${process.exitValue()}): $output" }
        return output
    }

    private fun remote(dir: File, obscured: String, obscured2: String, options: String) =
        ":crypt,remote='${dir.absolutePath}',password='$obscured',password2='$obscured2'$options:"

    @Test fun ourCiphertextDecryptsInRcloneAndBack() {
        assumeTrue("set YUNXIA_RCLONE to run", rclone != null)
        val password = Passwords.generate()
        val salt = Passwords.generateSalt()
        val keys = VaultKeys.derive(password, salt)
        val obscured = run("obscure", password).trim()
        val obscured2 = run("obscure", salt).trim()
        println("rclone version: " + run("version").lineSequence().first())
        val tmp = Files.createTempDirectory("yunxia-rclone-").toFile()
        // Fixture files plus name/size edge cases: several blocks, a version suffix (kept in plain text by
        // rclone), dot files, multiple dots, a long name and a deep folder.
        val plainDir = File(tmp, "plain")
        Fixtures.plain.copyRecursively(plainDir)
        val extras = mapOf(
            "big/random.bin" to java.util.Random(42).let { r -> ByteArray(1_000_003).also(r::nextBytes) },
            "名字 with spaces/报告-v2024-02-29-235959-999.txt" to "versioned".toByteArray(),
            "dir-v2001-02-03-040506-123/.hidden" to "dot".toByteArray(),
            "a.b.c.tar.gz" to ByteArray(65536 * 3) { 7 },
            // 124 bytes -> 205 base32 characters, under the 255-character limit of local file systems
            ("长".repeat(40) + ".txt") to "long".toByteArray(),
            "1/2/3/4/5/6/7/deep.txt" to "deep".toByteArray(),
        )
        for ((rel, data) in extras) File(plainDir, rel).also { it.parentFile.mkdirs() }.writeBytes(data)
        val plainFiles = Fixtures.relativeFiles(plainDir).sorted()
        try {
            for (v in variants) {
                val names = NameCipher(keys, v.mode, v.encryptDirs)
                // 1. Encrypt with our code, random nonces.
                val enc = File(tmp, "${v.label}-ours")
                for (rel in plainFiles) {
                    val out = File(enc, names.encryptPath(rel)).also { it.parentFile.mkdirs() }
                    ContentCipher.encrypt(keys, File(plainDir, rel).inputStream()).use { input ->
                        out.outputStream().use { input.copyTo(it) }
                    }
                }
                val ourRemote = remote(enc, obscured, obscured2, v.options)
                // 2. rclone decrypts it...
                val dec = File(tmp, "${v.label}-rclone-decrypted")
                run("copy", ourRemote, dec.absolutePath)
                assertEquals(v.label, plainFiles.toSet(), Fixtures.relativeFiles(dec))
                for (rel in plainFiles) {
                    assertArrayEquals("${v.label}/$rel", File(plainDir, rel).readBytes(), File(dec, rel).readBytes())
                }
                // ...and cryptcheck agrees that our ciphertext matches the plaintext (it re-encrypts with our nonces).
                println("cryptcheck ${v.label}: " + run("cryptcheck", plainDir.absolutePath, ourRemote).trim())

                // 3. rclone encrypts with the same fresh password; we decrypt names and contents.
                val theirs = File(tmp, "${v.label}-rclone")
                run("copy", plainDir.absolutePath, remote(theirs, obscured, obscured2, v.options))
                val theirKeys = Fixtures.relativeFiles(theirs)
                assertEquals(v.label, plainFiles.map { names.encryptPath(it) }.toSet(), theirKeys)
                for (key in theirKeys) {
                    val rel = names.decryptPath(key)!!
                    val plain = ContentCipher.decrypt(keys, File(theirs, key).inputStream()).readAllAndClose()
                    assertArrayEquals("${v.label}/$key", File(plainDir, rel).readBytes(), plain)
                }
            }
        } finally {
            tmp.deleteRecursively()
        }
    }
}
