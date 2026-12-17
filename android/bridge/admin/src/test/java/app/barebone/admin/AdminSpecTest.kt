package app.barebone.admin

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminSpecTest {
    @Test
    fun lockIsLimitedToOnceEvery30Seconds() {
        val t = 1_700_000_000_000L
        assertTrue(AdminSpec.lockAllowed(null, t))
        assertFalse(AdminSpec.lockAllowed(t, t))
        assertFalse(AdminSpec.lockAllowed(t, t + 29_999))
        assertTrue(AdminSpec.lockAllowed(t, t + 30_000))
        assertTrue("clock went back", AdminSpec.lockAllowed(t, t - 1))
    }

    @Test
    fun deviceAdminDeclaresOnlyForceLock() {
        val file = File("src/main/res/xml/device_admin.xml")
        assertTrue("missing ${file.absolutePath}", file.isFile)
        val text = file.readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        val policies = Regex("<([a-z-]+)\\s*/>").findAll(text.substringAfter("<uses-policies>").substringBefore("</uses-policies>"))
            .map { it.groupValues[1] }.toList()
        assertEquals(listOf("force-lock"), policies)
        assertFalse("wipe-data" in text)
    }
}
