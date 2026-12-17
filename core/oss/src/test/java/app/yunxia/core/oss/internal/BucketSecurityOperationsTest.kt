package app.yunxia.core.oss.internal

import app.yunxia.core.oss.Acl
import app.yunxia.core.oss.BucketRef
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import app.yunxia.core.oss.RefererConfig
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections

/** Security sub-resource calls against a scripted fake server (an interceptor). */
class BucketSecurityOperationsTest {
    private class Recorded(val request: Request, val body: String)

    private class FakeServer(val handler: (Request, Int) -> Response.Builder) : Interceptor {
        val requests: MutableList<Recorded> = Collections.synchronizedList(ArrayList())
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val body = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() } ?: ""
            val index = synchronized(requests) { requests += Recorded(req, body); requests.size - 1 }
            return handler(req, index).request(req).protocol(Protocol.HTTP_1_1).message("x").build()
        }
    }

    private fun ok(body: String = "") = Response.Builder().code(200).body(body.toResponseBody())

    private fun status(code: Int, xml: String = "") = Response.Builder().code(code).body(xml.toResponseBody())

    private val deviceNow = 1_733_197_460_000L // 2024-12-03T03:44:20Z
    private val bucket = BucketRef("bkt", "cn-shanghai")

    private fun ops(server: FakeServer): BucketSecurityOperations {
        val ok = OkHttpClient.Builder().addInterceptor(server).build()
        val http = OssHttpClient(ok, { SigningCredentials("LTAI5tTest", "secret", null) }, ClockSkew(deviceClock = { deviceNow }), 0, "ua")
        return BucketSecurityOperations(http)
    }

    @Test
    fun subResourceGet_canonicalRequestUsesBareSubResource() = runTest {
        val server = FakeServer { _, _ -> ok("<VersioningConfiguration><Status>Enabled</Status></VersioningConfiguration>") }
        ops(server).getVersioning(bucket)
        val req = server.requests.single().request
        assertEquals("https://bkt.oss-cn-shanghai.aliyuncs.com/?versioning", req.url.toString())
        val canonical = "GET\n/bkt/\nversioning\n" +
            "x-oss-content-sha256:UNSIGNED-PAYLOAD\nx-oss-date:20241203T034420Z\n\n\nUNSIGNED-PAYLOAD"
        val sig = OssV4Signer.signature(
            OssV4Signer.signingKey("secret", "20241203", "cn-shanghai"),
            OssV4Signer.stringToSign("20241203T034420Z", "20241203/cn-shanghai/oss/aliyun_v4_request", canonical),
        )
        assertEquals(
            "OSS4-HMAC-SHA256 Credential=LTAI5tTest/20241203/cn-shanghai/oss/aliyun_v4_request,Signature=$sig",
            req.header("Authorization"),
        )
    }

    @Test
    fun configCalls_alwaysUseRegionalEndpoint() = runTest {
        // Transfer acceleration does not serve bucket management APIs.
        val server = FakeServer { _, _ -> ok("<BucketLoggingStatus/>") }
        assertFalse(ops(server).isLoggingEnabled(bucket))
        val req = server.requests.single().request
        assertEquals("bkt.oss-cn-shanghai.aliyuncs.com", req.url.host)
        assertTrue(req.header("Authorization")!!.contains("/cn-shanghai/oss/"))
    }

    @Test
    fun putBucketAcl_sendsHeaderAndRejectsOtherValues() = runTest {
        val server = FakeServer { _, _ -> ok() }
        ops(server).putBucketAcl(bucket, Acl.Private)
        val req = server.requests.single().request
        assertEquals("PUT", req.method)
        assertEquals("acl", req.url.query)
        assertEquals("private", req.header("x-oss-acl"))
        assertTrue(req.header("Authorization")!!.startsWith("OSS4-HMAC-SHA256 "))
        assertEquals("public-read-write", BucketSecurityOperations.aclHeader(Acl.PublicReadWrite))
        for (bad in listOf(Acl.Default, Acl.Unknown)) {
            try {
                ops(server).putBucketAcl(bucket, bad)
                fail()
            } catch (_: IllegalArgumentException) {
            }
        }
        assertEquals(1, server.requests.size)
    }

    @Test
    fun putReferer_sendsXmlWithContentMd5() = runTest {
        val server = FakeServer { _, _ -> ok() }
        val config = RefererConfig(allowEmptyReferer = false, referers = listOf("https://a.com"), blacklist = listOf("https://b.com"))
        ops(server).putReferer(bucket, config)
        val rec = server.requests.single()
        assertEquals("referer", rec.request.url.query)
        assertEquals(BucketSecurityXml.refererXml(config), rec.body)
        assertEquals("application/xml", rec.request.header("Content-Type"))
        assertEquals(BucketSecurityOperations.contentMd5(rec.body.toByteArray()), rec.request.header("Content-MD5"))
    }

    @Test
    fun accessDenied_carriesRamAction() = runTest {
        val server = FakeServer { _, _ ->
            status(403, "<Error><Code>AccessDenied</Code><Message>You have no right to access this bucket.</Message><RequestId>R</RequestId></Error>")
        }
        try {
            ops(server).getReferer(bucket)
            fail()
        } catch (e: OssException) {
            assertEquals(OssErrorKind.AccessDenied, e.kind)
            assertEquals("oss:GetBucketReferer", e.deniedAction)
        }
    }

    @Test
    fun encryption_noRuleIsNull_otherErrorsThrow() = runTest {
        val none = FakeServer { _, _ ->
            status(404, "<Error><Code>NoSuchServerSideEncryptionRule</Code><Message>The server side encryption configuration was not found</Message></Error>")
        }
        assertNull(ops(none).getEncryption(bucket))
        val noBucket = FakeServer { _, _ -> status(404, "<Error><Code>NoSuchBucket</Code></Error>") }
        try {
            ops(noBucket).getEncryption(bucket)
            fail()
        } catch (e: OssException) {
            assertEquals(OssErrorKind.NoSuchBucket, e.kind)
        }
    }

    @Test
    fun enableEncryptionAndVersioning_bodies() = runTest {
        val server = FakeServer { _, _ -> ok() }
        val o = ops(server)
        o.enableEncryption(bucket)
        o.enableVersioning(bucket)
        assertEquals("encryption", server.requests[0].request.url.query)
        assertTrue(server.requests[0].body.contains("<SSEAlgorithm>AES256</SSEAlgorithm>"))
        assertEquals("versioning", server.requests[1].request.url.query)
        assertTrue(server.requests[1].body.contains("<Status>Enabled</Status>"))
    }

    @Test
    fun addAbortRule_noSuchLifecycleCreatesFreshDocument() = runTest {
        val server = FakeServer { req, _ ->
            if (req.method == "GET") status(404, "<Error><Code>NoSuchLifecycle</Code><Message>No Row found in Lifecycle Table.</Message></Error>")
            else ok()
        }
        val o = ops(server)
        o.addAbortIncompleteUploadsRule(bucket, 7)
        val put = server.requests.last()
        assertEquals("PUT", put.request.method)
        assertEquals("lifecycle", put.request.url.query)
        assertEquals(BucketSecurityXml.withAbortRule(null, 7), put.body)
        assertEquals(BucketSecurityOperations.contentMd5(put.body.toByteArray()), put.request.header("Content-MD5"))
        assertEquals("true", put.request.header("x-oss-allow-same-action-overlap"))

        val summary = ops(FakeServer { _, _ -> status(404, "<Error><Code>NoSuchLifecycle</Code></Error>") }).getLifecycle(bucket)
        assertEquals(0, summary.ruleCount)
        assertFalse(summary.abortsIncompleteUploads)
    }

    @Test
    fun addAbortRule_appendsToExistingAndSkipsWhenPresent() = runTest {
        val existing = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<LifecycleConfiguration>\n  <Rule><ID>r1</ID><Prefix>logs/</Prefix>" +
            "<Status>Enabled</Status><Expiration><Days>30</Days></Expiration></Rule>\n</LifecycleConfiguration>"
        val server = FakeServer { req, _ -> if (req.method == "GET") ok(existing) else ok() }
        ops(server).addAbortIncompleteUploadsRule(bucket, 7)
        assertEquals(BucketSecurityXml.withAbortRule(existing, 7), server.requests.last().body)
        assertTrue(server.requests.last().body.startsWith(existing.substringBefore("</LifecycleConfiguration>")))

        val withRule = BucketSecurityXml.withAbortRule(existing, 7)!!
        val second = FakeServer { _, _ -> ok(withRule) }
        ops(second).addAbortIncompleteUploadsRule(bucket, 7)
        assertEquals(listOf("GET"), second.requests.map { it.request.method })
    }

    private fun uploadsPage(truncated: Boolean, nextKey: String?, nextId: String?, vararg uploads: Pair<String, String>) =
        "<ListMultipartUploadsResult><EncodingType>url</EncodingType><IsTruncated>$truncated</IsTruncated>" +
            "<NextKeyMarker>${nextKey.orEmpty()}</NextKeyMarker><NextUploadIdMarker>${nextId.orEmpty()}</NextUploadIdMarker>" +
            uploads.joinToString("") { (k, id) ->
                "<Upload><Key>$k</Key><UploadId>$id</UploadId><Initiated>2024-12-0${id.last()}T00:00:00.000Z</Initiated></Upload>"
            } + "</ListMultipartUploadsResult>"

    @Test
    fun countIncompleteUploads_pagesWithMarkersAndStopsAtLimit() = runTest {
        val server = FakeServer { req, _ ->
            when (req.url.queryParameter("key-marker")) {
                null -> ok(uploadsPage(true, "b", "U2", "a" to "U1", "b" to "U2"))
                "b" -> ok(uploadsPage(true, "d", "U4", "c" to "U3", "d" to "U4"))
                else -> ok(uploadsPage(false, null, null, "e" to "U5"))
            }
        }
        val all = ops(server).countIncompleteUploads(bucket, scanLimit = 1000)
        assertEquals(5, all.count)
        assertFalse(all.truncated)
        assertEquals(1_733_011_200_000L, all.oldestInitiatedMillis) // 2024-12-01
        val first = server.requests[0].request.url
        assertEquals("1000", first.queryParameter("max-uploads"))
        assertEquals("url", first.queryParameter("encoding-type"))
        assertTrue(first.query!!.split('&').contains("uploads"))
        val second = server.requests[1].request.url
        assertEquals("b", second.queryParameter("key-marker"))
        assertEquals("U2", second.queryParameter("upload-id-marker"))

        val limited = FakeServer { req, _ ->
            if (req.url.queryParameter("key-marker") == null) ok(uploadsPage(true, "b", "U2", "a" to "U1", "b" to "U2"))
            else ok(uploadsPage(true, "d", "U4", "c" to "U3"))
        }
        val capped = ops(limited).countIncompleteUploads(bucket, scanLimit = 3)
        assertEquals(3, capped.count)
        assertTrue(capped.truncated)
        assertEquals(3, capped.scanLimit)
        assertEquals("1", limited.requests[1].request.url.queryParameter("max-uploads"))
    }

    @Test
    fun abortIncompleteUploads_deletesEachAndIgnoresNoSuchUpload() = runTest {
        val server = FakeServer { req, _ ->
            when {
                req.method == "DELETE" && req.url.queryParameter("uploadId") == "U2" ->
                    status(404, "<Error><Code>NoSuchUpload</Code></Error>")
                req.method == "DELETE" -> status(204)
                req.url.queryParameter("key-marker") == null -> ok(uploadsPage(true, "dir%2Fb", "U2", "a%20x" to "U1", "dir%2Fb" to "U2"))
                else -> ok(uploadsPage(false, null, null, "c" to "U3"))
            }
        }
        assertEquals(2, ops(server).abortIncompleteUploads(bucket))
        val deletes = server.requests.filter { it.request.method == "DELETE" }.map { it.request.url }
        assertEquals(setOf("/a%20x", "/dir/b", "/c"), deletes.map { it.encodedPath }.toSet())
        assertEquals("dir/b", server.requests.first { it.request.url.queryParameter("key-marker") != null }.request.url.queryParameter("key-marker"))
    }

    @Test
    fun abortIncompleteUploads_deniedCarriesAbortAction() = runTest {
        val server = FakeServer { req, _ ->
            if (req.method == "DELETE") status(403, "<Error><Code>AccessDenied</Code><Message>denied</Message></Error>")
            else ok(uploadsPage(false, null, null, "a" to "U1"))
        }
        try {
            ops(server).abortIncompleteUploads(bucket)
            fail()
        } catch (e: OssException) {
            assertEquals(OssErrorKind.AccessDenied, e.kind)
            assertEquals("oss:AbortMultipartUpload", e.deniedAction)
        }
    }
}
