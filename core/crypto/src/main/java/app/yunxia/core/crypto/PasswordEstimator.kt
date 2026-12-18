package app.yunxia.core.crypto

import kotlin.math.abs
import kotlin.math.ln

/**
 * Deliberately conservative strength estimate for vault passwords. Losing a vault password loses the data, and
 * scrypt N=16384 is a fixed, fairly cheap KDF, so we would rather call a good password "Fair" than let a guessable
 * one through. Not a full zxcvbn: it rejects the patterns people actually use (common passwords with digits or
 * leetspeak around them, keyboard walks, repeats, sequences, years) and estimates the rest per character.
 */
internal object PasswordEstimator {
    private const val COMMON_WORD_BITS = 10.0
    private const val YEAR_BITS = 7.0
    private const val PATTERN_CHAR_BITS = 1.0
    private const val KEYBOARD_CHAR_BITS = 2.0
    private const val SINGLE_CLASS_FACTOR = 0.75
    private const val MAX_ANALYSED = 256
    private const val MIN_WORD_RUN = 4
    /** ~log2 of a 20 000-word dictionary plus a bit for capitalisation. */
    private const val WORD_BITS = 15.0

    /**
     * Some of the most used passwords and password stems (international top lists plus common Chinese
     * pinyin / number idioms), lower case. Matched against the whole password after stripping digits and
     * symbols around it and undoing leetspeak, and as substrings when 4+ characters long.
     */
    private val COMMON: Set<String> = """
        123456 123456789 12345678 1234567 12345 1234567890 123123 111111 000000 654321 666666 888888 112233
        121212 123321 123654 159753 147258 147258369 987654321 1q2w3e 1q2w3e4r 1q2w3e4r5t 1qaz2wsx 2wsx3edc
        qazwsx qazwsxedc zaq12wsx qwerty qwertyuiop qwer1234 asdfgh asdfghjkl asdf1234 zxcvbn zxcvbnm abc123
        abcd1234 a123456 aa123456 qq123456 password passw0rd passwd pass1234 password1 iloveyou iloveu
        admin administrator root toor welcome letmein login master hello monkey dragon football baseball
        basketball soccer hockey superman batman spiderman starwars pokemon princess sunshine shadow
        michael jennifer jordan hunter killer trustno1 whatever freedom secret access charlie donald
        mustang ginger jessica liverpool chelsea arsenal computer internet google samsung apple iphone
        android windows microsoft linux ubuntu cookie cheese chocolate banana orange summer winter spring
        autumn flower lovely loveme mylove forever angel angels babygirl baby butterfly purple pepper
        tigger tiger lucky family friend friends daniel andrew thomas robert matthew ashley nicole
        michelle jessie hannah qwerty123 changeme default guest test test123 demo user username
        nothing private security system server database oracle mysql manager service support office
        company business money dollar bitcoin crypto wallet backup cloud oss aliyun alibaba taobao
        tencent weixin wechat baidu huawei xiaomi
        woaini woaini1314 wo520 520520 5201314 1314520 1314 aini iloveyou1314 woaiwojia zhangwei wangwei
        wangfang liwei lina zhangmin liuyang zhongguo china beijing shanghai shenzhen guangzhou
        nihao xiexie mima mimamima yunxia yunxiapassword
        """.trim().split(Regex("\\s+")).toSet()

    /** Common words long enough to be worth spotting inside a longer password. */
    private val COMMON_SUBSTRINGS: List<String> =
        COMMON.filter { it.length >= 4 && it.any(Char::isLetter) }.sortedByDescending { it.length }

    private val KEYBOARD_ROWS = listOf("1234567890-=", "!@#$%^&*()_+", "qwertyuiop[]", "asdfghjkl;'", "zxcvbnm,./")

    private val LEET = mapOf('@' to 'a', '4' to 'a', '0' to 'o', '1' to 'i', '!' to 'i', '3' to 'e', '$' to 's',
        '5' to 's', '7' to 't', '+' to 't', '9' to 'g', '8' to 'b')

    fun isCommon(password: String): Boolean {
        val lower = password.lowercase()
        // Two rounds of {strip digits/symbols around, undo leetspeak} catch "P@ssw0rd!", "password2024", ...
        val candidates = linkedSetOf(lower, lower.trim { !it.isLetterOrDigit() })
        repeat(2) {
            for (c in candidates.toList()) {
                candidates += c.trim { !it.isLetter() }
                candidates += deleet(c)
            }
        }
        if (candidates.any { it in COMMON }) return true
        // One character repeated, or a single run like "abcdefghijkl" / "987654321098".
        val cps = lower.codePoints().toArray()
        if (cps.distinct().size <= 2) return true
        if (cps.size > 1 && (1 until cps.size).all { abs(cps[it] - cps[it - 1]) == 1 || cps[it] == cps[it - 1] }) {
            return true
        }
        return false
    }

