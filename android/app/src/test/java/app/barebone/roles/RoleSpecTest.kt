package app.barebone.roles

import app.barebone.catalog.Capability
import app.barebone.catalog.Risk
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleSpecTest {
    @Test
    fun browserUrlAcceptsHttpAndHttps() {
        for (good in listOf(
            "https://example.com",
            "http://example.com/a?b=c#d",
            "HTTPS://Example.com/",
            "https://user@example.com:8443/path",
            "http://[::1]/",
        )) {
            assertTrue(good, RoleSpec.validBrowserUrl(good))
        }
    }

    @Test
    fun browserUrlRejectsEverythingElse() {
        for (bad in listOf(
            null,
            "",
            "ftp://example.com",
            "javascript:alert(1)",
            "intent://x#Intent;end",
            "file:///sdcard/a.html",
            "content://x/y",
            "https:example.com",
            "https://",
            "https:///path",
            "https://exa mple.com",
            "https://example.com/\n",
            "https://example.com/\u0000",
            "https://example.com/\u007f",
            "web+barebone:x",
            "example.com",
        )) {
            assertFalse("$bad", RoleSpec.validBrowserUrl(bad))
        }
    }

    @Test
    fun browserUrlIsCappedAtEightKib() {
        val base = "https://example.com/"
        assertTrue(RoleSpec.validBrowserUrl(base + "a".repeat(RoleSpec.MAX_URL - base.length)))
        assertFalse(RoleSpec.validBrowserUrl(base + "a".repeat(RoleSpec.MAX_URL - base.length + 1)))
        assertEquals(8192, RoleSpec.MAX_URL)
    }

    @Test
    fun browserPayloadIsUrlData() {
        val obj = Json.parseToJsonElement(RoleSpec.browserPayload("https://example.com/x")).jsonObject
        assertEquals("url", obj["type"]!!.jsonPrimitive.content)
        assertEquals("https://example.com/x", obj["url"]!!.jsonPrimitive.content)
        assertTrue(obj["items"]!!.jsonArray.isEmpty())
    }

    @Test
    fun componentsFollowHeldGroups() {
        assertEquals(setOf(RoleComponent.BROWSER_VIEW), RoleSpec.enabledComponents(emptySet()))
        assertEquals(setOf(RoleComponent.BROWSER_VIEW), RoleSpec.enabledComponents(setOf("role-browser")))
        assertEquals(
            setOf(
                RoleComponent.BROWSER_VIEW,
                RoleComponent.ASSIST_SERVICE,
                RoleComponent.ASSIST_SESSION,
                RoleComponent.ASSIST_RECOGNIZER,
                RoleComponent.ASSIST_ENTRY,
            ),
            RoleSpec.enabledComponents(setOf("role-assistant")),
        )
        assertEquals(setOf(RoleComponent.WALLPAPER_SERVICE, RoleComponent.BROWSER_VIEW), RoleSpec.enabledComponents(setOf("role-wallpaper")))
    }

    @Test
    fun everyRoleComponentBelongsToAnExclusiveSpecialCapability() {
        // [RoleComponent.available]: the keyboard, call screening and payment components exist only in the full build.
        for (component in RoleComponent.available) {
            assertEquals(Risk.SPECIAL, component.cap.risk)
            assertTrue(component.name, component.cap.exclusiveGroup != null)
            assertEquals(component, RoleComponent.forClassName(component.className))
        }
        assertEquals(null, RoleComponent.forClassName("app.barebone.ui.roles.RoleEntryActivity"))
        assertEquals(Capability.ROLE_BROWSER, RoleComponent.BROWSER_VIEW.cap)
    }

    @Test
    fun recognizerNeverPicksTheLauncherItself() {
        val self = "app.barebone.debug"
        assertEquals(null, RoleSpec.pickRecognizer(emptyList(), self))
        assertEquals(null, RoleSpec.pickRecognizer(listOf("$self/app.barebone.assist.BareboneRecognitionService"), self))
        assertEquals(
            "org.vosk/org.vosk.Service",
            RoleSpec.pickRecognizer(listOf("$self/app.barebone.assist.BareboneRecognitionService", "org.vosk/org.vosk.Service"), self),
        )
    }

    @Test
    fun recognizerPrefersKnownOnesThenName() {
        val self = "app.barebone"
        val list = listOf(
            "zz.other/zz.other.R",
            "com.google.android.tts/com.google.android.tts.R",
            "aa.first/aa.first.R",
            "com.google.android.googlequicksearchbox/com.google.android.voicesearch.R",
            "broken-without-slash",
        )
        assertEquals("com.google.android.googlequicksearchbox/com.google.android.voicesearch.R", RoleSpec.pickRecognizer(list, self))
        assertEquals("aa.first/aa.first.R", RoleSpec.pickRecognizer(listOf("zz.other/zz.other.R", "aa.first/aa.first.R"), self))
    }

    @Test
    fun assistEventCarriesOnlyItsSource() {
        assertEquals("android.role.assistant.invoked", RoleSpec.ASSIST_EVENT)
        for (source in listOf("assist-gesture", "intent")) {
            val payload = Json.parseToJsonElement(RoleSpec.assistPayload(source)).jsonObject
            assertEquals(setOf("source"), payload.keys)
            assertEquals(source, payload["source"]!!.jsonPrimitive.content)
        }
        assertTrue(runCatching { RoleSpec.assistPayload("screen") }.isFailure)
    }

    @Test
    fun wallpaperServiceIsDisabledUntilAHolderExists() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val service = manifest.substringAfter("android:name=\".wallpaper.BareboneWallpaperService\"").substringBefore("</service>")
        assertTrue("android:enabled=\"false\"" in service)
        assertTrue("android.permission.BIND_WALLPAPER" in service)
        assertEquals(Capability.WALLPAPER, RoleComponent.WALLPAPER_SERVICE.cap)
        assertEquals("app.barebone.wallpaper.BareboneWallpaperService", RoleComponent.WALLPAPER_SERVICE.className)
    }
}
