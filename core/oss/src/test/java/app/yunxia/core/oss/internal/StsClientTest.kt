package app.yunxia.core.oss.internal

import app.yunxia.core.oss.CallerIdentity
import app.yunxia.core.oss.IdentityType
import app.yunxia.core.oss.OssErrorKind
import app.yunxia.core.oss.OssException
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections

class StsClientTest {

    /**
     * Worked DescribeRegions example from Aliyun's RPC signature documentation
     * (https://help.aliyun.com/zh/sdk/product-overview/rpc-mechanism): AccessKeyId "testid",
     * secret "testsecret".
     */
    @Test
    fun rpcSignature_matchesDocumentedExample() {
        val params = mapOf(
            "Timestamp" to "2016-02-23T12:46:24Z",
            "Format" to "XML",
            "AccessKeyId" to "testid",
            "Action" to "DescribeRegions",
            "SignatureMethod" to "HMAC-SHA1",
            "SignatureNonce" to "3ee8c1b8-83d3-44af-a94f-4e0ad82fd6cf",
            "Version" to "2014-05-26",
            "SignatureVersion" to "1.0",
        )
        val sts = AliyunRpcSigner.stringToSign("GET", params)
        assertEquals(
            "GET&%2F&AccessKeyId%3Dtestid%26Action%3DDescribeRegions%26Format%3DXML%26SignatureMethod%3DHMAC-SHA1" +
                "%26SignatureNonce%3D3ee8c1b8-83d3-44af-a94f-4e0ad82fd6cf%26SignatureVersion%3D1.0" +
                "%26Timestamp%3D2016-02-23T12%253A46%253A24Z%26Version%3D2014-05-26",
            sts,
        )
        assertEquals("OLeaidS1JvxuMvnyHOwuJ+uX5qY=", AliyunRpcSigner.signature("testsecret", sts))

        // signedParams adds the same common parameters and produces the same signature.
        val signed = AliyunRpcSigner.signedParams(
            "GET",
            mapOf("Format" to "XML", "Action" to "DescribeRegions", "Version" to "2014-05-26"),
            SigningCredentials("testid", "testsecret", null),
            nowMillis = 1_456_231_584_000L, // 2016-02-23T12:46:24Z
            nonce = "3ee8c1b8-83d3-44af-a94f-4e0ad82fd6cf",
        )
        assertEquals("OLeaidS1JvxuMvnyHOwuJ+uX5qY=", signed["Signature"])
    }

    @Test
    fun percentEncode_aliyunRules() {
        assertEquals("a%20b%2A~c%2B%2F%3D%E4%B8%AD-_.", AliyunRpcSigner.percentEncode("a b*~c+/=中-_."))
    }

