package app.barebone.agent

import android.content.Context
import app.barebone.BareboneApp
import app.barebone.R
import app.barebone.workspace.AgentWorkspace
import app.barebone.workspace.MyAppsStore
import app.barebone.workspace.OpenTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** One row of a workspace's session history. */
data class SessionItem(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val busy: Boolean,
    val pending: Boolean,
    val unread: Boolean,
    /** False for the new chat that is not saved yet (it is saved on its first prompt). */
    val saved: Boolean,
)

data class AgentTabView(
    val id: String,
    val workspaceId: String?,
    val title: String,
    val empty: Boolean,
    val busy: Boolean,
    val pending: Boolean,
    /** The agent pasted a prompt into this tab's input and the user has not sent it yet. */
    val hasProposal: Boolean,
    val snippet: String?,
    val state: String,
    val lines: List<AgentLine>,
    val error: AgentError?,
    val pendingTools: List<PendingTool>,
    /** The session this tab shows, null for an untitled tab. */
    val sessionId: String? = null,
    val sessionTitle: String = "",
    /** The shown session has no messages yet: New chat has nothing to do. */
    val sessionBlank: Boolean = true,
    /** Saved sessions of this workspace, newest first, plus the unsaved new chat when it is the shown one. */
    val sessions: List<SessionItem> = emptyList(),
    /** Some session of this workspace finished or needs the user while they looked elsewhere. */
    val unread: Boolean = false,
    /** Same, for a session other than the shown one: the dot by the session name. */
    val unreadOther: Boolean = false,
    /** How full the shown session's context is, in tokens (as of its last turn). */
    val contextTokens: Int = 0,
)

/**
 * The harness's workspace tabs and their sessions. A tab is one workspace (Home or a my-app); each workspace has
 * saved sessions, and the tab shows one of them. Everything a session holds (transcript, model history, pending
 * approvals, error) is saved under `agent/sessions/<id>/` at the end of every turn, so a restart or a closed tab
 * loses nothing. A new chat is only saved on its first prompt. Home has a single session that can be cleared.
 */
object AgentSession {
    /**
     * The text of the last agent write the install rule refused
     * ([app.barebone.registry.InstallGate]); the agent panel shows it as a dialog and clears it.
     */
    val refused = MutableStateFlow<String?>(null)

    private const val KEEP_LINES = 400
    private const val BUSY_CODE = "session_busy"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val disk = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val lock = Any()

    @Volatile
    var panelOpen: Boolean = false
        private set

    /**
     * Whether the home screen is on screen. The panel stays "open" while the user is in Preview (its own task) or
     * another app, so the panel flag alone would swallow the done / needs-approval notification exactly when the user
     * has looked away.
     */
    @Volatile
    private var homeShown: Boolean = false

    private val store by lazy { AgentSessionStore(File(BareboneApp.instance.filesDir, "agent")) }
    private var loaded = false

    /** Saved sessions by id. */
    private val metas = LinkedHashMap<String, SessionMeta>()

    /** Sessions held in memory (the shown ones, running ones, and unsaved new chats), by session id. */
    private val runtimes = LinkedHashMap<String, SessionRuntime>()

    /** Tab id -> the session it shows. */
    private val current = HashMap<String, String>()

    /** Tabs whose input holds a prompt the agent pasted (sessions.open / sessions.propose / apps.create). */
    private val suggested = HashSet<String>()
    private var lastIndex: SavedIndex? = null

    private val _drafts = MutableStateFlow(mapOf<String, String>())

    /** The composer text per tab. It belongs to the tab, so it stays when the user switches sessions. */
    val drafts: StateFlow<Map<String, String>> = _drafts.asStateFlow()

    private val _tabs = MutableStateFlow(
        listOf(viewOf(OpenTab(AgentWorkspace.HOME_ID, AgentWorkspace.HOME_ID), null)),
    )
    val tabs: StateFlow<List<AgentTabView>>
        get() {
            ensureLoaded()
            return _tabs.asStateFlow()
        }

    val selectedId: StateFlow<String>
        get() {
            ensureLoaded()
            return workspace.selected
        }

    private val workspace get() = BareboneApp.instance.agentWorkspace
    private val myApps get() = BareboneApp.instance.myApps

