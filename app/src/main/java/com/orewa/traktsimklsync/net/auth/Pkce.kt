package com.orewa.traktsimklsync.net.auth

import java.security.MessageDigest
import java.security.SecureRandom

/** RFC 7636. Own base64url, because java.util.Base64 needs Android 8. */
object Pkce {
    private const val ABC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun base64Url(data: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in data) {
            buffer = ((buffer shl 8) or (b.toInt() and 0xFF)) and 0xFFFFFF
            bits += 8
            while (bits >= 6) {
                bits -= 6
                sb.append(ABC[(buffer shr bits) and 0x3F])
            }
        }
        if (bits > 0) sb.append(ABC[(buffer shl (6 - bits)) and 0x3F])
        return sb.toString()
    }

    fun random(): String = base64Url(ByteArray(32).also { SecureRandom().nextBytes(it) })

    fun challenge(verifier: String): String =
        base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
}