    private class FakeServer(val handler: (Request, Int) -> Response.Builder) : Interceptor {
        val requests: MutableList<Request> = Collections.synchronizedList(ArrayList())
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            val index = synchronized(requests) { requests += req; requests.size - 1 }
            return handler(req, index).request(req).protocol(Protocol.HTTP_1_1).message("x").build()
        }
    }

    private fun json(code: Int, body: String, vararg headers: Pair<String, String>) =
        Response.Builder().code(code).body(body.toResponseBody()).also { b -> headers.forEach { (k, v) -> b.header(k, v) } }

    private val deviceNow = 1_733_197_460_000L // 2024-12-03T03:44:20Z

    private fun client(server: FakeServer, token: String? = "sts-token", clock: ClockSkew = ClockSkew(deviceClock = { deviceNow }), retries: Int = 0) =
        StsClient(
            okHttp = OkHttpClient.Builder().addInterceptor(server).build(),
            credentials = { SigningCredentials("LTAI5tTest", "secret", token) },
            clock = clock,
            maxRetries = retries,
            userAgent = "ua",
            nonce = { "nonce-1" },
        )

    @Test
    fun getCallerIdentity_signedRequestAndParsedRamUser() = runTest {
        val server = FakeServer { _, _ ->
            json(
                200,
                """{"IdentityType":"RAMUser","AccountId":"1234567890","RequestId":"R1","PrincipalId":"2033","UserId":"2033",""" +
                    """"Arn":"acs:ram::1234567890:user/alice"}""",
            )
        }
        val identity = client(server).getCallerIdentity()
        assertEquals(CallerIdentity(IdentityType.RamUser, "1234567890", "acs:ram::1234567890:user/alice"), identity)

        val url = server.requests.single().url
        assertEquals("sts.aliyuncs.com", url.host)
        assertEquals("GetCallerIdentity", url.queryParameter("Action"))
        assertEquals("2015-04-01", url.queryParameter("Version"))
        assertEquals("JSON", url.queryParameter("Format"))
        assertEquals("2024-12-03T03:44:20Z", url.queryParameter("Timestamp"))
        assertEquals("sts-token", url.queryParameter("SecurityToken"))
        assertEquals("nonce-1", url.queryParameter("SignatureNonce"))
        val params = url.queryParameterNames.filter { it != "Signature" }.associateWith { url.queryParameter(it)!! }
        assertEquals(
            AliyunRpcSigner.signature("secret", AliyunRpcSigner.stringToSign("GET", params)),
            url.queryParameter("Signature"),
        )
    }

    @Test
    fun getCallerIdentity_withoutTokenOmitsSecurityToken() = runTest {
        val server = FakeServer { _, _ -> json(200, """{"IdentityType":"Account","AccountId":"1","Arn":"acs:ram::1:root"}""") }
        assertEquals(IdentityType.RootAccount, client(server, token = null).getCallerIdentity().type)
        assertNull(server.requests.single().url.queryParameter("SecurityToken"))
    }

    @Test
    fun identityTypes_mapped() {
        assertEquals(IdentityType.RootAccount, StsClient.identityType("Account"))
        assertEquals(IdentityType.RamUser, StsClient.identityType("RAMUser"))
        assertEquals(IdentityType.AssumedRole, StsClient.identityType("AssumedRoleUser"))
        assertEquals(IdentityType.Unknown, StsClient.identityType("Federated"))
        assertEquals(IdentityType.Unknown, StsClient.identityType(null))
        val role = StsClient.parseCallerIdentity("""{"IdentityType":"AssumedRoleUser","AccountId":"9","RoleId":"3","Arn":""}""")
        assertEquals(CallerIdentity(IdentityType.AssumedRole, "9", null), role)
    }

    private suspend fun errorOf(status: Int, body: String): OssException {
        try {
            client(FakeServer { _, _ -> json(status, body) }).getCallerIdentity()
        } catch (e: OssException) {
            return e
        }
        fail("expected OssException")
        throw AssertionError()
    }

    @Test
    fun errors_mappedToKinds() = runTest {
        val notFound = errorOf(
            404,
            """{"RequestId":"RID-9","HostId":"sts.aliyuncs.com","Code":"InvalidAccessKeyId.NotFound","Message":"Specified access key is not found."}""",
        )
        assertEquals(OssErrorKind.InvalidAccessKey, notFound.kind)
        assertEquals("InvalidAccessKeyId.NotFound", notFound.code)
        assertEquals("RID-9", notFound.requestId)
        assertEquals(404, notFound.httpStatus)

        assertEquals(OssErrorKind.SignatureMismatch, errorOf(400, """{"Code":"SignatureDoesNotMatch","Message":"x"}""").kind)
        assertEquals(OssErrorKind.TokenExpired, errorOf(400, """{"Code":"SecurityToken.Expired","Message":"x"}""").kind)
        assertEquals(OssErrorKind.TokenExpired, errorOf(400, """{"Code":"InvalidSecurityToken.Expired","Message":"x"}""").kind)
        assertEquals(OssErrorKind.Server, errorOf(503, "<html>gateway</html>").kind)
        assertEquals(OssErrorKind.Unknown, errorOf(400, """{"Code":"MissingParameter","Message":"x"}""").kind)
    }

    @Test
    fun network_failureMapsToNetwork() = runTest {
        val server = FakeServer { _, _ -> throw java.net.UnknownHostException("sts.aliyuncs.com") }
        try {
            client(server).getCallerIdentity()
            fail()
        } catch (e: OssException) {
            assertEquals(OssErrorKind.Network, e.kind)
        }
    }

    @Test
    fun expiredTimestamp_learnsOffsetFromDateAndRetriesOnce() = runTest {
        val clock = ClockSkew(deviceClock = { deviceNow })
        val server = FakeServer { _, i ->
            if (i == 0) {
                json(400, """{"Code":"InvalidTimeStamp.Expired","Message":"Specified time stamp or date value is expired."}""", "Date" to "Tue, 03 Dec 2024 04:44:20 GMT")
            } else {
                json(200, """{"IdentityType":"RAMUser","AccountId":"1"}""")
            }
        }
        client(server, clock = clock).getCallerIdentity()
        assertEquals(3_600_000L, clock.offsetMillis)
        assertEquals(2, server.requests.size)
        assertEquals("2024-12-03T04:44:20Z", server.requests[1].url.queryParameter("Timestamp"))
    }

    @Test
    fun miniJson_handlesEscapesNestingAndRejectsGarbage() {
        val parsed = MiniJson.parseObject("""{ "a" : "x\"y\\z中\n", "n": -1.5e3, "b": [true, false, null, {"c": {}}], "e": [] }""")
        assertEquals("x\"y\\z中\n", parsed["a"])
        assertEquals("-1.5e3", parsed["n"])
        assertEquals(listOf(true, false, null, mapOf("c" to emptyMap<String, Any?>())), parsed["b"])
        for (bad in listOf("", "[]", "{", "{\"a\":}", "{\"a\":1} x")) {
            try {
                MiniJson.parseObject(bad)
                fail(bad)
            } catch (_: IllegalArgumentException) {
            }
        }
        try {
            StsClient.parseCallerIdentity("not json")
            fail()
        } catch (e: OssException) {
            assertTrue(e.message!!.contains("GetCallerIdentity"))
        }
    }
}
