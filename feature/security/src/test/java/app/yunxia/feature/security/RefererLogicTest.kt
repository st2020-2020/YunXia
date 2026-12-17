package app.yunxia.feature.security

import app.yunxia.core.oss.RefererConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RefererLogicTest {
    private fun valid(raw: String, existing: List<String> = emptyList()): String =
        (parseRefererDomain(raw, existing) as DomainInput.Valid).domain

    private fun invalid(raw: String, existing: List<String> = emptyList()): String =
        (parseRefererDomain(raw, existing) as DomainInput.Invalid).reason

    @Test fun acceptsHostsWildcardsAndOptionalScheme() {
        assertEquals("www.example.com", valid("www.example.com"))
        assertEquals("*.example.com", valid("*.example.com"))
        assertEquals("https://blog.example.com", valid("https://blog.example.com"))
        assertEquals("http://localhost:8080", valid("http://localhost:8080"))
        assertEquals("localhost", valid("localhost"))
        assertEquals("192.168.1.1", valid("192.168.1.1"))
    }

    @Test fun normalizesCaseWhitespaceAndTrailingSlash() {
        assertEquals("www.example.com", valid("  WWW.Example.COM  "))
        assertEquals("https://example.com", valid("HTTPS://Example.com/"))
    }

    @Test fun rejectsEmptyAndSpaces() {
        assertEquals("请输入域名", invalid("   "))
        assertEquals("域名里不能有空格", invalid("a b.com"))
    }

    @Test fun rejectsPathsAndOtherSchemes() {
        assertEquals("只填域名，不要带路径", invalid("example.com/images"))
        assertEquals("只填域名，不要带路径", invalid("https://example.com/a?x=1"))
        assertEquals("只支持 http:// 或 https://", invalid("ftp://example.com"))
    }

    @Test fun rejectsMalformedHosts() {
        assertTrue(invalid("exa_mple.com").startsWith("域名格式不正确"))
        assertTrue(invalid("-bad.com").startsWith("域名格式不正确"))
        assertTrue(invalid("a..com").startsWith("域名格式不正确"))
        assertTrue(invalid("https://").startsWith("域名格式不正确"))
        assertTrue(invalid("www.*.com").startsWith("域名格式不正确"))
        assertTrue(invalid("*").startsWith("域名格式不正确"))
    }

    @Test fun wildcardNeedsFullDomain() {
        assertEquals("通配符需要写成 *.example.com 这样的完整域名", invalid("*.com"))
    }

    @Test fun rejectsBadPorts() {
        assertEquals("端口不正确", invalid("example.com:0"))
        assertEquals("端口不正确", invalid("example.com:99999"))
        assertEquals("端口不正确", invalid("example.com:"))
        assertEquals("端口不正确", invalid("example.com:80a"))
    }

    @Test fun rejectsDuplicatesCaseInsensitively() {
        assertEquals("这个域名已经添加过了", invalid("WWW.example.com", listOf("www.example.com")))
        // Same host with another scheme is a different whitelist entry.
        assertEquals("https://www.example.com", valid("https://www.example.com", listOf("www.example.com")))
    }

    @Test fun mergeKeepsUntouchedFields() {
        val current = RefererConfig(
            allowEmptyReferer = true, allowTruncateQueryString = false, truncatePath = true,
            referers = listOf("old.com"), blacklist = listOf("evil.com"),
        )
        val merged = mergeReferer(current, listOf("*.example.com", "b.com"), allowEmpty = false)
        assertEquals(listOf("*.example.com", "b.com"), merged.referers)
        assertEquals(false, merged.allowEmptyReferer)
        assertEquals(false, merged.allowTruncateQueryString)
        assertEquals(true, merged.truncatePath)
        assertEquals(listOf("evil.com"), merged.blacklist)
    }
}
