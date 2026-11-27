package condominio

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

private val random = SecureRandom()
private val hex = HexFormat.of()
private const val PASSWORD_ROUNDS = 600_000

internal fun newToken(): String = hex.formatHex(ByteArray(32).also(random::nextBytes))

internal fun tokenHash(token: String): String =
    hex.formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)))

private fun derive(password: String, salt: ByteArray): ByteArray {
    val spec = PBEKeySpec(password.toCharArray(), salt, PASSWORD_ROUNDS, 256)
    return try {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } finally {
        spec.clearPassword()
    }
}

internal fun passwordHash(password: String): String {
    val salt = ByteArray(16).also(random::nextBytes)
    return hex.formatHex(salt) + ":" + hex.formatHex(derive(password, salt))
}

internal fun matchesPassword(password: String, stored: String): Boolean {
    val (salt, hash) = stored.split(":", limit = 2)
    return MessageDigest.isEqual(hex.parseHex(hash), derive(password, hex.parseHex(salt)))
}