    /** Reads the saved sessions and reopens the tabs the user had. Cheap: transcripts load when shown. */
    fun ensureLoaded() {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            store.listMeta().sortedByDescending { it.updatedAt }.forEach { metas[it.id] = it }
            val index = store.loadIndex()
            val open = index.tabs.filter { AgentWorkspace.isHomeSlug(it) || myApps.hasProject(it) }
            workspace.restore(open, index.selected)
            for ((ws, sid) in index.current) {
                val meta = metas[sid] ?: continue
                if (meta.workspace != ws) continue
                val tab = workspace.tabForWorkspace(ws) ?: continue
                current[tab.id] = sid
            }
            lastIndex = index
        }
        publish()
    }

    fun setPanelVisible(open: Boolean) {
        panelOpen = open
        if (open && homeShown) markSeen(workspace.selected.value)
    }

    fun setHomeShown(shown: Boolean) {
        homeShown = shown
        if (shown && panelOpen) markSeen(workspace.selected.value)
    }

    private fun showTab(id: String) {
        workspace.select(id)
        if (panelOpen && homeShown) markSeen(id)
    }

    /** The user is looking at [tabId]'s session: drop its dot and its notification. */
    private fun markSeen(tabId: String) {
        val sid = synchronized(lock) { current[tabId] } ?: return
        AgentNotify.cancelTab(BareboneApp.instance, sid)
        val meta = synchronized(lock) {
            val m = metas[sid]?.takeIf { it.unread }?.copy(unread = false) ?: return
            metas[sid] = m
            m
        }
        disk.launch { runCatching { store.saveMeta(meta) } }
        publish()
    }

    /**
     * Selects a tab. [id] can also be a workspace slug or a session id (a notification opens the session it is
     * about, reopening its workspace tab if it was closed).
     */
    fun select(id: String) {
        ensureLoaded()
        val sessionWs = synchronized(lock) { metas[id]?.workspace ?: runtimes[id]?.workspaceId }
        if (sessionWs != null) {
            openSession(id, sessionWs)
            return
        }
        val tab = workspace.tab(id)
            ?: runCatching { workspace.tabForWorkspace(id) }.getOrNull()
            ?: return
        showTab(tab.id)
        syncPreviewSlug()
        publish()
    }

    /** Show session [sessionId] in its workspace's tab: the history list's rows. */
    fun selectSession(sessionId: String) {
        val ws = synchronized(lock) { metas[sessionId]?.workspace ?: runtimes[sessionId]?.workspaceId } ?: return
        openSession(sessionId, ws)
    }

    private fun openSession(sessionId: String, ws: String) {
        val tabId = if (AgentWorkspace.isHomeSlug(ws)) {
            AgentWorkspace.HOME_ID
        } else {
            if (!myApps.hasProject(ws)) return
            workspace.openWorkspace(ws)
        }
        synchronized(lock) { current[tabId] = sessionId }
        showTab(tabId)
        syncPreviewSlug()
        publish()
    }

    fun openEmpty() {
        val id = workspace.openEmpty()
        showTab(id)
        syncPreviewSlug()
        publish()
    }

    /** Untitled tab picks a workspace. Its newest session (if any) comes back, like reopening a closed tab. */
    fun bind(tabId: String, slug: String) {
        val clean = MyAppsStore.requireSlug(slug)
        if (!myApps.hasProject(clean)) throw IllegalArgumentException("unknown app $clean")
        val existing = workspace.tabForWorkspace(clean)
        if (existing != null) {
            workspace.touchRecent(clean)
            showTab(existing.id)
            if (existing.id != tabId && workspace.tab(tabId)?.empty == true) {
                close(tabId)
            } else {
                syncPreviewSlug()
                publish()
            }
            return
        }
        workspace.bind(tabId, clean)
        showTab(tabId)
        syncPreviewSlug()
        publish()
    }

    fun open(slug: String, select: Boolean = false) {
        val clean = MyAppsStore.requireSlug(slug)
        if (!myApps.hasProject(clean)) throw IllegalArgumentException("unknown app $clean")
        val id = workspace.openWorkspace(clean)
        if (select) {
            showTab(id)
            syncPreviewSlug()
        }
        publish()
    }

    /**
     * Closes the tab only. Its sessions stay saved; reopening the workspace shows the newest. A session that is still
     * working keeps running and saves itself when it ends.
     */
    fun close(tabId: String) {
        if (AgentWorkspace.isHomeSlug(tabId)) return
        val ws = workspace.tab(tabId)?.workspaceId
        val idle = mutableListOf<SessionRuntime>()
        synchronized(lock) {
            current.remove(tabId)
            suggested.remove(tabId)
            if (ws != null) {
                runtimes.values.filter { it.workspaceId == ws && !it.busy }.forEach { idle += it }
                idle.forEach { runtimes.remove(it.id) }
            }
        }
        idle.forEach { it.harness?.close() }
        _drafts.value = _drafts.value - tabId
        runCatching { workspace.close(tabId) }
        syncPreviewSlug()
        publish()
    }

    /** The my-app is being deleted: close its tab and, with [deleteSessions], drop its saved sessions too. */
    fun closeWorkspace(slug: String, deleteSessions: Boolean = false) {
        ensureLoaded()
        workspace.forgetRecent(slug)
        workspace.tabForWorkspace(slug)?.let { close(it.id) }
        if (!deleteSessions) return
        val ids = synchronized(lock) { metas.values.filter { it.workspace == slug }.map { it.id } }
        ids.forEach { deleteSession(it, force = true) }
    }

    /**
     * A fresh chat in [tabId]'s workspace: nothing from other sessions comes along. There is only ever one unsaved new
     * chat; it becomes "Session n" (largest number + 1) and is saved on its first prompt. Home has no New chat.
     */
    fun newChat(tabId: String = workspace.selected.value) {
        val tab = workspace.tab(tabId) ?: return
        val ws = tab.workspaceId ?: return
        if (AgentWorkspace.isHomeSlug(ws)) return
        synchronized(lock) {
            val shown = current[tabId]?.let { runtimes[it] }
            if (shown != null && shown.meta == null) return
            val draft = runtimes.values.firstOrNull { it.workspaceId == ws && it.meta == null }
                ?: SessionRuntime(newSessionId(), ws).also { it.loaded = true; runtimes[it.id] = it }
            current[tabId] = draft.id
        }
        showTab(tabId)
        publish()
    }

    /** Home's single session starts over: the conversation is deleted and Home begins a clean one. */
    fun clearHome() {
        val sid = synchronized(lock) { current[AgentWorkspace.HOME_ID] } ?: return
        deleteSession(sid, force = true)
    }

    /**
     * Deletes a saved session (or drops an unsaved new chat). A working session is refused unless [force] (the
     * caller is clearing Home or deleting the app); it is stopped first. If the tab showed it, the tab moves to the
     * newest other session, or a new chat.
     */
    fun deleteSession(sessionId: String, force: Boolean = false) {
        val removed: SessionRuntime?
        synchronized(lock) {
            val rt = runtimes[sessionId]
            if (rt?.busy == true && !force) return
            removed = runtimes.remove(sessionId)
            metas.remove(sessionId)
            current.entries.filter { it.value == sessionId }.map { it.key }.forEach { current.remove(it) }
        }
        removed?.job?.cancel()
        removed?.harness?.close()
        AgentNotify.cancelTab(BareboneApp.instance, sessionId)
        disk.launch { runCatching { store.delete(sessionId) } }
        publish()
    }

    /**
     * The agent hands work to [slug]'s tab: [prompt] goes into that tab's input box for the user to read and send.
     * Nothing is sent. With [switchTo] the harness shows that tab.
     */
    fun paste(slug: String, prompt: String, switchTo: Boolean) {
        val clean = MyAppsStore.requireSlug(slug)
        if (!myApps.hasProject(clean)) throw IllegalArgumentException("unknown app $clean")
        val text = AgentTabRules.pasteFor(clean, prompt)
        scope.launch {
            val id = workspace.openWorkspace(clean)
            val old = _drafts.value[id].orEmpty()
            _drafts.value = _drafts.value + (id to if (old.isBlank()) text else "$old\n\n$text")
            synchronized(lock) { suggested += id }
            if (switchTo) {
                showTab(id)
                syncPreviewSlug()
            }
            publish()
        }
    }

    fun setDraft(tabId: String, text: String) {
        _drafts.value = _drafts.value + (tabId to text)
        if (text.isBlank() && synchronized(lock) { suggested.remove(tabId) }) publish()
    }

    /**
     * Sends a user message. The transcript shows the typed text and the attachments; the model gets the typed text
     * with text files inlined, images as data URLs and PDFs as file parts. A new chat is saved here, named from this
     * first prompt. False when nothing was sent (another session of the workspace is working): the composer keeps
     * the text.
     */
    fun send(
        context: Context,
        text: String,
        tabId: String = workspace.selected.value,
        attachments: List<AgentAttachment> = emptyList(),
    ): Boolean {
        val tab = workspace.tab(tabId) ?: return false
        val ws = tab.workspaceId ?: return false
        val rt: SessionRuntime
        synchronized(lock) {
            suggested.remove(tabId)
            rt = shownLocked(tabId, ws)
            // Two sessions writing the same workspace's files at once would undo each other's edits.
            val other = runtimes.values.firstOrNull { it.workspaceId == ws && it.busy && it.id != rt.id }
            if (other != null) {
                rt.error = AgentError(
                    BUSY_CODE,
                    "${titleLocked(other)} is still working in this workspace. Wait for it or stop it first.",
                )
            } else if (rt.meta == null) {
                val now = System.currentTimeMillis()
                val number = SessionRules.nextNumber(metas.values.filter { it.workspace == ws }.map { it.number })
                val name = SessionRules.nameFrom(text, number)
                rt.meta = SessionMeta(rt.id, ws, number, name, now, now).also { metas[rt.id] = it }
            }
            if (other != null) {
                publish()
                return false
            }
        }
        append(rt.id, AgentLine(id = newId(), role = "user", text = text, attachments = attachments))
        persist(rt.id)
        val images = attachments.filterIsInstance<AgentAttachment.Image>().map { it.dataUrl }
        val files = attachments.filterIsInstance<AgentAttachment.Pdf>().map { FilePart(it.name, it.dataUrl) }
        val textFiles = attachments.count { it is AgentAttachment.Text }
        val modelText = AgentAttachments.modelText(text, attachments)
        run(context, rt.id) { harness, onText, onTool, onReasoning ->
            harness.sendUser(modelText, text, images, files, textFiles, onText, onTool, onReasoning)
        }
        return true
    }

    fun apply(context: Context) {
        val rt = selectedRuntime() ?: return
        val batch = rt.pending
        if (batch.isEmpty()) return
        run(context, rt.id) { harness, onText, onTool, onReasoning ->
            harness.apply(batch, onText, onTool, onReasoning)
        }
    }

    fun reject(context: Context) {
        val rt = selectedRuntime() ?: return
        val batch = rt.pending
        if (batch.isEmpty()) return
        run(context, rt.id) { harness, onText, onTool, onReasoning ->
            harness.reject(batch, onText, onTool, onReasoning)
        }
    }

    fun answer(context: Context, answers: List<String>) {
        val rt = selectedRuntime() ?: return
        val batch = rt.pending
        if (batch.isEmpty()) return
        run(context, rt.id) { harness, onText, onTool, onReasoning ->
            harness.answer(batch, answers, onText, onTool, onReasoning)
        }
    }

    /**
     * Compacts the shown session now (the context menu's Compact): older turns become a summary, the recent tail
     * stays. Runs as a turn, so the session shows as working and the composer waits.
     */
    fun compact(context: Context) {
        val rt = selectedRuntime() ?: return
        if (rt.meta == null || rt.busy) return
        val window = BareboneApp.instance.configStore.config.value.agent.contextWindow.coerceAtLeast(1)
        run(context, rt.id) { harness, _, onTool, onReasoning ->
            val before = harness.contextTokens()
            onReasoning("Compacting…")
            if (harness.compactNow()) {
                val after = harness.contextTokens()
                onTool("Context compacted · ${before * 100 / window}% → ${after * 100 / window}%")
                TurnResult()
            } else {
                TurnResult(error = AgentError("compact_failed", "Couldn't compact: too little history, or the request failed."))
            }
        }
    }

    fun stop() {
        selectedRuntime()?.job?.cancel()
    }

    fun listText(): String = snapshot().filter { !it.empty }.joinToString("\n") { tab ->
        buildString {
            append(tab.workspaceId ?: tab.id)
            append('\t')
            append(tab.title)
            append('\t')
            append(tab.state)
            if (tab.pending) append("\tpending")
            if (tab.hasProposal) append("\tsuggestion")
            tab.snippet?.let { append('\t').append(it) }
        }
    }

    fun readText(slug: String): String {
        val tab = workspace.tabForWorkspace(slug)
            ?: throw IllegalArgumentException("tab $slug is not open")
        val lines = synchronized(lock) { current[tab.id]?.let { runtimes[it] }?.lines.orEmpty() }
        return AgentTabRules.transcript(lines)
    }

    fun statusSystemLine(): String {
        val others = snapshot().filter { !it.empty && it.workspaceId != AgentWorkspace.HOME_ID }
        if (others.isEmpty()) {
            return "Open sessions: Home only. To build a new my-app, call apps.create with a prompt; that tab opens with the prompt in its input box for the user to send. sessions.open with a prompt does the same for an existing my-app. sessions.propose leaves the prompt there without switching."
        }
        return buildString {
            append("Open sessions:\n")
            for (tab in others) {
                append("- ${tab.workspaceId} (${tab.title}): ${tab.state}")
                tab.snippet?.let { append(" — ").append(it) }
                append('\n')
            }
            append("You may sessions.list, sessions.read, sessions.open, and sessions.propose. sessions.open with a prompt puts it in that tab's input box, switches to it and ends your turn; sessions.propose puts it there without switching. Nothing is sent until the user sends it.")
        }
    }

    private fun selectedRuntime(): SessionRuntime? {
        val tabId = workspace.selected.value
        val ws = workspace.tab(tabId)?.workspaceId ?: return null
        return synchronized(lock) { shownLocked(tabId, ws) }
    }

    /** The session [tabId] shows: the remembered one, else the workspace's newest, else a new chat. */
    private fun shownLocked(tabId: String, ws: String): SessionRuntime {
        current[tabId]?.let { sid ->
            runtimes[sid]?.let { return loadLocked(it) }
            if (metas[sid] != null) return loadLocked(runtimes.getOrPut(sid) { SessionRuntime(sid, ws) })
        }
        val newest = metas.values.filter { it.workspace == ws }.maxByOrNull { it.updatedAt }
        val rt = if (newest != null) {
            runtimes.getOrPut(newest.id) { SessionRuntime(newest.id, ws) }
        } else {
            runtimes.values.firstOrNull { it.workspaceId == ws && it.meta == null }
                ?: SessionRuntime(newSessionId(), ws).also { it.loaded = true; runtimes[it.id] = it }
        }
        current[tabId] = rt.id
        return loadLocked(rt)
    }

    /** Reads a saved session's transcript, approvals and error from disk the first time it is shown. */
    private fun loadLocked(rt: SessionRuntime): SessionRuntime {
        if (rt.loaded) return rt
        rt.loaded = true
        rt.meta = metas[rt.id]
        val state = runCatching { store.loadState(rt.id) }.getOrElse { SavedState() }
        rt.lines = state.lines.map { AgentSessionStore.fromSaved(it, AgentImages::thumbFromDataUrl) }
        rt.pending = state.pending.mapNotNull { AgentSessionStore.fromSaved(it) }
        rt.error = state.error?.let { AgentSessionStore.fromSaved(it) }
        rt.savedHistory = state.history
        // Sessions saved before the count was kept: estimate from the history alone (no system prompt or tools).
        rt.contextTokens = state.contextTokens.takeIf { it > 0 }
            ?: if (state.history.isEmpty()) 0 else AgentContext.estimateRequest(state.history, emptyList())
        rt.promptTokens = state.promptTokens
        return rt
    }

    /** Writes the session to disk off the main thread. Only saved sessions (a first prompt was sent) are written. */
    private fun persist(sessionId: String) {
        val (meta, state) = synchronized(lock) {
            val rt = runtimes[sessionId] ?: return
            val m = rt.meta ?: return
            val updated = m.copy(updatedAt = System.currentTimeMillis())
            rt.meta = updated
            metas[sessionId] = updated
            updated to SavedState(
                lines = rt.lines.map { AgentSessionStore.toSaved(it) },
                history = rt.harness?.historyToSave() ?: rt.savedHistory.orEmpty(),
                pending = rt.pending.map { AgentSessionStore.toSaved(it) },
                error = rt.error?.takeIf { it.code != BUSY_CODE }?.let { AgentSessionStore.toSaved(it) },
                contextTokens = rt.contextTokens,
                promptTokens = rt.harness?.promptTokens ?: rt.promptTokens,
            )
        }
        disk.launch {
            runCatching {
                store.saveMeta(meta)
                store.saveState(meta.id, state)
            }
        }
    }

    private fun run(
        context: Context,
        sessionId: String,
        block: suspend (
            AgentHarness,
            onText: suspend (String) -> Unit,
            onTool: suspend (String) -> Unit,
            onReasoning: suspend (String) -> Unit,
        ) -> TurnResult,
    ) {
        val app = context.applicationContext
        val rt: SessionRuntime
        val gen: Int
        val instance: AgentHarness
        synchronized(lock) {
            rt = runtimes[sessionId] ?: return
            if (runtimes.values.any { it.workspaceId == rt.workspaceId && it.busy && it.id != rt.id }) return
            rt.job?.cancel()
            gen = ++rt.generation
            rt.busy = true
            rt.error = null
            rt.pending = emptyList()
            instance = rt.harness ?: AgentHarness(app, rt.workspaceId, AgentLog.create(app, rt.workspaceId, rt.id)).also { h ->
                rt.savedHistory?.let { saved ->
                    if (saved.isNotEmpty()) {
                        h.restore(saved, rt.lines.lastOrNull { it.role == "user" }?.text.orEmpty(), rt.promptTokens)
                    }
                }
                rt.savedHistory = null
                rt.harness = h
            }
        }
        publish()
        val sid = rt.id
        var streamId: String? = null
        var reasoningId: String? = null
        rt.job = scope.launch(Dispatchers.IO) {
            var notify: Pair<String, String>? = null
            try {
                withContext(Dispatchers.Main.immediate) {
                    val id = newId()
                    reasoningId = id
                    append(sid, AgentLine(id = id, role = "reasoning", text = "Thinking…"))
                }
                val onText: suspend (String) -> Unit = { text ->
                    if (text.isNotBlank()) {
                        withContext(Dispatchers.Main.immediate) {
                            val lines = linesOf(sid)
                            val last = lines.lastOrNull()
                            val existing = streamId
                            if (existing == null || last?.role == "tool" || last?.role == "reasoning") {
                                val id = newId()
                                streamId = id
                                append(sid, AgentLine(id = id, role = "assistant", text = text))
                            } else {
                                replaceLine(sid, existing, text)
                            }
                        }
                    }
                }
                val onTool: suspend (String) -> Unit = { hint ->
                    if (hint.isNotBlank()) {
                        withContext(Dispatchers.Main.immediate) {
                            append(sid, AgentLine(id = newId(), role = "tool", text = hint))
                        }
                    }
                }
                val onReasoning: suspend (String) -> Unit = { text ->
                    if (text.isNotBlank()) {
                        withContext(Dispatchers.Main.immediate) {
                            val lines = linesOf(sid)
                            val last = lines.lastOrNull()
                            val existing = reasoningId
                            if (existing == null || last?.role == "tool" || last?.role == "assistant") {
                                val id = newId()
                                reasoningId = id
                                append(sid, AgentLine(id = id, role = "reasoning", text = text))
                            } else {
                                replaceLine(sid, existing, text)
                            }
                        }
                    }
                }
                val result = block(instance, onText, onTool, onReasoning)
                withContext(Dispatchers.Main.immediate) {
                    setError(sid, result.error)
                    val id = streamId
                    val current = linesOf(sid)
                    val idx = id?.let { current.indexOfFirst { line -> line.id == it } } ?: -1
                    if (idx >= 0) {
                        val line = current[idx]
                        val next = when {
                            line.text.isBlank() && result.text.isNullOrBlank() ->
                                current.filterIndexed { i, _ -> i != idx }
                            line.text.isBlank() && !result.text.isNullOrBlank() ->
                                cap(current.toMutableList().also { it[idx] = line.copy(text = result.text!!) })
                            else -> current
                        }
                        setLines(sid, next)
                    } else if (!result.text.isNullOrBlank()) {
                        append(sid, AgentLine(id = newId(), role = "assistant", text = result.text))
                    }
                    setPending(sid, result.pending)
                }
                notify = doneMessage(sid, result)
            } catch (e: CancellationException) {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    val id = streamId
                    val current = linesOf(sid)
                    val idx = id?.let { s -> current.indexOfFirst { it.id == s } } ?: -1
                    if (idx >= 0 && current[idx].text.isBlank()) {
                        setLines(sid, current.filterIndexed { i, _ -> i != idx })
                    }
                }
                throw e
            } catch (t: Throwable) {
                val err = AgentError.from(t)
                instance.log.error(err)
                withContext(Dispatchers.Main.immediate) { setError(sid, err) }
                notify = notifyTitle(sid) to err.display()
            } finally {
                if (gen != generationOf(sid)) return@launch
                val tokens = runCatching { instance.contextTokens() }.getOrNull()
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (tokens != null) synchronized(lock) { runtimes[sid]?.contextTokens = tokens }
                    setBusy(sid, false)
                    setLines(
                        sid,
                        cap(linesOf(sid).filterNot { it.role == "reasoning" && (it.text == "Thinking…" || it.text == "Compacting…") }),
                    )
                    // DEVICE-UNCHECKED (agent sessions): finish a turn in a session you are not looking at (another
                    // session, tab, Preview or app); its row and the session name should get the accent dot, and
                    // the dot should go once you open that session.
                    val shownTab = workspace.selected.value
                    val watching = synchronized(lock) { current[shownTab] == sid }
                    val visible = homeShown && panelOpen && watching
                    if (notify != null && !visible) {
                        synchronized(lock) {
                            metas[sid]?.let { m ->
                                val unread = m.copy(unread = true)
                                metas[sid] = unread
                                runtimes[sid]?.meta = unread
                            }
                        }
                        publish()
                    }
                    if (notify != null && (!visible || AgentNotify.screenLocked(app))) {
                        AgentNotify.postDone(app, notify.first, notify.second, sid)
                    }
                    persist(sid)
                }
            }
        }
    }

    private fun doneMessage(sessionId: String, result: TurnResult): Pair<String, String>? {
        val app = BareboneApp.instance
        val title = notifyTitle(sessionId)
        val err = result.error
        if (err != null) return title to err.display()
        if (result.pending.isNotEmpty()) return title to app.getString(R.string.agent_notify_pending)
        val text = linesOf(sessionId).lastOrNull { it.role == "assistant" && it.text.isNotBlank() }?.text
            ?: result.text.orEmpty()
        val snippet = text.trim().replace("\n", " ").take(80)
        if (snippet.isBlank()) return title to app.getString(R.string.agent_notify_done)
        return title to snippet
    }

    private fun notifyTitle(sessionId: String): String {
        val base = BareboneApp.instance.getString(R.string.agent_notify_title)
        val ws = synchronized(lock) { runtimes[sessionId]?.workspaceId } ?: return base
        if (AgentWorkspace.isHomeSlug(ws)) return base
        val app = runCatching { myApps.readManifest(ws).name }.getOrNull() ?: ws
        return "$base · $app"
    }

    private fun append(sessionId: String, line: AgentLine) {
        setLines(sessionId, cap(linesOf(sessionId) + line))
    }

    private fun replaceLine(sessionId: String, id: String, text: String) {
        val current = linesOf(sessionId)
        val lastLine = current.lastOrNull()
        val next = if (lastLine?.id == id) {
            cap(current.dropLast(1) + lastLine.copy(text = text))
        } else {
            cap(current.map { if (it.id == id) it.copy(text = text) else it })
        }
        setLines(sessionId, next)
    }

    private fun linesOf(sessionId: String): List<AgentLine> =
        synchronized(lock) { runtimes[sessionId]?.lines.orEmpty() }

    private fun generationOf(sessionId: String): Int =
        synchronized(lock) { runtimes[sessionId]?.generation ?: -1 }

    private fun setLines(sessionId: String, lines: List<AgentLine>) {
        synchronized(lock) { runtimes[sessionId]?.lines = lines }
        publish()
    }

    private fun setBusy(sessionId: String, busy: Boolean) {
        synchronized(lock) { runtimes[sessionId]?.busy = busy }
        publish()
    }

    private fun setError(sessionId: String, error: AgentError?) {
        synchronized(lock) { runtimes[sessionId]?.error = error }
        publish()
    }

    private fun setPending(sessionId: String, pending: List<PendingTool>) {
        synchronized(lock) { runtimes[sessionId]?.pending = pending }
        publish()
    }

    fun syncPreviewSlug() {
        ensureLoaded()
        val workspaceId = workspace.selectedTab()?.workspaceId
        if (workspaceId == null || AgentWorkspace.isHomeSlug(workspaceId) || !myApps.hasProject(workspaceId)) {
            myApps.close()
            return
        }
        myApps.open(workspaceId)
    }

    private fun snapshot(): List<AgentTabView> {
        val open = workspace.tabs.value.ifEmpty {
            listOf(OpenTab(AgentWorkspace.HOME_ID, AgentWorkspace.HOME_ID))
        }
        return synchronized(lock) {
            open.map { tab ->
                val ws = tab.workspaceId
                viewOf(tab, if (ws == null || !loaded) null else shownLocked(tab.id, ws))
            }
        }
    }

    private fun publish() {
        _tabs.value = snapshot()
        saveIndexIfChanged()
    }

    private fun saveIndexIfChanged() {
        val index = synchronized(lock) {
            if (!loaded) return
            val tabs = workspace.tabs.value.mapNotNull { it.workspaceId }
            val selectedWs = workspace.selectedTab()?.workspaceId
            val shown = workspace.tabs.value.mapNotNull { tab ->
                val ws = tab.workspaceId ?: return@mapNotNull null
                val sid = current[tab.id]?.takeIf { metas.containsKey(it) } ?: return@mapNotNull null
                ws to sid
            }.toMap()
            SavedIndex(tabs, selectedWs, shown).takeIf { it != lastIndex }?.also { lastIndex = it }
        } ?: return
        disk.launch { runCatching { store.saveIndex(index) } }
    }

    /** Called with [lock] held (or before anything is loaded, with no runtime). */
    private fun viewOf(tab: OpenTab, rt: SessionRuntime?): AgentTabView {
        val lines = rt?.lines.orEmpty()
        val busy = rt?.busy == true
        val pendingTools = rt?.pending.orEmpty()
        val proposal = tab.id in suggested && _drafts.value[tab.id].orEmpty().isNotBlank()
        val ws = tab.workspaceId
        val sessions = if (ws == null || rt == null) emptyList() else sessionItemsLocked(ws, rt)
        return AgentTabView(
            id = tab.id,
            workspaceId = ws,
            title = titleOf(tab),
            empty = tab.empty,
            busy = busy,
            pending = pendingTools.isNotEmpty(),
            hasProposal = proposal,
            snippet = AgentTabRules.snippet(lines),
            state = AgentTabRules.tabState(busy, pendingTools.isNotEmpty(), proposal),
            lines = lines,
            error = rt?.error,
            pendingTools = pendingTools,
            sessionId = rt?.id,
            sessionTitle = rt?.let { titleLocked(it) }.orEmpty(),
            sessionBlank = rt == null || (rt.meta == null && lines.isEmpty()),
            sessions = sessions,
            unread = sessions.any { it.unread },
            unreadOther = sessions.any { it.unread && it.id != rt?.id },
            contextTokens = rt?.contextTokens ?: 0,
        )
    }

    private fun sessionItemsLocked(ws: String, shown: SessionRuntime): List<SessionItem> {
        val saved = metas.values.filter { it.workspace == ws }.sortedByDescending { it.updatedAt }.map { m ->
            val r = runtimes[m.id]
            SessionItem(m.id, m.name, m.updatedAt, r?.busy == true, r?.pending?.isNotEmpty() == true, m.unread, true)
        }
        if (shown.meta != null) return saved
        return listOf(SessionItem(shown.id, titleLocked(shown), System.currentTimeMillis(), false, false, false, false)) + saved
    }

    private fun titleLocked(rt: SessionRuntime): String {
        // Home has one session, so it is just "Home", never "Session 1" or its first prompt.
        if (AgentWorkspace.isHomeSlug(rt.workspaceId)) return "Home"
        rt.meta?.let { return it.name }
        val number = SessionRules.nextNumber(metas.values.filter { it.workspace == rt.workspaceId }.map { it.number })
        return SessionRules.placeholder(number)
    }

    private fun titleOf(tab: OpenTab): String {
        val workspaceId = tab.workspaceId ?: return "Untitled"
        if (AgentWorkspace.isHomeSlug(workspaceId)) return "Home"
        return runCatching { myApps.readManifest(workspaceId).name }.getOrNull() ?: workspaceId
    }

    private fun cap(lines: List<AgentLine>): List<AgentLine> =
        if (lines.size <= KEEP_LINES) lines else lines.takeLast(KEEP_LINES)

    private fun newId(): String = System.nanoTime().toString()

    private fun newSessionId(): String = UUID.randomUUID().toString()

    private class SessionRuntime(val id: String, val workspaceId: String) {
        /** Null for the new chat until its first prompt. */
        var meta: SessionMeta? = null
        var loaded: Boolean = false
        var harness: AgentHarness? = null
        /** Saved model history waiting for the harness, which is built on the session's next turn. */
        var savedHistory: List<ChatMessage>? = null
        var job: Job? = null
        var generation: Int = 0
        var lines: List<AgentLine> = emptyList()
        var busy: Boolean = false
        var error: AgentError? = null
        var pending: List<PendingTool> = emptyList()
        var contextTokens: Int = 0
        /** Saved provider prompt count, for the harness built on resume. */
        var promptTokens: Int? = null
    }
}
