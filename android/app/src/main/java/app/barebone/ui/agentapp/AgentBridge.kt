package app.barebone.ui.agentapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.barebone.BareboneApp
import app.barebone.agent.AgentAttachments
import app.barebone.agent.AgentModelChoices
import app.barebone.agent.AgentSession
import app.barebone.agent.AgentTabView
import app.barebone.agent.OpenRouterSignIn
import app.barebone.agent.ToolKind
import app.barebone.config.Toml
import app.barebone.config.parseAgent
import app.barebone.ui.settings.AgentPasteKeyActivity
import app.barebone.ui.settings.SettingsActivity
import app.barebone.ui.settings.SettingsBridge
import app.barebone.ui.settings.SettingsBridge.Companion.optBool
import app.barebone.ui.settings.SettingsBridge.Companion.optStr
import app.barebone.ui.settings.SettingsBridge.Companion.reqBool
import app.barebone.ui.settings.SettingsBridge.Companion.reqStr
import app.barebone.ui.workspace.WorkspaceLaunchActivity
import app.barebone.workspace.MyAppsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * What the agent page needs from the screen that hosts it: things that want an Activity (pickers, permission
 * dialogs, the preview view). [AgentActivity] implements it; the JVM tests use a stub that is never reached because
 * a call is validated before it touches anything.
 */
interface AgentHost {
    val context: Context

    /** Opens the system picker for [kind] (`photos` or `files`) taking at most [room] files; empty when cancelled. */
    suspend fun pick(kind: String, room: Int): List<Uri>

    /** Android's All files access screen; true when the files can be read after it. */
    suspend fun requestAllFilesAccess(): Boolean

    /** RECORD_AUDIO is asked here when needed, then listening starts; every failure lands in `state.dictationError`. */
    fun voiceStart(tabId: String)
    fun voiceStop()
    fun voiceCancel()

    /** POST_NOTIFICATIONS, once per process. */
    fun askNotifications()

    fun previewOpen(slug: String)
    fun previewClose()

    fun toast(text: String)

    /** The page set [tabId]'s draft to [text]: the page already has it, so it is not pushed back as news. */
    fun onPageDraft(tabId: String, text: String)

    /** A full snapshot of what the page shows (for `state.get`). */
    suspend fun snapshot(): JsonObject
}

/**
 * The methods of the Barebone agent page (`assets/agent-app/`), one entry per name. The page reaches this only through
 * the `bbAgent` message channel [AgentActivity] adds to its own WebView; no web app or agent-made app has it.
 *
 * Wire format, error codes and helpers are the Settings page's ([SettingsBridge]); [call] validates a call's params
 * before it touches anything, so a bad call changes nothing. Calls run on the main thread, like the sheet's callbacks
 * did, because [AgentSession] is written for it.
 */
