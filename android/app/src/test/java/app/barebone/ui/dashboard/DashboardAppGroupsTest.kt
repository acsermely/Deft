package app.barebone.ui.dashboard

import app.barebone.data.WebAppEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardAppGroupsTest {
    private fun app(id: String, name: String, tier: String = "local", slug: String? = null) = WebAppEntity(
        id = id, name = name, startUrl = "https://x/", origin = "https://x", manifestUrl = "https://x/m.json",
        requiredCapabilitiesJson = "[]", workspaceSlug = slug, tier = tier,
    )

    @Test
    fun everyAppLandsInExactlyOneGroupAndLocalAppsAreListed() {
        val tape = app("myapp:measuring-tape", "Measuring Tape", slug = "measuring-tape")
        val steps = app("myapp:steps", "steps", slug = "steps")
        val web = app("https://example.org", "Example")
        val groups = DashboardAppGroups.of(listOf(tape, web, steps))
        assertEquals(listOf(tape, steps), groups.mine)
        assertEquals(listOf(web), groups.installed)
    }
}
