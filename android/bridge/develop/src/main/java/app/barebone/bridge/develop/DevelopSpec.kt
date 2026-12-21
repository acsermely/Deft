package app.barebone.bridge.develop

/** Limits of the `develop` methods (pure, so the tests read the same numbers). */
object DevelopSpec {
    /** Everything one app may keep staged for one workspace. */
    const val MAX_STAGED_BYTES = 16L * 1024 * 1024
    const val MAX_FINDINGS = 200
    const val MAX_DIFF_TOTAL = 200_000
    const val MAX_TEXT_FILE = 512 * 1024
    const val FILES_MAX = 1024
    val TEXT_EXT = setOf("js", "html", "htm", "css", "json", "svg", "md", "txt")

    /** `.wasm` reaches lint by path only, with no text. */
    const val WASM_EXT = "wasm"
}