class AgentBridge(private val host: AgentHost) {
    private val handlers: Map<String, suspend (JsonObject) -> JsonElement> = mapOf(
        "state.get" to h { _ -> host.snapshot() },
        "send" to h(this::send),
        "stop" to h { _ -> host.voiceCancel(); AgentSession.stop(); JsonNull },
        "apply" to h { _ -> resolvePending { AgentSession.apply(host.context) } },
        "reject" to h { _ -> resolvePending { AgentSession.reject(host.context) } },
        "answer" to h(this::answer),
        "consent" to h { p ->
            val allow = p.reqBool("allow")
            resolvePending { if (allow) AgentSession.apply(host.context) else AgentSession.reject(host.context) }
        },
        "compact" to h { _ ->
            val tab = selected()
            if (tab.busy) throw SettingsBridge.Failure("unavailable", "The agent is working")
            AgentSession.compact(host.context)
            JsonNull
        },
        "newChat" to h { p -> val tab = tabOf(p.reqStr("tabId")); AgentSession.newChat(tab.id); JsonNull },
        "clearHome" to h { _ -> AgentSession.clearHome(); JsonNull },
        "select" to h { p -> AgentSession.select(p.reqStr("id")); JsonNull },
        "selectSession" to h { p -> AgentSession.selectSession(p.reqStr("id")); JsonNull },
        "deleteSession" to h { p -> AgentSession.deleteSession(p.reqStr("id")); JsonNull },
        "openEmpty" to h { _ -> AgentSession.openEmpty(); JsonNull },
        "bind" to h(this::bind),
        "open" to h { p ->
            val slug = slugOf(p.reqStr("slug"))
            AgentSession.open(slug, select = true)
            JsonNull
        },
        "close" to h { p ->
            val id = p.reqStr("tabId")
            tabOf(id)
            AgentStaging.clear(id)
            AgentSession.close(id)
            JsonNull
        },
        "createWorkspace" to h(this::createWorkspace),
        "setDraft" to h { p ->
            val id = p.reqStr("tabId")
            val text = p.reqStr("text", allowEmpty = true)
            tabOf(id)
            host.onPageDraft(id, text)
            AgentSession.setDraft(id, text)
            JsonNull
        },
        "dismissRefused" to h { _ -> AgentSession.refused.value = null; JsonNull },
        "markSeen" to h { p -> val tab = tabOf(p.reqStr("tabId")); AgentSession.markSeen(tab.id); JsonNull },
        "attach.pick" to h(this::attachPick),
        "attach.remove" to h { p ->
            val tab = p.reqStr("tabId")
            val id = p.reqStr("id").toLongOrNull() ?: throw SettingsBridge.Failure("bad_params", "id must be an attachment id")
            AgentStaging.remove(tab, id)
            JsonNull
        },
        "voice.start" to h { p ->
            val tab = tabOf(p.reqStr("tabId"))
            if (tab.busy || tab.pending) throw SettingsBridge.Failure("unavailable", "The agent is busy")
            host.voiceStart(tab.id)
            JsonNull
        },
        "voice.stop" to h { _ -> host.voiceStop(); JsonNull },
        "settings.set" to h(this::settingsSet),
        // Starts the OpenRouter flow directly; the result reaches the page through the signed-in state push, and a
        // failure as a toast. The key itself never leaves native code.
        "signIn" to h { _ -> OpenRouterSignIn.startNotifying(host.context); JsonNull },
        "pasteKey" to h { _ ->
            host.context.startActivity(Intent(host.context, AgentPasteKeyActivity::class.java))
            JsonNull
        },
        "preview.open" to h { p ->
            val slug = slugOf(p.reqStr("slug"))
            val selected = selected()
            if (selected.workspaceId != slug) {
                val tab = AgentSession.tabs.value.firstOrNull { it.workspaceId == slug }
                    ?: throw SettingsBridge.Failure("not_found", "no open tab for $slug")
                AgentSession.select(tab.id)
            }
            if (selected().busy) throw SettingsBridge.Failure("unavailable", "The agent is working")
            host.previewOpen(slug)
            JsonNull
        },
        "preview.close" to h { _ -> host.previewClose(); JsonNull },
        "app.open" to h { p ->
            val slug = slugOf(p.reqStr("slug"))
            if (!BareboneApp.instance.myApps.hasProject(slug)) throw SettingsBridge.Failure("not_found", "unknown app $slug")
            host.context.startActivity(WorkspaceLaunchActivity.intent(host.context, slug))
            JsonNull
        },
        "notifications.ask" to h { _ -> host.askNotifications(); JsonNull },
        "copy" to h { p ->
            val text = p.reqStr("text", allowEmpty = true)
            val clipboard = host.context.getSystemService(ClipboardManager::class.java)
                ?: throw SettingsBridge.Failure("unavailable", "no clipboard")
            clipboard.setPrimaryClip(ClipData.newPlainText("Barebone agent", text))
            JsonNull
        },
        "open.url" to h(this::openUrl),
        "open.settings" to h { _ -> host.context.startActivity(SettingsActivity.intent(host.context, "agent")); JsonNull },
    )

    private fun h(block: suspend (JsonObject) -> JsonElement): suspend (JsonObject) -> JsonElement = block

    /** Every method name; the page and the tests are checked against this list. */
    val methods: Set<String> get() = handlers.keys

    suspend fun call(method: String, params: JsonObject): SettingsBridge.Outcome {
        val handler = handlers[method] ?: return SettingsBridge.Outcome.Err("unknown_method", "unknown method: $method")
        return try {
            SettingsBridge.Outcome.Ok(handler(params))
        } catch (e: SettingsBridge.Failure) {
            SettingsBridge.Outcome.Err(e.code, e.message ?: e.code)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            SettingsBridge.Outcome.Err("bad_params", e.message ?: "bad params")
        } catch (e: Exception) {
            SettingsBridge.Outcome.Err("failed", e.message ?: "Could not finish")
        }
    }

