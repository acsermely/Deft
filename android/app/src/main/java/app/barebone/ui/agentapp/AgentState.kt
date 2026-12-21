package app.barebone.ui.agentapp

import app.barebone.agent.AgentAttachment
import app.barebone.agent.AgentError
import app.barebone.agent.AgentLine
import app.barebone.agent.AgentModelChoices
import app.barebone.agent.AgentTabView
import app.barebone.agent.AgentTools
import app.barebone.agent.DeviceDataConsent
import app.barebone.agent.PendingTool
import app.barebone.agent.ToolKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** The agent settings the page shows (model line): from `agent.toml`. */
data class AgentSettingsView(
    val model: String,
    val effort: String,
    val fast: Boolean,
    val contextWindow: Int,
)

data class WorkspaceRow(val slug: String, val name: String)

/** `Documents/myapps` folders waiting to be imported (full build only); [available] is false on the play build. */
data class SharedView(
    val available: Boolean,
    val canRead: Boolean,
    val root: String?,
    val folders: List<WorkspaceRow>,
)

data class WorkspacesView(
    /** Recently opened workspaces that still exist, most recent first. */
    val recent: List<WorkspaceRow>,
    /** The other workspaces, not sorted. */
    val all: List<WorkspaceRow>,
    val shared: SharedView,
) {
    companion object {
        val EMPTY = WorkspacesView(emptyList(), emptyList(), SharedView(false, false, null, emptyList()))
    }
}

/** What the page shows that is not a tab's own content. A change here is sent as a `meta` event (dictation fields: a `voice` event). */
data class AgentMeta(
    val selectedId: String,
    val tabIds: List<String>,
    val drafts: Map<String, String>,
    val refused: String?,
    val signedIn: Boolean,
    val agent: AgentSettingsView,
    val listening: Boolean,
    val partial: String?,
    val dictationError: String?,
    val previewOpen: Boolean,
    val previewSlug: String?,
    val notificationsAllowed: Boolean,
    val workspaces: WorkspacesView,
)

/** One consistent read of everything the page shows. */
data class AgentUiState(
    val meta: AgentMeta,
    val tabs: List<AgentTabView>,
    /** Staged (picked, not yet sent) attachments per tab id. */
    val staged: Map<String, List<AgentAttachment>>,
)

/**
 * The JSON the page receives. Pure (kotlinx only), so the JVM tests cover the shapes. Image thumbnails need Android's
 * bitmap codec, so the caller hands in [thumbOf]: the URL of the attachment's small image (see [AgentThumbs]), or null.
 */
object AgentStateJson {
    /** From this share of the context window the page offers Compact (the sheet's model menu did the same). */
    const val COMPACT_FROM_PERCENT = 50

    fun event(name: String, data: JsonElement = JsonObject(emptyMap())): String =
        buildJsonObject { put("event", name); put("data", data) }.toString()

    /**
     * The full snapshot: [meta] + [voice] + every tab with its lines. Sent on first load and on a resync only; after that the
     * page gets `meta`, `voice`, `tab` (a tab it has nothing of) and `lines` (changed lines of a tab) events.
     * [thumbOf] gives an image attachment's URL (`/thumb/...` on the page's origin), [seqOf] a tab's sequence number.
     */
    fun state(ui: AgentUiState, thumbOf: (AgentAttachment.Image) -> String?, seqOf: (String) -> Int = { 0 }): JsonObject {
        val m = ui.meta
        val fields = LinkedHashMap<String, JsonElement>()
        fields.putAll(meta(m))
        fields.putAll(voice(m))
        fields["tabs"] = JsonArray(
            ui.tabs.map { tab(tab = it, staged = ui.staged[it.id].orEmpty(), contextWindow = m.agent.contextWindow, thumbOf = thumbOf, seq = seqOf(it.id)) },
        )
        return JsonObject(fields)
    }

    /** The `meta` event: everything but tab content and dictation. `tabIds` is the tab set and order. */
    fun meta(m: AgentMeta): JsonObject = buildJsonObject {
        put("selectedId", m.selectedId)
        putJsonArray("tabIds") { m.tabIds.forEach { add(JsonPrimitive(it)) } }
        putJsonObject("drafts") { m.drafts.forEach { (id, text) -> put(id, text) } }
        put("refused", m.refused)
        put("signedIn", m.signedIn)
        put("agent", agent(m.agent))
        put("previewOpen", m.previewOpen)
        put("previewSlug", m.previewSlug)
        put("notificationsAllowed", m.notificationsAllowed)
        put("workspaces", workspaces(m.workspaces))
    }

