package app.deft.workspace

import android.content.Context
import app.deft.webview.DeftLintEngine
import app.deft.webview.DeftLintFormat
import java.io.File

/**
 * Lint for a downloaded site, run on the staged folder after the user taps Install and before
 * [MyAppsStore.commitInstall] moves it into place. Writes nothing.
 */
object PackageInstaller {
    class Result(
        val warnings: List<DeftLintFormat.Diag>,
        val errors: List<DeftLintFormat.Diag>,
    )

    /**
     * Text files of [verified] read from [staged] (binaries excluded), keyed by path. A `.wasm` file is
     * listed with empty text: lint only needs its path. The listed sizes were enforced while downloading,
     * so every file here is within the text cap.
     */
    fun textFiles(staged: File, verified: DeftPackage.Verified): Map<String, String> =
        verified.entries.keys.mapNotNull { path ->
            val name = path.substringAfterLast('/')
            when {
                DeftPaths.isWasmFileName(path) -> path to ""
                DeftPaths.isTextFileName(name) -> path to File(staged, path).readText()
                else -> null
            }
        }.toMap()

    suspend fun lint(context: Context, staged: File, verified: DeftPackage.Verified): Result {
        val raw = DeftLintEngine.run(context, textFiles(staged, verified), "app", packageBytes = verified.caps.packageBytes)
        val all = runCatching { DeftLintFormat.parse(raw) }.getOrNull().orEmpty()
        return Result(all.filter { it.severity != "error" }, all.filter { it.severity == "error" })
    }

    /** Message for a lint-error install failure. */
    fun errorText(errors: List<DeftLintFormat.Diag>): String =
        "Not installed: ${errors.size} lint error(s)\n" + DeftLintFormat.lines(errors, 10)
}