    // ---- lookups ----

    private fun tabOf(id: String): AgentTabView =
        AgentSession.tabs.value.firstOrNull { it.id == id } ?: throw SettingsBridge.Failure("not_found", "no tab $id")

    private fun selected(): AgentTabView {
        val tabs = AgentSession.tabs.value
        val id = AgentSession.selectedId.value
        return tabs.firstOrNull { it.id == id } ?: tabs.first()
    }

    private fun slugOf(raw: String): String =
        try {
            MyAppsStore.requireSlug(raw)
        } catch (e: IllegalArgumentException) {
            throw SettingsBridge.Failure("bad_params", e.message ?: "bad slug")
        }

    // ---- turns ----

    /**
     * The composer's Send: the typed text and this tab's staged files. Cleared only once it went out; a session of
     * the workspace that is still working refuses it (`sent` false) and the page keeps the text.
     */
    private suspend fun send(p: JsonObject): JsonElement {
        val tabId = p.reqStr("tabId")
        val text = p.reqStr("text", allowEmpty = true).trim()
        val tab = tabOf(tabId)
        val picked = AgentStaging.of(tabId)
        if (text.isEmpty() && picked.isEmpty()) throw SettingsBridge.Failure("bad_params", "nothing to send")
        if (tab.busy) throw SettingsBridge.Failure("unavailable", "The agent is working")
        if (tab.pending) throw SettingsBridge.Failure("unavailable", "Answer the pending step first")
        if (tab.empty) throw SettingsBridge.Failure("unavailable", "Open a workspace first")
        host.voiceCancel()
        val sent = AgentSession.send(host.context, text, tabId, picked)
        if (sent) {
            AgentSession.setDraft(tabId, "")
            AgentStaging.clear(tabId)
            host.askNotifications()
        }
        return buildJsonObject { put("sent", sent) }
    }

    /** Apply, Reject, Allow and Don't allow: act on the selected tab's waiting step, only while it is idle. */
    private fun resolvePending(act: () -> Unit): JsonElement {
        val tab = selected()
        if (tab.pendingTools.isEmpty()) throw SettingsBridge.Failure("unavailable", "Nothing is waiting")
        if (tab.busy) throw SettingsBridge.Failure("unavailable", "The agent is working")
        act()
        return JsonNull
    }

