package app.shilex.android.data

import java.security.MessageDigest

/**
 * Verifies the real developer password without storing plaintext anywhere in source or prefs.
 * Input is hashed with MD5 and compared in constant time against the configured digest.
 */
object DeveloperAuth {
    internal const val DEVELOPER_PASSWORD_MD5 = "3734b20bee6db9a694c1067b09453c3e"

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val hex = (byte.toInt() and 0xFF).toString(16)
                if (hex.length == 1) append('0')
                append(hex)
            }
        }
    }

    fun verifyPassword(input: String): Boolean {
        if (input.isEmpty()) return false
        val actual = md5Hex(input).toByteArray(Charsets.US_ASCII)
        val expected = DEVELOPER_PASSWORD_MD5.toByteArray(Charsets.US_ASCII)
        return MessageDigest.isEqual(actual, expected)
    }
}
