package app.barebone.ui.agentapp

import app.barebone.BareboneApp
import app.barebone.agent.AgentSession
import app.barebone.workspace.AgentWorkspace
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * Everything the page shows, gathered from the engine ([AgentSession]), the config and the screen's own state
 * (listening, preview, workspaces lists, permissions). [read] is one consistent snapshot on the main thread;
 * [changes] fires whenever any part of it may have changed.
 */
class AgentUiModel(
    private val preview: AgentPreviewController,
    private val voice: AgentVoice,
) {
    val workspaces = MutableStateFlow(WorkspacesView.EMPTY)
    val notificationsAllowed = MutableStateFlow(true)
    val signedIn = MutableStateFlow(false)

    /** The key store was read ([signedIn] is real); it is read off the main thread, so the first push waits for it. */
    val keyKnown = MutableStateFlow(false)

    fun read(): AgentUiState {
        val tabs = AgentSession.tabs.value
        val selectedId = AgentSession.selectedId.value
        val selected = tabs.firstOrNull { it.id == selectedId } ?: tabs.firstOrNull()
        val agent = BareboneApp.instance.configStore.config.value.agent
        val slug = previewSlugOf(selected?.workspaceId)
        val shown = preview.state.value
        val meta = AgentMeta(
            selectedId = selected?.id ?: AgentWorkspace.HOME_ID,
            tabIds = tabs.map { it.id },
            drafts = AgentSession.drafts.value,
            refused = AgentSession.refused.value,
            signedIn = signedIn.value,
            agent = AgentSettingsView(agent.model, agent.effort, agent.fast, agent.contextWindow),
            listening = voice.listening.value,
            partial = voice.partial.value,
            dictationError = voice.error.value,
            previewOpen = shown.open && slug != null,
            previewSlug = slug,
            notificationsAllowed = notificationsAllowed.value,
            workspaces = workspaces.value,
        )
        return AgentUiState(meta, tabs, AgentStaging.staged.value)
    }

    fun changes(): Flow<Unit> = merge(
        AgentSession.tabs.map { },
        AgentSession.selectedId.map { },
        AgentSession.drafts.map { },
        AgentSession.refused.map { },
        BareboneApp.instance.configStore.config.map { it.agent }.distinctUntilChanged().map { },
        voice.listening.map { },
        voice.partial.map { },
        voice.error.map { },
        preview.state.map { },
        AgentStaging.staged.map { },
        workspaces.map { },
        notificationsAllowed.map { },
        signedIn.map { },
        keyKnown.map { },
    )

    companion object {
        /** The app a tab's workspace is, for Preview; null for Home and untitled tabs. */
        fun previewSlugOf(workspaceId: String?): String? =
            workspaceId?.takeUnless { AgentWorkspace.isHomeSlug(it) }
    }
}
