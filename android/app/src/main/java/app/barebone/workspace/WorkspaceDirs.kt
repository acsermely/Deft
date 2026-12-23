package app.barebone.workspace

import android.content.Context
import java.io.File

/** Private folders under `filesDir/barebone`. */
object WorkspaceDirs {
    /** Hidden sibling an import copies into before its rename; fails the slug pattern, so listings skip it. */
    const val IMPORT_PREFIX = ".import-"

    // Workspaces are private; to let the Files app or a computer reach them later without any storage permission,
    // expose barebone/local through a DocumentsProvider.
    fun localRoot(context: Context): File = File(context.filesDir, "barebone/local").canonicalFile


    /** Creates the workspace folder at startup, and drops imports the process died in the middle of. */
    fun ensure(context: Context) {
        val local = localRoot(context)
        local.mkdirs()
        local.listFiles()?.forEach { if (it.name.startsWith(IMPORT_PREFIX)) it.deleteRecursively() }
        // Copies earlier versions kept on every change and nothing read back: undo is the Agent's own.
        File(context.filesDir, "barebone/history").deleteRecursively()
    }
}