    private suspend fun answer(p: JsonObject): JsonElement {
        val raw = p["answers"] as? JsonArray ?: throw SettingsBridge.Failure("bad_params", "answers must be a list of strings")
        val answers = raw.map { el ->
            (el as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw SettingsBridge.Failure("bad_params", "answers must be a list of strings")
        }
        val tab = selected()
        if (tab.pendingTools.none { it.kind == ToolKind.QUESTION }) throw SettingsBridge.Failure("unavailable", "No question is waiting")
        if (tab.busy) throw SettingsBridge.Failure("unavailable", "The agent is working")
        if (answers.size != tab.pendingTools.size) {
            throw SettingsBridge.Failure("bad_params", "expected ${tab.pendingTools.size} answers, got ${answers.size}")
        }
        AgentSession.answer(host.context, answers)
        return JsonNull
    }

    // ---- workspaces ----

    /**
     * An untitled tab picks a workspace. A folder from `Documents/myapps` that is not a workspace yet is copied in
     * first (asking for All files access when the build needs it); the call waits for that.
     */
    private suspend fun bind(p: JsonObject): JsonElement {
        val tabId = p.reqStr("tabId")
        val slug = slugOf(p.reqStr("slug"))
        tabOf(tabId)
        var target = slug
        if (AgentWorkspaces.isSharedFolder(host.context, slug)) {
            val folders = app.barebone.flavor.FlavorFeatures.sharedFolders
            if (folders != null && !folders.canRead() && !host.requestAllFilesAccess()) {
                throw SettingsBridge.Failure("unavailable", "Allow All files access to open folders from your phone")
            }
            target = try {
                AgentWorkspaces.importShared(host.context, slug)
            } catch (e: Exception) {
                throw SettingsBridge.Failure("failed", e.message ?: "Could not open $slug")
            }
        }
        try {
            AgentSession.bind(tabId, target)
        } catch (e: IllegalArgumentException) {
            throw SettingsBridge.Failure("not_found", e.message ?: "unknown app $target")
        }
        return JsonNull
    }

    /** New workspace: the name is checked before anything is written, so the text field can show the reason. */
    private suspend fun createWorkspace(p: JsonObject): JsonElement {
        val name = p.reqStr("name")
        val slug = try {
            AgentWorkspaces.newSlug(name)
        } catch (e: IllegalArgumentException) {
            throw SettingsBridge.Failure("bad_params", e.message ?: "bad name")
        }
        val created = try {
            AgentWorkspaces.create(slug)
        } catch (e: Exception) {
            throw SettingsBridge.Failure("failed", e.message ?: "Could not create $slug")
        }
        val shown = selected()
        val tabId = if (shown.empty) shown.id else {
            AgentSession.openEmpty()
            AgentSession.selectedId.value
        }
        AgentSession.bind(tabId, created)
        return buildJsonObject { put("slug", created) }
    }

    // ---- attachments ----

    /**
     * Picks files for [tabId]'s next message with the system picker and loads them with [AgentAttachments.load] (its
     * caps and checks). Files that were refused come back as `problems`, and are also shown as one toast, as the sheet did.
     */
    private suspend fun attachPick(p: JsonObject): JsonElement {
        val tabId = p.reqStr("tabId")
        val kind = p.reqStr("kind")
        if (kind != "photos" && kind != "files") throw SettingsBridge.Failure("bad_params", "kind must be photos or files")
        tabOf(tabId)
        val room = AgentStaging.room(tabId)
        if (room == 0) throw SettingsBridge.Failure("unavailable", "Up to ${AgentAttachments.MAX_ATTACHMENTS} attachments per message")
        val uris = host.pick(kind, room)
        val problems = mutableListOf<String>()
        var added = 0
        if (uris.size > room) problems += "Up to ${AgentAttachments.MAX_ATTACHMENTS} attachments per message"
        for (uri in uris.take(room)) {
            when (val r = AgentAttachments.load(host.context, uri)) {
                is AgentAttachments.Result.Ok -> if (AgentStaging.add(tabId, r.attachment)) added += 1 else break
                is AgentAttachments.Result.Rejected -> problems += r.reason
            }
        }
        if (problems.isNotEmpty()) host.toast(problems.joinToString("\n"))
        return buildJsonObject {
            put("added", added)
            putJsonArray("problems") { problems.forEach { add(JsonPrimitive(it)) } }
        }
    }

    // ---- settings ----

    /** The model line's menus: each change is saved to agent.toml at once, keeping the other keys. */
    private suspend fun settingsSet(p: JsonObject): JsonElement {
        val model = p.optStr("model")?.trim()
        val effort = p.optStr("effort")
        val fast = p.optBool("fast")
        if (model == null && effort == null && fast == null) throw SettingsBridge.Failure("bad_params", "nothing to change")
        if (model != null && AgentModelChoices.find(model) == null) throw SettingsBridge.Failure("bad_params", "unknown model: $model")
        if (effort != null && effort !in AgentModelChoices.EFFORTS) {
            throw SettingsBridge.Failure("bad_params", "effort must be one of ${AgentModelChoices.EFFORTS}")
        }
        val store = BareboneApp.instance.configStore
        withContext(Dispatchers.IO) {
            val agent = parseAgent(Toml.parse(runCatching { store.read("agent.toml") }.getOrDefault("")))
            val next = agent.copy(model = model ?: agent.model, effort = effort ?: agent.effort, fast = fast ?: agent.fast)
            store.write("agent.toml", next.toToml())
        }
        return JsonNull
    }

    private suspend fun openUrl(p: JsonObject): JsonElement {
        val uri = Uri.parse(p.reqStr("url"))
        if (uri.scheme != "https" || uri.host.isNullOrEmpty()) throw SettingsBridge.Failure("bad_params", "only https links open")
        host.context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        return JsonNull
    }
}
