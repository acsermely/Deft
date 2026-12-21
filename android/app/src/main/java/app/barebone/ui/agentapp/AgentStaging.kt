package app.barebone.ui.agentapp

import app.barebone.agent.AgentAttachment
import app.barebone.agent.AgentAttachments
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The files picked for a message but not sent yet, per tab. They were Compose state in the sheet; here they live in
 * the process so the page can come and go (it is released under memory pressure) without losing them. Sending a
 * message or closing the tab drops them.
 */
object AgentStaging {
    private val _staged = MutableStateFlow<Map<String, List<AgentAttachment>>>(emptyMap())
    val staged: StateFlow<Map<String, List<AgentAttachment>>> = _staged.asStateFlow()

    fun of(tabId: String): List<AgentAttachment> = _staged.value[tabId].orEmpty()

    /** How many more files [tabId]'s next message takes. */
    fun room(tabId: String): Int = (AgentAttachments.MAX_ATTACHMENTS - of(tabId).size).coerceAtLeast(0)

    /** Adds [attachment] unless the cap is reached; false when it was not added. */
    fun add(tabId: String, attachment: AgentAttachment): Boolean {
        val current = of(tabId)
        if (current.size >= AgentAttachments.MAX_ATTACHMENTS) return false
        _staged.value = _staged.value + (tabId to current + attachment)
        return true
    }

    fun remove(tabId: String, id: Long) {
        val next = of(tabId).filter { it.id != id }
        _staged.value = if (next.isEmpty()) _staged.value - tabId else _staged.value + (tabId to next)
    }

    fun clear(tabId: String) {
        if (tabId in _staged.value) _staged.value = _staged.value - tabId
    }
}
