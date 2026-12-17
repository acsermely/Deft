package app.barebone.flavor

import android.content.Context
import android.content.Intent
import java.io.File

/**
 * App folders in the phone's shared Documents storage: `Documents/myapps/<slug>` to import into the agent's
 * workspaces, and `Documents/barebone-export/<slug>` to export one for a computer. Reading folders another install
 * created needs All files access, so only the full build has this ([FlavorFeatures.sharedFolders]).
 */
interface SharedFolders {
    /** A folder in [root] with no workspace of the same name yet. */
    data class SharedApp(val slug: String, val name: String)

    /** Where people drop app folders (and where workspaces lived before private storage). */
    fun root(): File

    /** Where Export folder copies an app; kept out of [root] so exports are never offered for import. */
    fun exportRoot(): File

    /** Whether the files in [root] can be read (All files access is on). */
    fun canRead(): Boolean

    /** Android's All files access screen for Barebone. */
    fun allFilesAccessIntent(context: Context): Intent

    fun list(context: Context): List<SharedApp>

    /**
     * Copies `Documents/myapps/<slug>` into private storage and returns the slug. Throws when it cannot, also when
     * the app's manifest is refused by [app.barebone.registry.InstallGate].
     */
    fun import(context: Context, slug: String): String

    /** Copies an app to `Documents/barebone-export/<slug>` (or `<slug>-2`…) for a computer; returns the folder. */
    fun export(store: app.barebone.workspace.MyAppsStore, slug: String): File
}