    /** The `voice` event: the three dictation fields, small enough to send on every partial result. */
    fun voice(m: AgentMeta): JsonObject = buildJsonObject {
        put("listening", m.listening)
        put("partial", m.partial)
        put("dictationError", m.dictationError)
    }

    /**
     * The `lines` event: what changed in one tab. The page applies [remove], then [upsert] (an id it has is replaced in
     * place, a new one is appended), then [order] when present (the full id order; only sent when the result of the
     * first two would not already be right). [fields] is the tab without its lines, present only when one of them changed.
     */
    fun lines(
        tabId: String,
        seq: Int,
        fields: JsonObject?,
        upsert: List<JsonObject>,
        remove: List<String>,
        order: List<String>?,
    ): JsonObject = buildJsonObject {
        put("tabId", tabId)
        put("seq", seq)
        if (fields != null) put("tab", fields)
        put("upsert", JsonArray(upsert))
        putJsonArray("remove") { remove.forEach { add(JsonPrimitive(it)) } }
        if (order != null) putJsonArray("order") { order.forEach { add(JsonPrimitive(it)) } }
    }

    fun agent(a: AgentSettingsView): JsonObject = buildJsonObject {
        put("model", a.model)
        put("modelLabel", AgentModelChoices.find(a.model)?.label ?: a.model.substringAfterLast('/'))
        putJsonArray("models") {
            AgentModelChoices.ALL.forEach { c ->
                add(buildJsonObject { put("id", c.id); put("label", c.label); put("free", c.free) })
            }
        }
        put("effort", a.effort)
        putJsonArray("efforts") { AgentModelChoices.EFFORTS.forEach { add(JsonPrimitive(it)) } }
        put("fast", a.fast)
        put("contextWindow", a.contextWindow)
        put("freeNote", if (AgentModelChoices.isFree(a.model)) AgentModelChoices.FREE_TRAINING_NOTE else "")
        put("compactFromPercent", COMPACT_FROM_PERCENT)
    }

    fun workspaces(w: WorkspacesView): JsonObject = buildJsonObject {
        put("recent", rows(w.recent) { "/$it" })
        put("all", rows(w.all) { "/$it" })
        putJsonObject("shared") {
            put("available", w.shared.available)
            put("canRead", w.shared.canRead)
            put("root", w.shared.root)
            put("folders", rows(w.shared.folders) { "Documents/myapps/$it" })
        }
    }

    private fun rows(list: List<WorkspaceRow>, path: (String) -> String): JsonArray = buildJsonArray {
        list.forEach { r -> add(buildJsonObject { put("slug", r.slug); put("name", r.name); put("path", path(r.slug)) }) }
    }

    /** A whole tab: [tabFields] plus its `lines`. */
    fun tab(
        tab: AgentTabView,
        staged: List<AgentAttachment>,
        contextWindow: Int,
        thumbOf: (AgentAttachment.Image) -> String?,
        seq: Int = 0,
    ): JsonObject = JsonObject(
        tabFields(tab, staged, contextWindow, thumbOf, seq) +
            ("lines" to JsonArray(tab.lines.map { line(it, thumbOf) })),
    )

    /** A tab without its lines (`lines` events carry this when a field other than the lines changed). */
    fun tabFields(
        tab: AgentTabView,
        staged: List<AgentAttachment>,
        contextWindow: Int,
        thumbOf: (AgentAttachment.Image) -> String?,
        seq: Int = 0,
    ): JsonObject = buildJsonObject {
        put("seq", seq)
        put("id", tab.id)
        put("workspaceId", tab.workspaceId)
        put("title", tab.title)
        put("empty", tab.empty)
        put("busy", tab.busy)
        put("pending", tab.pending)
        put("hasProposal", tab.hasProposal)
        put("snippet", tab.snippet)
        put("state", tab.state)
        put("error", tab.error?.let(::errorJson) ?: JsonNull)
        put("sessionId", tab.sessionId)
        put("sessionTitle", tab.sessionTitle)
        put("sessionBlank", tab.sessionBlank)
        put("unread", tab.unread)
        put("unreadOther", tab.unreadOther)
        put("contextTokens", tab.contextTokens)
        put("contextPercent", contextPercent(tab.contextTokens, contextWindow))
        putJsonArray("sessions") {
            tab.sessions.forEach { s ->
                add(
                    buildJsonObject {
                        put("id", s.id); put("title", s.title); put("updatedAt", s.updatedAt)
                        put("busy", s.busy); put("pending", s.pending); put("unread", s.unread); put("saved", s.saved)
                    },
                )
            }
        }
        putJsonArray("pendingTools") { tab.pendingTools.forEach { add(pendingTool(it)) } }
        putJsonArray("staged") {
            staged.forEach { a ->
                add(
                    buildJsonObject {
                        put("id", a.id.toString()); put("kind", kindOf(a)); put("name", a.name)
                        (a as? AgentAttachment.Image)?.let(thumbOf)?.let { put("thumb", it) }
                    },
                )
            }
        }
    }

