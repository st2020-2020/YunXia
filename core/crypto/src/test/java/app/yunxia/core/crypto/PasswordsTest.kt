package app.yunxia.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordsTest {
    @Test fun alphabetIsUnambiguous() {
        assertEquals(32, Passwords.ALPHABET.length)
        assertEquals(32, Passwords.ALPHABET.toSet().size)
        for (c in "01lo") assertTrue(c !in Passwords.ALPHABET)
        assertTrue(Passwords.ALPHABET.all { it in 'a'..'z' || it in '2'..'9' })
    }

    @Test fun generatedFormatUniquenessAndStrength() {
        val format = Regex("^[${Passwords.ALPHABET}]{4}(-[${Passwords.ALPHABET}]{4}){5}$")
        val seen = HashSet<String>()
        repeat(2000) {
            val p = Passwords.generate()
            assertTrue(p, format.matches(p))
            assertEquals(29, p.length)
            assertTrue(seen.add(p))
            assertEquals(p, PasswordStrength.Strong, Passwords.strength(p))
        }
        // Every symbol shows up: the generator draws from the whole alphabet.
        assertEquals(Passwords.ALPHABET.toSet(), seen.joinToString("").replace("-", "").toSet())
    }

    @Test fun saltFormat() {
        val salts = (1..500).map { Passwords.generateSalt() }
        assertTrue(salts.all { s -> s.length == 16 && s.all { it in Passwords.ALPHABET } })
        assertEquals(500, salts.toSet().size)
    }

    @Test fun weakPasswords() {
        val weak = listOf(
            "", "short", "Abc!2345678", // under 12 characters
            "123456789012", "aaaaaaaaaaaa", "abababababab", "abcdefghijklmnop", "987654321098",
            "password1234", "P@ssw0rd2024!", "Password123456", "qwertyuiop12", "1qaz2wsx3edc",
            "iloveyou2024", "woaini131452", "qwertyqwerty", "asdfghjkl;'z",
            "abcabcabcabcabc", "MyPassword2024!", "zhongguo1949!!", "dragondragon",
            "lowercaseonly", // single class, 13 chars
            "Tr0ub4dor&3x", // a leetspeak dictionary word plus three characters
        )
        for (p in weak) assertEquals(p, PasswordStrength.Weak, Passwords.strength(p))
    }

    @Test fun fairPasswords() {
        // Four dictionary words are ~60 bits: acceptable, not strong.
        for (p in listOf("kq7vz9wmrp2c", "MyCat-Rides-Bikes", "correct horse battery staple")) {
            assertEquals(p, PasswordStrength.Fair, Passwords.strength(p))
        }
    }

    @Test fun strongPasswords() {
        val strong = listOf(
            "x7#Kq9!vR2\$mZ4&pW8",
            "Yunxia-Vault-Blue-Kite-73-Moss",
            "云匣保险箱的密码要足够长才安全啊真的",
            "k7mq-x2fp-9wdn-a4ht-r8ze-j6cs",
            "Yunxia-Vault-Blue-Kite-73-Moss-Tea",
        )
        for (p in strong) assertEquals(p, PasswordStrength.Strong, Passwords.strength(p))
    }
}
