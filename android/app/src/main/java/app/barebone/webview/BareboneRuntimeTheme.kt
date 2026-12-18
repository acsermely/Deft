package app.barebone.webview

object BareboneRuntimeTheme {
    @Volatile
    var sheet: String = ":root { color-scheme: dark; }\n"
        private set

    /** The `--bb-*` variables for websites on their own origin ([RemoteTheme]); written by `Palette.publish`. */
    @Volatile
    var vars: List<Pair<String, String>> = emptyList()
        private set

    /**
     * Counts every change of [sheet] or [vars]. The launcher pushes theme.css into open pages with this number in the
     * URL, so a page is only re-fetched when the theme really changed; an unchanged palette keeps the same number.
     */
    @Volatile
    var version: Int = 0
        private set

    /** Publishes a new theme; a call that changes nothing leaves [version] alone. */
    @Synchronized
    fun publish(css: String, variables: List<Pair<String, String>>) {
        if (css == sheet && variables == vars) return
        sheet = css
        vars = variables
        version++
    }

    fun css(): String = sheet
}