    fun contextPercent(tokens: Int, window: Int): Int =
        (tokens.toLong() * 100 / window.coerceAtLeast(1)).toInt().coerceIn(0, 100)

    fun kindOf(a: AgentAttachment): String = when (a) {
        is AgentAttachment.Image -> "image"
        is AgentAttachment.Pdf -> "pdf"
        is AgentAttachment.Text -> "text"
    }

    fun line(line: AgentLine, thumbOf: (AgentAttachment.Image) -> String?): JsonObject = buildJsonObject {
        put("id", line.id)
        put("role", line.role)
        put("text", line.text)
        putJsonArray("attachments") {
            line.attachments.forEach { a ->
                add(
                    buildJsonObject {
                        put("kind", kindOf(a)); put("name", a.name)
                        (a as? AgentAttachment.Image)?.let(thumbOf)?.let { put("thumb", it) }
                    },
                )
            }
        }
    }

    fun pendingTool(p: PendingTool): JsonObject = buildJsonObject {
        put("id", p.call.id)
        put("name", p.call.function.name)
        put("kind", p.kind.name)
        put("preview", p.preview)
        if (p.kind == ToolKind.QUESTION) {
            val q = AgentTools.parseQuestion(p.call.function.arguments)
            putJsonArray("questions") {
                add(
                    buildJsonObject {
                        put("header", q.header); put("prompt", q.prompt)
                        putJsonArray("options") { q.options.forEach { add(JsonPrimitive(it)) } }
                    },
                )
            }
        }
        putJsonArray("consentCaps") { p.consentCaps.forEach { add(JsonPrimitive(it)) } }
        if (p.kind == ToolKind.CONSENT) put("consentTitle", DeviceDataConsent.TITLE)
    }

    /**
     * An agent error for the page: [AgentError.display] is the sheet's red line verbatim; `title` and `action` are the
     * web page's improvement (`action` is the page method that helps: `signIn`, `open.settings` as "settings",
     * `compact`).
     */
    fun errorJson(e: AgentError): JsonObject = buildJsonObject {
        put("code", e.code)
        put("title", errorTitle(e.code))
        put("message", e.message)
        put("display", e.display())
        put("http", e.http)
        put("finishReason", e.finishReason)
        errorAction(e.code)?.let { put("action", it) }
    }

    fun errorTitle(code: String): String = when {
        code.equals(AgentError.NO_CREDITS, true) -> "No OpenRouter credits"
        code.equals(AgentError.NO_KEY, true) -> "Not signed in"
        code.equals(AgentError.CONTEXT_OVERFLOW, true) -> "The conversation is too long"
        code.equals(AgentError.MAX_ROUNDS, true) -> "Stopped after many steps"
        code.equals(AgentError.CANCELLED, true) -> "Stopped"
        code.equals(AgentError.COMPACT_FAILED, true) -> "Could not compact"
        code == BUSY_CODE -> "Another session is working"
        code.startsWith(AgentError.HTTP, ignoreCase = true) -> "The request failed"
        else -> "Something went wrong"
    }

    fun errorAction(code: String): String? = when {
        code.equals(AgentError.NO_CREDITS, true) -> "settings"
        code.equals(AgentError.NO_KEY, true) -> "signIn"
        code.equals(AgentError.CONTEXT_OVERFLOW, true) -> "compact"
        else -> null
    }

    /** AgentSession's code for "another session of this workspace is still working". */
    const val BUSY_CODE = "session_busy"
}

/**
 * What the page holds, and what to send it after a change. One instance per page (a new page, or one rebuilt after
 * memory release, starts with [reset]). Pure: the caller hands in the thumbnail URL function, and each planned event is
 * a lazy builder so the JSON (and any image encoding behind [thumbUrl]) can be made off the main thread.
 *
 * The cost profile is the old native sheet's: a streamed token is one `lines` event with the one changed line, not the
 * tab; a voice partial is one `voice` event; a meta change carries no lines. A page that has nothing of a tab gets it
 * whole (`tab`), a page that has nothing at all gets `state`.
 *
 * Each tab has a sequence number, bumped on every event about it. `lines` carries the next one; a page that sees a
 * gap asks for a snapshot (`state.get`), and one that sees an old number ignores the event (it was overtaken by a snapshot).
 */
