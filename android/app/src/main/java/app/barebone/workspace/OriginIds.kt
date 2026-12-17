package app.barebone.workspace

import java.security.SecureRandom

/**
 * Origin ids for apps served at `https://<origin-id>.app.barebone.internal`.
 *
 * The slug is the human name; the origin id is not. It decides the app's origin, storage and
 * WebView profile, so it is fixed once per app row and never chosen by the app: [LENGTH] random
 * base32 characters.
 */
object OriginIds {
    const val LENGTH = 20
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"
    private val random = SecureRandom()

    fun local(): String = String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })

    fun isValid(value: String): Boolean = value.length == LENGTH && value.all { it in ALPHABET }
}
