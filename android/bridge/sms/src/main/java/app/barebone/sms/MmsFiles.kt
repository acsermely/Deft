package app.barebone.sms

import android.content.Context
import java.io.File
import java.util.UUID

/** The files Android reads a sent MMS from and writes a received one to. */
internal object MmsFiles {
    private const val KEEP_MS = 24 * 60 * 60 * 1000L

    /** A new file name. Android never says when it is done with one, so files of finished messages go after a day. */
    fun create(context: Context, kind: String): File {
        val dir = File(context.cacheDir, "mms").apply { mkdirs() }
        val old = System.currentTimeMillis() - KEEP_MS
        dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        return File(dir, "${kind}_${UUID.randomUUID()}.pdu")
    }
}
