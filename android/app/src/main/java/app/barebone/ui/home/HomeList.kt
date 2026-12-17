package app.barebone.ui.home

import app.barebone.data.RecentLaunchEntity
import app.barebone.data.WebAppEntity

/**
 * The home lists: web apps, apps made with the agent, then Android apps, each by name, filtered by the search; and the
 * recents dock. Pure. The home page shows the web sections ([homePage]), the all-apps page every section.
 */
object HomeList {
    data class Section(val title: String, val items: List<Launchable>)

    const val WEB = "Web apps"
    const val MINE = "Made with the agent"
    const val ANDROID = "Android apps"

    fun sections(web: List<WebAppEntity>, native: List<NativeApp>, query: String): List<Section> {
        val q = query.trim().lowercase()
        fun keep(item: Launchable) = q.isEmpty() || item.label.lowercase().contains(q) ||
            item.subtitle?.lowercase()?.contains(q) == true
        val byName = compareBy<Launchable, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
        val webItems = web.map { Launchable.Web(it) }.filter(::keep)
        return listOf(
            Section(WEB, webItems.filter { it.app.workspaceSlug == null }.sortedWith(byName)),
            Section(MINE, webItems.filter { it.app.workspaceSlug != null }.sortedWith(byName)),
            Section(ANDROID, native.map { Launchable.Native(it) }.filter(::keep).sortedWith(byName)),
        ).filter { it.items.isNotEmpty() }
    }

    /** The home page: web apps and apps made with the agent. Android apps are on the all-apps page. */
    fun homePage(web: List<WebAppEntity>): List<Section> = sections(web, emptyList(), "")

    /**
     * The recents dock: launch history rows (newest first) resolved against what is installed now, at most [count].
     * A row whose app is gone (uninstalled site, removed Android app) is skipped, so the dock never shows a dead slot.
     */
    fun recents(rows: List<RecentLaunchEntity>, web: List<WebAppEntity>, native: List<NativeApp>, count: Int): List<Launchable> {
        if (count <= 0) return emptyList()
        val webById = web.associateBy { it.id }
        val nativeByKey = native.associateBy { it.packageName + "/" + it.activityName }
        return rows.asSequence().mapNotNull { row ->
            when (row.kind) {
                RecentLaunchEntity.KIND_WEB -> row.webAppId?.let(webById::get)?.let { Launchable.Web(it) }
                RecentLaunchEntity.KIND_NATIVE -> nativeByKey[row.packageName + "/" + row.activityName]?.let { Launchable.Native(it) }
                else -> null
            }
        }.distinctBy { it.key }.take(count).toList()
    }
}
