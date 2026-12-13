package app.deft.workspace

import android.content.Context
import java.io.File

/** Private folders under `filesDir/deft`. */
object WorkspaceDirs {
    /** Hidden sibling an import copies into before its rename; fails the slug pattern, so listings skip it. */
    const val IMPORT_PREFIX = ".import-"

    // Workspaces are private; to let the Files app or a computer reach them later without any storage permission,
    // expose deft/local through a DocumentsProvider.
    fun localRoot(context: Context): File = File(context.filesDir, "deft/local").canonicalFile

    fun canvasRoot(context: Context): File = File(context.filesDir, "deft/canvas/home").canonicalFile

    fun bundledRoot(context: Context): File = File(context.filesDir, "deft/bundled").canonicalFile

    /** Creates the workspace and canvas folders at startup, and drops imports the process died in the middle of. */
    fun ensure(context: Context) {
        val local = localRoot(context)
        local.mkdirs()
        canvasRoot(context).mkdirs()
        local.listFiles()?.forEach { if (it.name.startsWith(IMPORT_PREFIX)) it.deleteRecursively() }
    }
}
