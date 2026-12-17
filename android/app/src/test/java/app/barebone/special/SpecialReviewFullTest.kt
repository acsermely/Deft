package app.barebone.special

import app.barebone.catalog.Capability
import app.barebone.catalog.GrantLevel
import app.barebone.catalog.Risk
import app.barebone.special.SpecialReview.Action
import app.barebone.special.SpecialReview.DAY_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of SpecialReviewTest about capabilities only the full build has. */
class SpecialReviewFullTest {
    private val t0 = 1_700_000_000_000L

    @Test
    fun imeWarningSaysTheAppSeesWhatYouType() {
        // Plain words: everything typed, the password exception, and the app being typed in.
        val warning = Capability.IME.warning
        assertTrue("sees everything you type" in warning)
        assertTrue("Password fields are the exception" in warning)
        assertTrue("which app you are typing in" in warning)
    }

    @Test
    fun paymentWarningSaysTappingMayPay() {
        // Plain words: a card at payment terminals, tapping may pay, one app, how to undo it.
        val cap = Capability.NFC_HCE_PAYMENT
        assertTrue("act as a contactless card at payment terminals" in cap.warning)
        assertTrue("tapping your phone may pay with it" in cap.warning)
        assertTrue("Only one app at a time" in cap.warning)
        assertTrue("Contactless payments" in cap.warning)
        assertEquals(SystemAccess.PAYMENT_DEFAULT, SystemAccess.forCapability(cap))
        assertTrue(SystemAccess.PAYMENT_DEFAULT.asksInPlace)
    }

    @Test
    fun callScreeningWarningSaysWhatTheAppCanDo() {
        // Plain words: who calls, silent rejection, the number rule, the 4 seconds, emergency calls.
        val warning = Capability.CALLS_SCREEN.warning
        assertTrue("sees who calls you" in warning)
        assertTrue("silently reject calls" in warning)
        assertTrue("contacts or call log" in warning)
        assertTrue("4 seconds" in warning)
        assertTrue("Emergency calls are never sent to it" in warning)
    }
}
