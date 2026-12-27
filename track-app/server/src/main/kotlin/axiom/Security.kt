package axiom

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Passwords: PBKDF2 with SHA-256, a random salt each, and enough rounds to make guessing slow. Stored as rounds:salt:hash. */
object Passwords {
    private const val ROUNDS = 210_000
    private val random = SecureRandom()

    fun hash(password: String, salt: ByteArray = ByteArray(16).also(random::nextBytes), rounds: Int = ROUNDS): String {
        val key =
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(password.toCharArray(), salt, rounds, 256))
                .encoded
        val b = Base64.getEncoder()
        return "$rounds:${b.encodeToString(salt)}:${b.encodeToString(key)}"
    }

    fun check(password: String, stored: String): Boolean {
        val (r, s, h) = stored.split(":").takeIf { it.size == 3 } ?: return false
        val again = hash(password, Base64.getDecoder().decode(s), r.toInt()).substringAfterLast(":")
        return java.security.MessageDigest.isEqual(again.toByteArray(), h.toByteArray())
    }
}

/** Short codes people can read out or type: no 0/O or 1/I. */
object Codes {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val random = SecureRandom()

    fun next(length: Int = 6) = String(CharArray(length) { ALPHABET[random.nextInt(ALPHABET.length)] })
}
