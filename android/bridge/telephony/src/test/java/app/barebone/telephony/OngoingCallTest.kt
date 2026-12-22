package app.barebone.telephony

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OngoingCallTest {
    @Test
    fun hangingUpNeverMeansTheCallThatRings() {
        assertEquals(1, OngoingCall.index(listOf(Call.STATE_RINGING, Call.STATE_ACTIVE)))
        assertEquals(1, OngoingCall.index(listOf(Call.STATE_RINGING, Call.STATE_HOLDING)))
        assertEquals(1, OngoingCall.index(listOf(Call.STATE_HOLDING, Call.STATE_ACTIVE)))
    }

    @Test
    fun resumingMeansTheHeldCall() {
        val first = listOf(Call.STATE_HOLDING) + OngoingCall.TALKING
        assertEquals(1, OngoingCall.index(listOf(Call.STATE_ACTIVE, Call.STATE_HOLDING), first))
    }

    @Test
    fun aRingingCallAloneIsStillTheOne() {
        assertEquals(0, OngoingCall.index(listOf(Call.STATE_RINGING)))
        assertNull(OngoingCall.index(emptyList()))
    }
}
