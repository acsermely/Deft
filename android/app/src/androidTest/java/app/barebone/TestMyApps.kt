package app.barebone

import app.barebone.workspace.MyAppsStore

/**
 * Removes a test's agent-made app the way the dashboard's Delete does: the project folder and its launcher row
 * (grants, audit, profile). Deleting only the folder left the row behind, so the app stayed on the home screen
 * under "Made with the agent" after the test.
 */
object TestMyApps {
    suspend fun remove(slug: String) {
        val store = BareboneApp.instance.myApps
        if (store.hasProject(slug)) runCatching { store.deleteProject(slug) }
        runCatching { store.projectDir(slug).deleteRecursively() }
        val repo = BareboneApp.instance.repository
        val ids = listOfNotNull(MyAppsStore.webAppId(slug), runCatching { repo.bySlug(slug)?.id }.getOrNull()).distinct()
        for (id in ids) runCatching { repo.uninstall(id) }
    }
}
