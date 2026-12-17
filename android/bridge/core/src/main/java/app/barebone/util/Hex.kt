package app.barebone.util

private const val HEX_DIGITS = "0123456789abcdef"

/** Lowercase hex, two digits per byte (bytes read as unsigned). */
fun ByteArray.toHex(): String {
    val out = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xff
        out.append(HEX_DIGITS[v ushr 4]).append(HEX_DIGITS[v and 0x0f])
    }
    return out.toString()
}
