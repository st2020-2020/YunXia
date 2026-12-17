package app.yunxia.core.oss.internal

/**
 * Minimal JSON reader for small API responses (STS). Objects become [Map], arrays [List], strings
 * [String], numbers their literal text as [String], true/false [Boolean], null null.
 * Pure Kotlin so it behaves the same on Android and in JVM unit tests (where org.json is a stub).
 */
internal class MiniJson private constructor(private val s: String) {
    private var i = 0

    companion object {
        /** Parses a JSON object; throws [IllegalArgumentException] when [text] is not one. */
        fun parseObject(text: String): Map<String, Any?> {
            val p = MiniJson(text)
            p.skipWs()
            val value = p.readValue()
            p.skipWs()
            require(p.i == p.s.length) { "Trailing characters at ${p.i}" }
            require(value is Map<*, *>) { "Not a JSON object" }
            @Suppress("UNCHECKED_CAST")
            return value as Map<String, Any?>
        }
    }

    private fun fail(what: String): Nothing = throw IllegalArgumentException("Bad JSON at $i: $what")

    private fun skipWs() {
        while (i < s.length && s[i].isWhitespace()) i++
    }

    private fun expect(c: Char) {
        if (i >= s.length || s[i] != c) fail("expected '$c'")
        i++
    }

    private fun readValue(): Any? {
        if (i >= s.length) fail("unexpected end")
        return when (val c = s[i]) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (c == '-' || c.isDigit()) readNumber() else fail("unexpected '$c'")
        }
    }

    private fun literal(word: String, value: Any?): Any? {
        if (!s.startsWith(word, i)) fail("expected $word")
        i += word.length
        return value
    }

    private fun readNumber(): String {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(start, i)
    }

    private fun readObject(): Map<String, Any?> {
        expect('{')
        val out = LinkedHashMap<String, Any?>()
        skipWs()
        if (i < s.length && s[i] == '}') {
            i++
            return out
        }
        while (true) {
            skipWs()
            val key = readString()
            skipWs()
            expect(':')
            skipWs()
            out[key] = readValue()
            skipWs()
            if (i < s.length && s[i] == ',') {
                i++
                continue
            }
            expect('}')
            return out
        }
    }

    private fun readArray(): List<Any?> {
        expect('[')
        val out = ArrayList<Any?>()
        skipWs()
        if (i < s.length && s[i] == ']') {
            i++
            return out
        }
        while (true) {
            skipWs()
            out += readValue()
            skipWs()
            if (i < s.length && s[i] == ',') {
                i++
                continue
            }
            expect(']')
            return out
        }
    }

    private fun readString(): String {
        expect('"')
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) fail("unterminated string")
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (i >= s.length) fail("bad escape")
                    when (val e = s[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > s.length) fail("bad unicode escape")
                            sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail("bad unicode escape"))
                            i += 4
                        }
                        else -> fail("bad escape '\\$e'")
                    }
                }
                else -> sb.append(c)
            }
        }
    }
}
