package app.barebone.ui.setup

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkClaimersTest {
    private val hosts = mapOf("www.youtube.com" to LinkClaimers.VERIFIED, "m.youtube.com" to LinkClaimers.SELECTED, "youtu.be" to 0)

    @Test
    fun verifiedAndSelectedDomainsCount() {
        assertEquals(listOf("m.youtube.com", "www.youtube.com"), LinkClaimers.claimedDomains(hosts, linkHandlingAllowed = true))
    }

    @Test
    fun nothingWhenLinkHandlingIsOff() {
        assertEquals(emptyList<String>(), LinkClaimers.claimedDomains(hosts, linkHandlingAllowed = false))
    }

    @Test
    fun capsTheList() {
        assertEquals(1, LinkClaimers.claimedDomains(hosts, true, limit = 1).size)
    }
}
