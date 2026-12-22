package app.barebone.bridge.modules

/** Which plain paths a page may use, on canonical path text so it can be tested without a phone. */
object FilePaths {
    /**
     * [path] is one of [roots] or below it, and not in a volume's `Android` folder: that holds other apps' data, and
     * Barebone's own, which Android does not hide from Barebone. Shared storage ignores case, so this does too.
     */
    fun allowed(path: String, roots: List<String>): Boolean = roots.any { root ->
        path == root || (path.startsWith("$root/") && !path.substring(root.length + 1).substringBefore('/').equals("Android", ignoreCase = true))
    }
}
