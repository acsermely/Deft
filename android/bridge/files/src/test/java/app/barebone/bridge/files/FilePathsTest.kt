package app.barebone.bridge.files

import app.barebone.bridge.modules.FilePaths
import org.junit.Assert.assertEquals
import org.junit.Test

class FilePathsTest {
    private val roots = listOf("/storage/emulated/0", "/storage/1234-ABCD")

    @Test
    fun `shared storage is open except the Android folder of each volume`() {
        for ((path, ok) in listOf(
            "/storage/emulated/0" to true,
            "/storage/emulated/0/Documents/a.txt" to true,
            "/storage/1234-ABCD/DCIM/x.jpg" to true,
            "/storage/emulated/0/Documents/Android/notes.txt" to true,
            "/storage/emulated/0/Androids" to true,
            "/storage/emulated/0/Android" to false,
            "/storage/emulated/0/android/data/app.barebone/files/x" to false,
            "/storage/1234-ABCD/Android/obb" to false,
            "/storage/emulated/01/a.txt" to false,
            "/storage/emulated" to false,
            "/data/data/app.barebone/databases/x" to false,
        )) assertEquals(path, ok, FilePaths.allowed(path, roots))
    }
}
