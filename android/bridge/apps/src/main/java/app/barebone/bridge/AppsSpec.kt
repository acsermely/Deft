package app.barebone.bridge

/** Limits and checks for `apps.*` and `android.usage.stats`, kept free of Android types for unit tests. */
object AppsSpec {
    /** Edge length of the icon `apps.icon` returns (PNG, base64). */
    const val ICON_PX = 96

    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    /** A dotted Android package name, at most 255 characters. */
    fun validPackage(name: String?): Boolean =
        name != null && name.length <= 255 && PACKAGE.matches(name)
}
