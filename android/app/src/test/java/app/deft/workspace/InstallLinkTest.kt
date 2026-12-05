package app.deft.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.URI
import java.net.URLEncoder

class InstallLinkTest {
    private val site = "https://example.com/apps/notes/"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    @Test
    fun parsesFragmentForm() {
        assertEquals(site, InstallLink.parse("https://deft.fyi/i#src=" + enc(site)))
    }

    @Test
    fun parsesFragmentFormWithTrailingSlash() {
        assertEquals(site, InstallLink.parse("https://deft.fyi/i/#src=" + enc(site)))
    }

    @Test
    fun parsesQueryForm() {
        assertEquals(site, InstallLink.parse("deft://install?src=" + enc(site)))
    }

    @Test
    fun addsTrailingSlashToSiteWithoutOne() {
        assertEquals(site, InstallLink.parse("deft://install?src=" + enc("https://example.com/apps/notes")))
    }

    @Test
    fun dropsFileNameQueryAndFragmentOfSource() {
        assertEquals(site, InstallLink.parse("deft://install?src=" + enc("https://example.com/apps/notes/index.html?x=1#y")))
        assertEquals(site, InstallLink.parse("https://deft.fyi/i#src=" + enc("https://example.com/apps/notes/index.html?x=1#y")))
    }

    @Test
    fun hostOnlySiteGetsRootBase() {
        assertEquals("https://example.com/", InstallLink.parse("https://deft.fyi/i#src=" + enc("https://example.com")))
    }

    @Test
    fun siteBaseDropsFileNameOnly() {
        assertEquals(URI("https://example.com/a/b/"), InstallLink.siteBase(URI("https://example.com/a/b/deft-package.json")))
        assertEquals(URI("https://example.com/a/b/"), InstallLink.siteBase(URI("https://example.com/a/b")))
        assertEquals(URI("https://example.com/"), InstallLink.siteBase(URI("https://example.com")))
    }

    @Test
    fun siteBaseResolvesDotSegments() {
        assertEquals(URI("https://example.com/b/"), InstallLink.siteBase(URI("https://example.com/a/../b/")))
        assertEquals(URI("https://example.com/b/"), InstallLink.siteBase(URI("https://example.com/a/./../b")))
        assertEquals("https://example.com/b/", InstallLink.parse("https://deft.fyi/i#src=" + enc("https://example.com/a/../b")))
        assertThrows(IllegalArgumentException::class.java) { InstallLink.siteBase(URI("https://example.com/../b/")) }
    }

    @Test
    fun rejectsMissingSrc() {
        assertThrows(IllegalArgumentException::class.java) { InstallLink.parse("https://deft.fyi/i") }
        assertThrows(IllegalArgumentException::class.java) { InstallLink.parse("deft://install?other=1") }
    }

    @Test
    fun rejectsWrongHost() {
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.parse("https://evil.fyi/i#src=" + enc(site))
        }
    }

    @Test
    fun rejectsHttpSource() {
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.parse("https://deft.fyi/i#src=" + enc("http://example.com/apps/notes/"))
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
        assertEquals(url, InstallLink.parse("deft://install?src=" + enc(url), allowLocalHttp = true))
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.parse("deft://install?src=" + enc(url))
        }
    }

    @Test
    fun rejectsOversizeLink() {
        assertThrows(IllegalArgumentException::class.java) {
            InstallLink.parse("https://deft.fyi/i#src=" + "a".repeat(InstallLink.MAX_URL))
        }
    }
}
