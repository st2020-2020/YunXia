package app.yunxia.core.data.internal.security

import app.yunxia.core.data.AppException
import app.yunxia.core.data.ErrorKind
import app.yunxia.core.data.RiskLevel
import app.yunxia.core.data.SecurityCheck
import app.yunxia.core.data.SecurityFix
import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketInfo
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.CallerIdentity
import app.yunxia.core.oss.IdentityType
import app.yunxia.core.oss.IncompleteUploads
import app.yunxia.core.oss.LifecycleSummary
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.OssGateway
import app.yunxia.core.oss.RefererConfig
import app.yunxia.core.oss.StorageClass
import app.yunxia.core.oss.VersioningStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger

class SecurityScannerTest {
    private val open = BucketRef("open", "cn-hangzhou")
    private val safe = BucketRef("safe", "cn-shanghai")
    private val scanner = SecurityScanner { 1_000L }

    @Test fun scansIdentityAndEveryListedBucket() = runBlocking {
        val gw = FakeGateway(mutableMapOf(open to Acl.PublicReadWrite, safe to Acl.Private))
        val progress = mutableListOf<Float>()
        val report = scanner.scan("acc", null, gw) { progress += it }
        assertEquals("acc", report.accountId)
        assertEquals(1_000L, report.checkedAtMillis)
        assertEquals(RiskLevel.High, report.identity.level)
        assertEquals(listOf(open, safe), report.buckets.map { it.bucket })
        assertEquals(RiskLevel.High, report.buckets[0].findings.first().level)
        assertEquals(1f, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a <= b })
        // Hotlink protection is only read for the public bucket.
        assertEquals(listOf(open), gw.refererReads)
    }

    @Test fun manualAccountsOnlyCheckTheirBuckets() = runBlocking {
        val gw = FakeGateway(mutableMapOf(open to Acl.PublicRead, safe to Acl.Private), listBuckets = false)
        val report = scanner.scan("acc", listOf(safe), gw)
        assertEquals(listOf(safe), report.buckets.map { it.bucket })
    }

    @Test fun limitsConcurrencyToFourBuckets() = runBlocking {
        val buckets = (1..10).associate { BucketRef("b$it", "cn-hangzhou") to Acl.Private }.toMutableMap()
        val gw = FakeGateway(buckets, slowAcl = true)
        scanner.scan("acc", null, gw)
        assertTrue("max ${gw.maxParallel.get()}", gw.maxParallel.get() in 1..SecurityScanner.CONCURRENCY)
    }

    @Test fun offlineThrowsInsteadOfReportingPassed() {
        val gw = FakeGateway(mutableMapOf(safe to Acl.Private), offline = true)
        val error = assertThrows(AppException::class.java) { runBlocking { scanner.scan("acc", listOf(safe), gw) } }
        assertEquals(ErrorKind.Network, error.error.kind)
        assertTrue(error.error.retryable)
    }

    @Test fun bucketListFailureThrows() {
        val gw = FakeGateway(mutableMapOf(), listBuckets = false)
        val error = assertThrows(AppException::class.java) { runBlocking { scanner.scan("acc", null, gw) } }
        assertEquals(ErrorKind.AccessDenied, error.error.kind)
        assertTrue(error.error.message.contains("oss:ListBuckets"))
    }

    @Test fun oneDeniedCheckDoesNotFailTheBucket() = runBlocking {
        val gw = FakeGateway(mutableMapOf(safe to Acl.Private), deniedVersioning = true)
        val findings = scanner.scan("acc", null, gw).buckets.single().findings
        val versioning = findings.single { it.check == SecurityCheck.Versioning }
        assertEquals(RiskLevel.Unknown, versioning.level)
        assertTrue(versioning.error!!.suggestedPolicy!!.contains("oss:GetBucketVersioning"))
        assertEquals(RiskLevel.Passed, findings.single { it.check == SecurityCheck.BucketAcl }.level)
    }

    @Test fun makePrivateRechecksAclAndReferer() = runBlocking {
        val gw = FakeGateway(mutableMapOf(open to Acl.PublicRead))
        val fresh = scanner.fix(gw, open, SecurityCheck.BucketAcl, SecurityFix.MakePrivate, null)
        assertEquals(Acl.Private, gw.acls[open])
        assertEquals(setOf(SecurityCheck.BucketAcl, SecurityCheck.Referer), fresh.map { it.check }.toSet())
        assertTrue(fresh.all { it.level == RiskLevel.Passed })
    }

    @Test fun editRefererWritesTheEditedWhitelist() = runBlocking {
        val gw = FakeGateway(mutableMapOf(open to Acl.PublicRead))
        val edited = RefererConfig(allowEmptyReferer = false, referers = listOf("blog.example.com"))
        val fresh = scanner.fix(gw, open, SecurityCheck.Referer, SecurityFix.EditReferer(RefererConfig()), edited)
        assertEquals(edited, gw.referers[open])
        assertEquals(RiskLevel.Passed, fresh.single { it.check == SecurityCheck.Referer }.level)
    }

    @Test fun editRefererKeepsBlacklistAndFlagsChangedSinceTheCheckup() = runBlocking {
        val gw = FakeGateway(mutableMapOf(open to Acl.PublicRead))
        // The report was taken before the blacklist and truncation flags were set in the console.
        val snapshot = RefererConfig()
        gw.referers[open] = RefererConfig(allowTruncateQueryString = false, truncatePath = true, blacklist = listOf("bad.example.com"))
        // What the editor sends: its whitelist and switch on top of the old snapshot.
        val edited = snapshot.copy(referers = listOf("blog.example.com"), allowEmptyReferer = false)
        scanner.fix(gw, open, SecurityCheck.Referer, SecurityFix.EditReferer(snapshot), edited)
        assertEquals(
            RefererConfig(
                allowEmptyReferer = false, allowTruncateQueryString = false, truncatePath = true,
                referers = listOf("blog.example.com"), blacklist = listOf("bad.example.com"),
            ),
            gw.referers[open],
        )
    }


    @Test fun deniedFixThrowsWithWritePolicy() {
        val gw = FakeGateway(mutableMapOf(open to Acl.PublicRead), deniedWrites = true)
        val error = assertThrows(AppException::class.java) {
            runBlocking { scanner.fix(gw, open, SecurityCheck.Versioning, SecurityFix.EnableVersioning, null) }
        }
        assertEquals(ErrorKind.AccessDenied, error.error.kind)
        assertTrue(error.error.suggestedPolicy!!.contains("\"oss:PutBucketVersioning\""))
    }

    @Test fun replaceKeepsOtherBucketsAndOrder() = runBlocking {
        val gw = FakeGateway(mutableMapOf(open to Acl.PublicRead, safe to Acl.Private))
        val report = scanner.scan("acc", null, gw)
        val fresh = scanner.fix(gw, open, SecurityCheck.BucketAcl, SecurityFix.MakePrivate, null)
        val updated = report.replace(open, fresh)
        assertEquals(report.buckets[1], updated.buckets[1])
        val levels = updated.buckets[0].findings.map { it.level.ordinal }
        assertEquals(levels.sorted(), levels)
        assertNull(updated.buckets[0].findings.firstOrNull { it.check == SecurityCheck.BucketAcl }?.fix)
    }

    /** In-memory OSS: every security call works unless a flag says otherwise; any other call fails the test. */
    private class FakeGateway(
        val acls: MutableMap<BucketRef, Acl>,
        private val listBuckets: Boolean = true,
        private val offline: Boolean = false,
        private val slowAcl: Boolean = false,
        private val deniedVersioning: Boolean = false,
        private val deniedWrites: Boolean = false,
    ) : OssGateway by unsupported() {
        val referers = mutableMapOf<BucketRef, RefererConfig>()
        val refererReads = mutableListOf<BucketRef>()
        val maxParallel = AtomicInteger()
        private val parallel = AtomicInteger()

        private fun online() { if (offline) throw OssException(OssErrorKind.Network) }
        private fun denied(action: String): Nothing = throw OssException(OssErrorKind.AccessDenied, code = "AccessDenied", deniedAction = action)
        private fun write(action: String) { online(); if (deniedWrites) denied(action) }

        override suspend fun getCallerIdentity(): CallerIdentity {
            online(); return CallerIdentity(IdentityType.RootAccount, "1", null)
        }
        override suspend fun listBuckets(): List<BucketInfo> {
            online()
            if (!listBuckets) denied("oss:ListBuckets")
            return acls.keys.map { BucketInfo(it.name, it.region, StorageClass.Standard, null) }
        }
        override suspend fun getBucketAcl(bucket: BucketRef): Acl {
            online()
            val now = parallel.incrementAndGet()
            maxParallel.updateAndGet { maxOf(it, now) }
            try {
                if (slowAcl) delay(20)
                return acls.getValue(bucket)
            } finally {
                parallel.decrementAndGet()
            }
        }
        override suspend fun putBucketAcl(bucket: BucketRef, acl: Acl) { write("oss:PutBucketAcl"); acls[bucket] = acl }
        override suspend fun getBucketReferer(bucket: BucketRef): RefererConfig {
            online(); refererReads += bucket; return referers[bucket] ?: RefererConfig()
        }
        override suspend fun putBucketReferer(bucket: BucketRef, config: RefererConfig) { write("oss:PutBucketReferer"); referers[bucket] = config }
        override suspend fun getBucketVersioning(bucket: BucketRef): VersioningStatus {
            online(); if (deniedVersioning) denied("oss:GetBucketVersioning"); return VersioningStatus.Enabled
        }
        override suspend fun enableBucketVersioning(bucket: BucketRef) { write("oss:PutBucketVersioning") }
        override suspend fun getBucketEncryption(bucket: BucketRef): String? { online(); return "AES256" }
        override suspend fun isBucketLoggingEnabled(bucket: BucketRef): Boolean { online(); return true }
        override suspend fun getBucketLifecycle(bucket: BucketRef): LifecycleSummary { online(); return LifecycleSummary(1, true) }
        override suspend fun countIncompleteUploads(bucket: BucketRef, scanLimit: Int): IncompleteUploads {
            online(); return IncompleteUploads(0, false, null, scanLimit)
        }

        companion object {
            private fun unsupported() = Proxy.newProxyInstance(
                OssGateway::class.java.classLoader, arrayOf(OssGateway::class.java),
            ) { _, method, _ -> error("Unexpected OSS call: ${method.name}") } as OssGateway
        }
    }
}
