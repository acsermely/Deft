package app.barebone.sms

import org.junit.Assert.assertEquals
import org.junit.Test

class SmsUriTest {
    @Test
    fun recipientAndText() {
        assertEquals(SmsUri("+15551234567", null), SmsUri.parse("+15551234567"))
        assertEquals(SmsUri("+15551234567", "Hi there & more"), SmsUri.parse("%2B15551234567?body=Hi%20there%20%26%20more"))
        assertEquals(SmsUri("123", "a+b"), SmsUri.parse("//123?x=1&body=a+b"))
    }

    @Test
    fun oddLinksDoNotThrow() {
        assertEquals(SmsUri("", null), SmsUri.parse(""))
        assertEquals(SmsUri("123", "100%"), SmsUri.parse("123?body=100%"))
        assertEquals(SmsUri("123", ""), SmsUri.parse("123?body"))
    }
}