class AgentPageSync(private val thumbUrl: (AgentAttachment.Image) -> String?) {
    private var sent: AgentUiState? = null
    private var pageDrafts: MutableMap<String, String> = HashMap()
    private val seqs = HashMap<String, Int>()

    /** A new page: it holds nothing. */
    fun reset() {
        sent = null
        pageDrafts = HashMap()
        seqs.clear()
    }

    /** The page typed [text] into [tabId]'s composer and told native: it has it, so it is not news. */
    fun pageDraft(tabId: String, text: String) {
        pageDrafts[tabId] = text
    }

    private fun bump(id: String): Int = (seqs[id] ?: 0).plus(1).also { seqs[id] = it }

    /** The page is being handed a full snapshot of [ui] (`state.get`): what follows is measured from it. */
    fun snapshot(ui: AgentUiState): () -> JsonObject {
        sent = ui
        pageDrafts = HashMap(ui.meta.drafts)
        seqs.keys.retainAll(ui.tabs.map { it.id }.toSet())
        val seq = ui.tabs.associate { it.id to bump(it.id) }
        return { AgentStateJson.state(ui, thumbUrl) { seq[it] ?: 0 } }
    }

    /** The events that bring the page from what it was last sent to [next]; empty when nothing the page shows changed. */
    fun plan(next: AgentUiState): List<() -> String> {
        val prev = sent
        if (prev == null) {
            val build = snapshot(next)
            return listOf { AgentStateJson.event("state", build()) }
        }
        sent = next
        val out = ArrayList<() -> String>()
        seqs.keys.retainAll(next.tabs.map { it.id }.toSet())
        val window = next.meta.agent.contextWindow
        val before = prev.tabs.associateBy { it.id }
        val deltas = ArrayList<() -> String>()
        for (tab in next.tabs) {
            val old = before[tab.id]
            val staged = next.staged[tab.id].orEmpty()
            if (old == null) {
                val seq = bump(tab.id)
                out += { AgentStateJson.event("tab", AgentStateJson.tab(tab, staged, window, thumbUrl, seq)) }
                continue
            }
            val oldStaged = prev.staged[tab.id].orEmpty()
            if (old === tab && oldStaged == staged) continue
            val fieldsChanged = old.copy(lines = emptyList()) != tab.copy(lines = emptyList()) || oldStaged != staged
            val oldById = old.lines.associateBy { it.id }
            val upsert = tab.lines.filter { oldById[it.id] != it }
            val nextIds = tab.lines.map { it.id }
            val nextSet = nextIds.toHashSet()
            val remove = old.lines.map { it.id }.filter { it !in nextSet }
            // What the page ends up with after "drop, replace in place, append new ones": right unless a line moved.
            val expected = old.lines.map { it.id }.filter { it in nextSet } + nextIds.filter { it !in oldById }
            val order = if (expected != nextIds) nextIds else null
            if (!fieldsChanged && upsert.isEmpty() && remove.isEmpty() && order == null) continue
            val seq = bump(tab.id)
            deltas += {
                AgentStateJson.event(
                    "lines",
                    AgentStateJson.lines(
                        tabId = tab.id,
                        seq = seq,
                        fields = if (fieldsChanged) AgentStateJson.tabFields(tab, staged, window, thumbUrl, seq) else null,
                        upsert = upsert.map { AgentStateJson.line(it, thumbUrl) },
                        remove = remove,
                        order = order,
                    ),
                )
            }
        }
        val draftsDiffer = (next.meta.drafts.keys + pageDrafts.keys).any { next.meta.drafts[it].orEmpty() != pageDrafts[it].orEmpty() }
        if (draftsDiffer || prev.meta.stable() != next.meta.stable()) {
            pageDrafts = HashMap(next.meta.drafts)
            val m = next.meta
            out += { AgentStateJson.event("meta", AgentStateJson.meta(m)) }
        }
        if (prev.meta.listening != next.meta.listening || prev.meta.partial != next.meta.partial ||
            prev.meta.dictationError != next.meta.dictationError
        ) {
            val m = next.meta
            out += { AgentStateJson.event("voice", AgentStateJson.voice(m)) }
        }
        return out + deltas
    }

    /** [AgentMeta] without the parts that have their own events (dictation) or their own rule (drafts). */
    private fun AgentMeta.stable() = copy(drafts = emptyMap(), listening = false, partial = null, dictationError = null)
}
