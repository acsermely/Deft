package app.barebone.bluetooth

/**
 * The Client Characteristic Configuration descriptor (0x2902) a central writes to subscribe. Its first byte says
 * which: bit 0 notifications, bit 1 indications, 0 off. No Android, so it is unit-tested.
 */
object BleCccd {
    /** "notify", "indicate", or null for unsubscribed (or a value too short to read). */
    fun mode(value: ByteArray?): String? {
        val first = value?.firstOrNull()?.toInt() ?: return null
        return when {
            first and 0x02 != 0 -> "indicate"
            first and 0x01 != 0 -> "notify"
            else -> null
        }
    }
}
