package app.barebone.ui.agentapp

import android.content.Context
import app.barebone.BareboneApp
import app.barebone.flavor.FlavorFeatures
import app.barebone.workspace.MyAppsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The workspace lists of the "Open a workspace" screen, and creating or importing one (what WorkspaceWelcome did). */
object AgentWorkspaces {
    /** Reads the lists; file work, so on IO. */
    suspend fun view(context: Context): WorkspacesView = withContext(Dispatchers.IO) {
        val app = BareboneApp.instance
        val projects = app.myApps.listProjects()
        val bySlug = projects.associateBy { it.slug }
        val recent = app.agentWorkspace.recents().mapNotNull { bySlug[it] }
        val rest = projects.filter { p -> recent.none { it.slug == p.slug } }
        val folders = FlavorFeatures.sharedFolders
        val shared = if (folders == null) {
            SharedView(false, false, null, emptyList())
        } else {
            val canRead = runCatching { folders.canRead() }.getOrDefault(false)
            val list = runCatching { folders.list(context) }.getOrDefault(emptyList())
            SharedView(true, canRead, runCatching { folders.root().path }.getOrNull(), list.map { WorkspaceRow(it.slug, it.name) })
        }
        WorkspacesView(
            recent = recent.map { WorkspaceRow(it.slug, it.name) },
            all = rest.map { WorkspaceRow(it.slug, it.name) },
            shared = shared,
        )
    }

    /** The slug a typed folder name means, or the reason it cannot be one (the text field shows it). */
    fun slugFor(raw: String): String = MyAppsStore.requireSlug(raw)

    /** [slugFor] and not taken yet. Cheap, so it runs before anything is written. */
    fun newSlug(raw: String): String {
        val slug = slugFor(raw)
        require(!BareboneApp.instance.myApps.projectDir(slug).exists()) { "app $slug already exists" }
        return slug
    }

    /**
     * Creates the workspace [slug] (a validated [newSlug]) as the user's own action, so there is no Apply step: the
     * same files apps.create writes, registered without grants.
     */
    suspend fun create(slug: String): String = withContext(Dispatchers.IO) {
        val app = BareboneApp.instance
        val created = app.myApps.create(slug)
        runCatching { app.repository.ensureWorkspaceApp(created.slug) }
        created.slug
    }

    /** Copies `Documents/myapps/<slug>` in and registers it; returns the slug. Throws with a message the page can show. */
    suspend fun importShared(context: Context, slug: String): String = withContext(Dispatchers.IO) {
        val folders = FlavorFeatures.sharedFolders ?: throw IllegalStateException("Phone folders are not available in this build")
        folders.import(context, slug).also {
            runCatching { BareboneApp.instance.repository.ensureWorkspaceApp(it) }
        }
    }

    /** Whether [slug] is a folder offered for import (and not already a workspace). */
    suspend fun isSharedFolder(context: Context, slug: String): Boolean = withContext(Dispatchers.IO) {
        val folders = FlavorFeatures.sharedFolders ?: return@withContext false
        if (BareboneApp.instance.myApps.hasProject(slug)) return@withContext false
        runCatching { folders.list(context) }.getOrDefault(emptyList()).any { it.slug == slug }
    }
}
