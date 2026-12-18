package app.yunxia.core.crypto

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.DateTimeException
import java.time.LocalDate

/**
 * rclone's file name encoding: RFC 4648 base32 with the "extended hex" alphabet, lower case, no padding.
 * Decoding accepts either case (rclone upper-cases before decoding) and, like Go's non-strict decoder,
 * ignores the unused low bits of the last character.
 */
internal object Base32Hex {
    private const val ALPHABET = "0123456789abcdefghijklmnopqrstuv"

    fun encode(src: ByteArray): String {
        val out = StringBuilder((src.size * 8 + 4) / 5)
        var buffer = 0
        var bits = 0
        for (b in src) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                out.append(ALPHABET[(buffer ushr (bits - 5)) and 0x1F])
                bits -= 5
            }
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 0x1F])
        return out.toString()
    }

    /** Null on any character outside the alphabet, '=' anywhere, or an impossible length (1, 3 or 6 mod 8). */
    fun decode(s: String): ByteArray? {
        when (s.length % 8) {
            1, 3, 6 -> return null
        }
        val out = ByteArray(s.length * 5 / 8)
        var buffer = 0
        var bits = 0
        var n = 0
        for (ch in s) {
            val v = when (ch) {
                in '0'..'9' -> ch - '0'
                in 'a'..'v' -> ch - 'a' + 10
                in 'A'..'V' -> ch - 'A' + 10
                else -> return null
            }
            buffer = ((buffer shl 5) or v) and 0xFFFF
            bits += 5
            if (bits >= 8) {
                out[n++] = (buffer ushr (bits - 8)).toByte()
                bits -= 8
            }
        }
        return if (n == out.size) out else out.copyOf(n)
    }
}

/** PKCS#7 padding as in rclone's `backend/crypt/pkcs7`. */
internal object Pkcs7 {
    fun pad(n: Int, buf: ByteArray): ByteArray {
        val padding = n - buf.size % n
        return buf.copyOf(buf.size + padding).also { it.fill(padding.toByte(), buf.size, it.size) }
    }

    /** Null when the padding is malformed. */
    fun unpad(n: Int, buf: ByteArray): ByteArray? {
        if (buf.isEmpty() || buf.size % n != 0) return null
        val padding = buf.last().toInt() and 0xFF
        if (padding == 0 || padding > n) return null
        for (i in 1..padding) if (buf[buf.size - i].toInt() and 0xFF != padding) return null
        return buf.copyOf(buf.size - padding)
    }
}

/**
 * rclone's `lib/version`: a file name like `photo-v2001-02-03-040506-123.jpg` carries a timestamp version
 * (used by `--b2-versions` and friends). rclone keeps that suffix in plain text when encrypting *file* names
 * and encrypts only `photo.jpg`, so to map such names to the same object keys we have to do the same.
 */
internal object NameVersion {
    private const val FORMAT_LENGTH = 23 // "-v2006-01-02-150405.000"
    private val REGEX = Regex("-v\\d{4}-\\d{2}-\\d{2}-\\d{6}-\\d{3}\\z")

    /** Go's `path.Ext` + rclone's swap for dot-files: `base + ext == name`. */
    private fun splitExt(name: String): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        if (dot < 0) return name to ""
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        return if (base.isEmpty()) ext to "" else base to ext
    }

    fun matches(name: String): Boolean = REGEX.containsMatchIn(splitExt(name).first)

    /**
     * Splits off a valid version: returns (name without version, version string such as
     * "-v2001-02-03-040506-123"), or null when [name] has none or the timestamp is not a real date and time
     * (Go's `time.Parse` would fail, so rclone encrypts the whole name).
     */
    fun remove(name: String): Pair<String, String>? {
        if (!matches(name)) return null
        val (base, ext) = splitExt(name)
        if (base.length < FORMAT_LENGTH) return null
        val start = base.length - FORMAT_LENGTH
        val v = base.substring(start) // -vYYYY-MM-DD-HHMMSS-mmm
        val year = v.substring(2, 6).toInt()
        val month = v.substring(7, 9).toInt()
        val day = v.substring(10, 12).toInt()
        val hour = v.substring(13, 15).toInt()
        val minute = v.substring(15, 17).toInt()
        val second = v.substring(17, 19).toInt()
        if (hour > 23 || minute > 59 || second > 59) return null
        try {
            LocalDate.of(year, month, day)
        } catch (_: DateTimeException) {
            return null
        }
        return (base.substring(0, start) + ext) to v
    }

    /** Inverse of [remove]: inserts [version] before the extension of [name]. */
    fun add(name: String, version: String): String {
        val (base, ext) = splitExt(name)
        return base + version + ext
    }
}

/** Strict UTF-8 decoding: rclone names are UTF-8, and replacement characters would not round-trip. */
internal fun ByteArray.decodeUtf8OrNull(): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(this))
        .toString()
} catch (_: CharacterCodingException) {
    null
}
