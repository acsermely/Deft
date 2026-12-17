package app.barebone.ui.home

import app.barebone.data.WebAppEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeListTest {
    private fun web(id: String, name: String, origin: String, slug: String? = null) =
        WebAppEntity(id = id, name = name, startUrl = "$origin/", origin = origin, manifestUrl = "", requiredCapabilitiesJson = "[]", workspaceSlug = slug)

    private val apps = listOf(
        web("1", "notes", "https://notes.example.com"),
        web("2", "Clock", "https://clock.app.barebone.internal"),
        web("3", "Timer", "https://timer.app.barebone.internal", slug = "timer"),
    )
    private val native = listOf(NativeApp("Phone", "com.phone", "Main"), NativeApp("Camera", "com.cam", "Main"))

    @Test
    fun groupsAndSortsByName() {
        val s = HomeList.sections(apps, native, "")
        assertEquals(listOf(HomeList.WEB, HomeList.MINE, HomeList.ANDROID), s.map { it.title })
        assertEquals(listOf("Clock", "notes"), s[0].items.map { it.label })
        assertEquals(listOf("Timer"), s[1].items.map { it.label })
        assertEquals(listOf("Camera", "Phone"), s[2].items.map { it.label })
    }

    @Test
    fun searchMatchesNameOrAddressAndDropsEmptySections() {
        assertEquals(listOf("notes"), HomeList.sections(apps, native, "example").flatMap { s -> s.items.map { it.label } })
        assertEquals(listOf(HomeList.ANDROID), HomeList.sections(apps, native, " PHO ").map { it.title })
        assertEquals(emptyList<HomeList.Section>(), HomeList.sections(apps, native, "zzz"))
    }
}