    fun estimateBits(password: String): Double {
        val cps = password.codePoints().limit(MAX_ANALYSED.toLong()).toArray()
        if (cps.isEmpty()) return 0.0
        var hasLower = false
        var upper = false
        var digit = false
        var symbol = false
        var other = false
        for (c in cps) {
            when {
                c in 'a'.code..'z'.code -> hasLower = true
                c in 'A'.code..'Z'.code -> upper = true
                c in '0'.code..'9'.code -> digit = true
                c < 0x80 -> symbol = true
                else -> other = true
            }
        }
        val pool = (if (hasLower) 26 else 0) + (if (upper) 26 else 0) + (if (digit) 10 else 0) +
            (if (symbol) 33 else 0) + (if (other) 100 else 0)
        val classes = listOf(hasLower, upper, digit, symbol, other).count { it }
        val perChar = ln(pool.toDouble()) / ln(2.0)

        // Characters inside a common word or a year cost a small flat amount instead of per-character bits.
        val covered = BooleanArray(cps.size)
        var bits = 0.0
        val text = String(cps, 0, cps.size)
        val lower = text.lowercase()
        val folded = deleet(lower)
        // Index-based matching needs one char per code point (no surrogates, no length-changing case mapping).
        val indexable = lower.length == cps.size
        if (indexable) {
            for (word in COMMON_SUBSTRINGS) {
                for (haystack in listOf(lower, folded)) {
                    var from = 0
                    while (true) {
                        val at = haystack.indexOf(word, from)
                        if (at < 0) break
                        if ((at until at + word.length).none { covered[it] }) {
                            for (k in at until at + word.length) covered[k] = true
                            bits += COMMON_WORD_BITS
                        }
                        from = at + 1
                    }
                }
            }
            Regex("(19|20)\\d\\d").findAll(text).forEach { m ->
                if (m.range.none { covered[it] }) {
                    m.range.forEach { covered[it] = true }
                    bits += YEAR_BITS
                }
            }
        }

        val cost = DoubleArray(cps.size)
        for (i in cps.indices) {
            if (covered[i]) continue
            val c = cps[i]
            cost[i] = when {
                i == 0 -> perChar
                c == cps[i - 1] -> PATTERN_CHAR_BITS
                isSequential(cps[i - 1], c) -> PATTERN_CHAR_BITS
                repeatsEarlierTrigram(cps, i) -> PATTERN_CHAR_BITS
                isKeyboardNeighbour(cps[i - 1], c) -> KEYBOARD_CHAR_BITS
                else -> perChar
            }
        }
        // A run of 4+ Latin letters (after undoing leetspeak) may well be a dictionary word: cap it at the
        // entropy of a word from a large dictionary, whatever its length. Passphrases are then rated by word
        // count, as they should be ("correct horse battery staple" is ~4 words, not 28 random characters).
        if (indexable) {
            var i = 0
            while (i < cps.size) {
                if (covered[i] || folded[i] !in 'a'..'z') { i++; continue }
                var j = i
                while (j < cps.size && !covered[j] && folded[j] in 'a'..'z') j++
                if (j - i >= MIN_WORD_RUN && isWordLike(folded, i, j)) {
                    var run = 0.0
                    for (k in i until j) run += cost[k]
                    if (run > WORD_BITS) {
                        for (k in i until j) cost[k] = 0.0
                        cost[i] = WORD_BITS
                    }
                }
                i = j
            }
        }
        bits += cost.sum()
        return if (classes == 1) bits * SINGLE_CLASS_FACTOR else bits
    }

    /**
     * Pronounceable enough to be a word: a vowel at least every four letters and no more than three consonants
     * in a row. Random letter strings ("kqtvzgwmrp") fail this and keep their per-character bits.
     */
    private fun isWordLike(s: String, from: Int, to: Int): Boolean {
        var vowels = 0
        var streak = 0
        for (k in from until to) {
            if (s[k] in "aeiouy") {
                vowels++
                streak = 0
            } else if (++streak > 3) {
                return false
            }
        }
        return vowels * 4 >= to - from
    }

    private fun deleet(s: String) = s.map { LEET[it] ?: it }.joinToString("")

    private fun isSequential(a: Int, b: Int): Boolean {
        if (abs(a - b) != 1) return false
        val la = Character.toLowerCase(a)
        val lb = Character.toLowerCase(b)
        return (la in 'a'.code..'z'.code && lb in 'a'.code..'z'.code) ||
            (la in '0'.code..'9'.code && lb in '0'.code..'9'.code)
    }

    /** "abcabc", "passpass": the three characters ending at [i] already appeared earlier. */
    private fun repeatsEarlierTrigram(cps: IntArray, i: Int): Boolean {
        if (i < 3) return false
        for (start in 0..i - 3) {
            if (cps[start] == cps[i - 2] && cps[start + 1] == cps[i - 1] && cps[start + 2] == cps[i]) return true
        }
        return false
    }

    private fun isKeyboardNeighbour(a: Int, b: Int): Boolean {
        val ca = Character.toLowerCase(a)
        val cb = Character.toLowerCase(b)
        if (ca > 0xFFFF || cb > 0xFFFF) return false
        for (row in KEYBOARD_ROWS) {
            val ia = row.indexOf(ca.toChar())
            if (ia < 0) continue
            val ib = row.indexOf(cb.toChar())
            if (ib >= 0 && abs(ia - ib) == 1) return true
        }
        return false
    }
}
