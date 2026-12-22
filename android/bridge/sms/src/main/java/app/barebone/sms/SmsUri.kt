package app.barebone.sms

import java.net.URLDecoder

/** The recipient and text of an `sms:`, `smsto:`, `mms:` or `mmsto:` link. */
data class SmsUri(val to: String, val body: String?) {
    companion object {
        /**
         * Reads the encoded part after the scheme, such as `+15551234567?body=Hi%20there`. These links have no `//`,
         * so Android's `Uri.getQueryParameter` throws on them. A `+` is a plus sign, not a space (RFC 5724).
         */
        fun parse(encoded: String): SmsUri {
            val query = encoded.substringAfter('?', "")
            val body = query.split('&').firstOrNull { it.substringBefore('=').equals("body", ignoreCase = true) }
            return SmsUri(
                to = decode(encoded.substringBefore('?').removePrefix("//")),
                body = body?.let { decode(it.substringAfter('=', "")) },
            )
        }

        private fun decode(s: String): String =
            runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
    }
}
