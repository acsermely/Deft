package app.barebone.webview

object BareboneRuntimeTheme {
    @Volatile
    var sheet: String = ":root { color-scheme: dark; }\n"

    /** The `--bb-*` variables for websites on their own origin ([RemoteTheme]); written by `Palette.publish`. */
    @Volatile
    var vars: List<Pair<String, String>> = emptyList()

    fun css(): String = sheet
}
