package app.barebone.ui.consent

import app.barebone.catalog.Capability
import app.barebone.catalog.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ConsentTextTest {
    @Test
    fun replacesLineNamesTheHolderAndTheGroup() {
        assertEquals("This replaces Wallet as your NFC card app.", ConsentText.replacesHolder("Wallet", "nfc.hce"))
    }

    @Test
    fun everyGroupTheConsentScreenCanGrantHasAPlainLabel() {
        val groups = Capability.entries.filter { it.risk != Risk.SPECIAL }.mapNotNull { it.exclusiveGroup }.toSet()
        for (g in groups) assertNotEquals(g, g, ConsentText.groupLabel(g))
    }
}
