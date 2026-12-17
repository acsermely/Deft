package app.barebone.ui.home

import app.barebone.data.RecentLaunchEntity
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

    @Test
    fun homePageHasOnlyTheWebSections() {
        assertEquals(listOf(HomeList.WEB, HomeList.MINE), HomeList.homePage(apps).map { it.title })
    }

    private fun row(key: String, kind: String, web: String? = null, pkg: String? = null, act: String? = null, at: Long) =
        RecentLaunchEntity(key, kind, web, pkg, act, key, at)

    @Test
    fun recentsResolveInstalledAppsInOrderAndSkipGoneOnes() {
        val rows = listOf(
            row("a", RecentLaunchEntity.KIND_NATIVE, pkg = "com.cam", act = "Main", at = 5),
            row("b", RecentLaunchEntity.KIND_WEB, web = "gone", at = 4),
            row("c", RecentLaunchEntity.KIND_WEB, web = "3", at = 3),
            row("d", RecentLaunchEntity.KIND_NATIVE, pkg = "com.removed", act = "Main", at = 2),
            row("e", RecentLaunchEntity.KIND_WEB, web = "1", at = 1),
        )
        assertEquals(listOf("Camera", "Timer", "notes"), HomeList.recents(rows, apps, native, 4).map { it.label })
        assertEquals(listOf("Camera", "Timer"), HomeList.recents(rows, apps, native, 2).map { it.label })
        assertEquals(emptyList<Launchable>(), HomeList.recents(rows, apps, native, 0))
    }
}
