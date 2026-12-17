package app.barebone.ui.home

import app.barebone.data.WebAppEntity

/** The home list: web apps, apps made with the agent, then Android apps, each by name, filtered by the search. Pure. */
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
}
