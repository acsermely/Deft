package app.deft.webview

object DeftRuntimeTheme {
    @Volatile
    var sheet: String = ":root { color-scheme: dark; }\n"

    /** The `--deft-*` variables for websites on their own origin ([RemoteTheme]); written by `Palette.publish`. */
    @Volatile
    var vars: List<Pair<String, String>> = emptyList()

    fun css(): String = sheet
}
