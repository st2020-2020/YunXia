package app.yunxia.core.data.internal.vault

import app.yunxia.core.crypto.NameEncryption
import app.yunxia.core.crypto.VaultKeys
import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.Location
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.OssGateway
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VaultDiscoveryTest {
    @get:Rule val dir = TemporaryFolder()

    private val keys: VaultKeys by lazy { VaultKeys.derive("correct horse battery staple", "salt1234salt1234") }

    /** Serves markers from [markers] (key → bytes); [denied] keys answer AccessDenied; records every read. */
    private class MarkerGateway(
        val markers: Map<String, ByteArray>,
        val denied: Set<String> = emptySet(),
        val offline: Boolean = false,
    ) : OssGateway by unsupportedGateway() {
        val reads = mutableListOf<String>()
        override suspend fun readBytes(bucket: BucketRef, key: String, maxBytes: Long): ByteArray {
            reads += key
            if (offline) throw OssException(OssErrorKind.Network, message = "offline")
            if (key in denied) throw OssException(OssErrorKind.AccessDenied, code = "AccessDenied")
            return markers[key] ?: throw OssException(OssErrorKind.NoSuchKey, code = "NoSuchKey")
        }
    }

    @Test fun ancestors() {
        assertEquals(listOf("a/", "a/b/", "a/b/c/"), VaultDiscovery.ancestorPrefixes("a/b/c/"))
        assertEquals(listOf("a/"), VaultDiscovery.ancestorPrefixes("a/b.jpg"))
        assertEquals(emptyList<String>(), VaultDiscovery.ancestorPrefixes(""))
    }

    @Test fun findsVaultAboveTargetAndRegistersItLocked() = runBlocking {
        val m = manager(dir.root)
        val marker = VaultMarker.create(keys, NameEncryption.Standard, true, "salt1234salt1234").encode()
        val gw = MarkerGateway(mapOf("a/v/.yunxia-vault" to marker))
        val d = VaultDiscovery(m)
        val found = d.find("acc", gw, Location(BUCKET, "a/v/相册/2024/"))
        assertNotNull(found)
        assertEquals("a/v/", found!!.rootPrefix)
        assertEquals(false, m.isUnlocked(found))
        assertEquals(found, m.forLocation("acc", BUCKET, "a/v/x/"))
        // Known now: no more requests.
        gw.reads.clear()
        assertEquals(found, d.find("acc", gw, Location(BUCKET, "a/v/")))
        assertEquals(emptyList<String>(), gw.reads)
    }

    @Test fun missesAreCachedUntilForgotten() = runBlocking {
        val m = manager(dir.root)
        val gw = MarkerGateway(emptyMap(), denied = setOf("a/b/.yunxia-vault"))
        val d = VaultDiscovery(m)
        assertNull(d.find("acc", gw, Location(BUCKET, "a/b/")))
        assertEquals(listOf("a/.yunxia-vault", "a/b/.yunxia-vault"), gw.reads) // never the bucket root
        gw.reads.clear()
        assertNull(d.find("acc", gw, Location(BUCKET, "a/b/c/")))
        assertEquals(listOf("a/b/c/.yunxia-vault"), gw.reads)
        d.forgetMisses()
        gw.reads.clear()
        assertNull(d.find("acc", gw, Location(BUCKET, "a/")))
        assertEquals(listOf("a/.yunxia-vault"), gw.reads)
    }

    @Test fun networkErrorsAndNewerMarkersSurface() {
        val d = VaultDiscovery(manager(dir.root))
        val e = assertThrows(OssException::class.java) {
            runBlocking { d.find("acc", MarkerGateway(emptyMap(), offline = true), Location(BUCKET, "a/")) }
        }
        assertEquals(OssErrorKind.Network, e.kind)
        val newer = """{"format":"rclone-crypt","version":9,"salt":"s"}""".encodeToByteArray()
        val n = assertThrows(AppException::class.java) {
            runBlocking { d.find("acc", MarkerGateway(mapOf("a/.yunxia-vault" to newer)), Location(BUCKET, "a/b/")) }
        }
        assertEquals(ErrorKind.NotSupported, n.error.kind)
    }
}
