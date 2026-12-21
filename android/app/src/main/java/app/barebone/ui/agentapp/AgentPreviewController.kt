package app.barebone.ui.agentapp

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the live preview of the selected tab's app is on screen, and who opened it. It is what the sheet's
 * `wantPreview` / `agentOpenedPreview` pair was, as a plain class so the rules are unit-tested:
 *
 * - The user's Preview button opens it and it stays until they go back.
 * - The agent's `apps.preview` / `apps.eval` ([app.barebone.ui.agent.PreviewLink.requestOpen]) open it too; one the
 *   agent opened goes back to the chat when the harness lets go of it ([agentHeld] no longer names the app), so a
 *   run of preview calls keeps one page with its state, and a preview the user opened is never closed by the agent.
 * - Changing tab (or the selected tab losing its app) closes it.
 * Main thread only.
 */
class AgentPreviewController {
    data class State(val open: Boolean = false, val agentOpened: Boolean = false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** The selected tab or its app changed: back to the chat. */
    fun reset() {
        _state.value = State()
    }

    /** The user's Preview button. A no-op without an app. */
    fun userOpen(currentSlug: String?) {
        if (currentSlug == null) return
        _state.value = _state.value.copy(open = true)
    }

    /**
     * The agent asked for [requested]'s preview. True when it is this tab's app, so the caller clears the request;
     * a request for another tab's app waits until that tab is selected.
     */
    fun agentRequest(requested: String, currentSlug: String?): Boolean {
        if (currentSlug == null || requested != currentSlug) return false
        val s = _state.value
        _state.value = State(open = true, agentOpened = s.agentOpened || !s.open)
        return true
    }

    /** [held] changed: a preview the agent opened closes once the agent no longer holds this app's. */
    fun agentHeldChanged(held: Set<String>, currentSlug: String?) {
        val s = _state.value
        if (s.agentOpened && currentSlug !in held) _state.value = State()
    }

    fun close() {
        _state.value = State()
    }

    val isOpen: Boolean get() = _state.value.open
}
