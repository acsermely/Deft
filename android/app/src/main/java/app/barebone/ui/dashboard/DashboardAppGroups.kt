package app.barebone.ui.dashboard

import app.barebone.data.WebAppEntity

/**
 * The Apps tab lists every app the launcher knows, so each one's permissions can be found there (special-access
 * notices and the agent link to this tab for any app). Local apps the user or the agent made come first, then apps
 * installed from the web.
 */
internal data class DashboardAppGroups(
    val mine: List<WebAppEntity>,
    val installed: List<WebAppEntity>,
) {
    companion object {
        fun of(apps: List<WebAppEntity>): DashboardAppGroups {
            val byName = compareBy<WebAppEntity> { it.name.lowercase() }.thenBy { it.id }
            val mine = apps.filter { it.workspaceSlug != null }
            val installed = apps.filter { it.workspaceSlug == null }
            return DashboardAppGroups(mine.sortedWith(byName), installed.sortedWith(byName))
        }
    }
}
