package app.barebone.workspace

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.barebone.BareboneApp
import app.barebone.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * "Share app": writes an app as `cache/shareout/<slug>.barebone` and opens the system share sheet on it. The file is
 * served by the app's FileProvider (`res/xml/file_paths.xml`, `shareout/`), so no storage permission is needed.
 */
object BundleShare {
    /**
     * Writes the bundle and shows the share sheet. Returns null when it did, else what went wrong, for a toast.
     * Call from any coroutine; the file work runs on IO and the sheet opens on the main thread.
     */
    suspend fun share(context: Context, slug: String): String? {
        val file = try {
            withContext(Dispatchers.IO) { write(context, slug) }
        } catch (e: Exception) {
            return e.message ?: "Could not write the app file."
        }
        withContext(Dispatchers.Main) { open(context, file) }
        return null
    }

    /**
     * The bundle for [slug] in `cache/shareout/`. Earlier files there are removed first: the sheet has been
     * answered by the time anyone shares again, and nothing else writes to this folder.
     */
    fun write(context: Context, slug: String): File {
        val folder = BareboneApp.instance.myApps.projectDir(slug)
        val dir = File(context.cacheDir, "shareout").apply { mkdirs() }
        dir.listFiles().orEmpty().forEach { it.deleteRecursively() }
        val file = File(dir, "$slug.${AppBundle.EXTENSION}")
        try {
            file.outputStream().use { AppBundle.write(folder, it) }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        return file
    }

    private fun open(context: Context, file: File) {
        val uri: Uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(AppBundle.MIME)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // ClipData carries the grant to the chooser's targets too; without it some receivers see no file.
        send.clipData = ClipData.newRawUri(file.name, uri)
        val chooser = Intent.createChooser(send, "Share ${file.nameWithoutExtension}")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        chooser.clipData = ClipData.newRawUri(file.name, uri)
        context.startActivity(chooser)
    }
}
