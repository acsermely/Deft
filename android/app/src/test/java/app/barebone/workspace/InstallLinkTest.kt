package app.barebone.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.URLEncoder

class InstallLinkTest {
    private val site = "https://example.com/apps/notes/"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    @Test
    fun parsesFragmentForm() {
        assertEquals(site, InstallLink.source("https://deft.fyi/i#src=" + enc(site)))
    }

    @Test
    fun parsesFragmentFormWithTrailingSlash() {
        assertEquals(site, InstallLink.source("https://deft.fyi/i/#src=" + enc(site)))
    }

    @Test
    fun parsesQueryForm() {
        assertEquals(site, InstallLink.source("barebone://install?src=" + enc(site)))
    }

    @Test
    fun rejectsMissingSrc() {
        assertThrows(IllegalArgumentException::class.java) { InstallLink.source("https://deft.fyi/i") }
        assertThrows(IllegalArgumentException::class.java) { InstallLink.source("barebone://install?other=1") }
    }

    @Test
    fun rejectsHttpSource() {
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.source("https://deft.fyi/i#src=" + enc("http://example.com/apps/notes/"))
        }
    }

    @Test
    fun rejectsUserinfo() {
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.requireSafeUrl("https://user:pw@example.com/apps/notes/")
        }
    }

    @Test
    fun rejectsIpLiterals() {
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.requireSafeUrl("https://192.168.1.5/apps/notes/")
        }
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.requireSafeUrl("https://[::1]/apps/notes/")
        }
    }

    @Test
    fun rejectsLocalHostsUnlessAllowed() {
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.requireSafeUrl("https://localhost/apps/notes/")
        }
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.requireSafeUrl("https://printer.local/apps/notes/")
        }
        InstallLink.requireSafeUrl("http://localhost:8080/apps/notes/", allowLocalHttp = true)
    }

    @Test
    fun allowsEmulatorHostWithLocalHttp() {
        val url = "http://10.0.2.2:8080/apps/notes/"
        assertEquals(url, InstallLink.source("barebone://install?src=" + enc(url), allowLocalHttp = true))
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.source("barebone://install?src=" + enc(url))
        }
    }

    @Test
    fun rejectsOversizeLink() {
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.source("https://deft.fyi/i#src=" + "a".repeat(InstallLink.MAX_URL))
        }
    }

    @Test
    fun recognisesOnlyExplicitInstallLinksAsInstallLinks() {
        org.junit.Assert.assertTrue(InstallLink.isInstallLink("https://deft.fyi/i#src=${enc(site)}"))
        org.junit.Assert.assertTrue(InstallLink.isInstallLink("https://DEFT.fyi/i/#src=${enc(site)}"))
        org.junit.Assert.assertFalse(InstallLink.isInstallLink(site))
        org.junit.Assert.assertFalse(InstallLink.isInstallLink("https://deft.fyi/"))
        org.junit.Assert.assertFalse(InstallLink.isInstallLink("http://deft.fyi/i#src=${enc(site)}"))
        org.junit.Assert.assertFalse(InstallLink.isInstallLink("https://deft.fyi.example.com/i#src=x"))
        org.junit.Assert.assertFalse(InstallLink.isInstallLink("not a link at all"))
    }
}
