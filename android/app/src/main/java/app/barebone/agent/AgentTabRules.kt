package app.barebone.agent

import app.barebone.workspace.AgentWorkspace
import app.barebone.workspace.MyAppsStore

/** Tab tool gating, file roots, and Home hand-offs. No Android. */
object AgentTabRules {
    const val READ_LINES = 20

    private val HOME_ONLY = setOf(
        "apps.list",
        "apps.create",
        "sessions.list",
        "sessions.read",
        "sessions.open",
        "sessions.propose",
    )

    /** apps.create `purpose` values: a plain app, an app that feeds a home widget card, or an app that provides tools. */
    val CREATE_PURPOSES = setOf("app", "widget", "tools")

    /** Error text for an unknown apps.create `purpose`, or null to proceed. */
    fun createGuard(purpose: String = ""): String? {
        val p = purpose.trim().lowercase()
        return if (p.isNotEmpty() && p !in CREATE_PURPOSES) "purpose must be one of app, widget, tools" else null
    }

    /** A my-app addressed from Home as `local/<slug>/<rel>`; [rel] is "." for the app root. */
    data class LocalRef(val slug: String, val rel: String)

    /**
     * Home only: `local/<slug>/...` addresses a my-app this Home session created ([created]). Null for any
     * other path. Throws for a malformed or unknown slug, so no other app becomes reachable from Home.
     */
    fun localRef(path: String, created: Set<String>): LocalRef? {
        if (!path.startsWith("local/")) return null
        val slug = MyAppsStore.requireSlug(path.removePrefix("local/").substringBefore('/'))
        if (slug !in created) {
            throw IllegalArgumentException("local/$slug is only reachable from Home after Home created it; open its tab instead")
        }
        val rel = path.removePrefix("local/").substringAfter('/', "").trim('/').ifBlank { "." }
        return LocalRef(slug, rel)
    }

    /** Tools about this tab's own my-app; Home has none. */
    private val APP_TAB_ONLY = setOf("apps.preview", "apps.eval")

    fun toolAllowed(workspaceId: String, name: String): Boolean {
        if (name in HOME_ONLY) return AgentWorkspace.isHomeSlug(workspaceId)
        if (name in APP_TAB_ONLY) return !AgentWorkspace.isHomeSlug(workspaceId)
        return true
    }

    /** A prompt the agent puts in [slug]'s input box for the user to send. Never Home, never empty. */
    fun pasteFor(slug: String, prompt: String): String {
        if (AgentWorkspace.isHomeSlug(slug)) {
            throw IllegalArgumentException("cannot hand off to Home")
        }
        MyAppsStore.requireSlug(slug)
        val text = prompt.trim()
        if (text.isEmpty()) throw IllegalArgumentException("prompt required")
        return text
    }

    fun tabState(busy: Boolean, pending: Boolean, hasProposal: Boolean): String = when {
        busy -> "working"
        pending -> "needs_apply"
        hasProposal -> "suggestion"
        else -> "idle"
    }

    fun snippet(lines: List<AgentLine>): String? =
        lines.lastOrNull { (it.role == "user" || it.role == "assistant") && it.text.isNotBlank() }
            ?.text
            ?.trim()
            ?.replace('\n', ' ')
            ?.take(80)

    fun transcript(lines: List<AgentLine>, limit: Int = READ_LINES): String {
        val slice = lines.filter { it.text.isNotBlank() }.takeLast(limit)
        if (slice.isEmpty()) return "(empty)"
        return slice.joinToString("\n") { line ->
            val body = line.text.trim().replace('\n', ' ').take(240)
            "${line.role}: $body"
        }
    }
}
