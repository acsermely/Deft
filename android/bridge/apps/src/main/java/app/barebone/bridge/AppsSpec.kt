package app.barebone.bridge

/** Limits and checks for `apps.*` and `android.usage.stats`, kept free of Android types for unit tests. */
object AppsSpec {
    /** Edge length of the icon `apps.icon` returns (PNG, base64). */
    const val ICON_PX = 96

    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    /** A dotted Android package name, at most 255 characters. */
    fun validPackage(name: String?): Boolean =
        name != null && name.length <= 255 && PACKAGE.matches(name)

    /** At most this many origins per `apps.webInstalled` call: a store page's worth. */
    const val MAX_ORIGINS = 200

    /**
     * `apps.webInstalled`: the asked origins (as given, in order, once each) that match an installed website's
     * origin. [canonical] turns an address into scheme://host[:port], lowercased, or "" when it is not one; only
     * https origins count, so local apps (served from the launcher, never asked about by address) stay hidden.
     */
    fun installedOrigins(asked: List<String>, installed: List<String>, canonical: (String) -> String): List<String> {
        val have = installed.map(canonical).filter { it.startsWith("https://") }.toSet()
        return asked.filter { it.length <= 2048 }.distinct().filter { canonical(it).let { c -> c.startsWith("https://") && c in have } }
    }
}
