package app.barebone.ui.agentapp

import android.content.Context
import app.barebone.agent.AgentDictation
import app.barebone.agent.AgentSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Dictation for the composer. The sheet wrote every recognised piece into the draft as it came; the page gets the
 * running text as [partial] and the draft gets the final text appended when listening ends (also when it is stopped or
 * cancelled, which keeps what was heard, as the sheet did). The recogniser itself is [AgentDictation], unchanged.
 * The RECORD_AUDIO question is the activity's (it needs a result launcher); [begin] is called once it is granted.
 * Main thread only.
 */
class AgentVoice(context: Context) {
    private val dictation = AgentDictation(context)

    private val _listening = MutableStateFlow(false)
    val listening: StateFlow<Boolean> = _listening.asStateFlow()

    private val _partial = MutableStateFlow<String?>(null)
    val partial: StateFlow<String?> = _partial.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var tabId: String? = null
    private var prefix = ""
    private var lastPiece: String? = null

    init {
        dictation.onTranscript = { piece ->
            lastPiece = piece
            _partial.value = piece
        }
        dictation.onListening = { on ->
            if (!on) commit()
            _listening.value = on
        }
        dictation.onError = { message -> _error.value = message }
    }

    /** The last text the recogniser gave goes after what the draft held when listening began. */
    private fun commit() {
        val tab = tabId
        val piece = lastPiece
        lastPiece = null
        _partial.value = null
        if (tab != null && piece != null) AgentSession.setDraft(tab, joinDictation(prefix, piece))
    }

    /** Starts listening for [tab]'s composer. */
    fun begin(tab: String) {
        _error.value = null
        tabId = tab
        prefix = AgentSession.drafts.value[tab].orEmpty()
        lastPiece = null
        dictation.start()
    }

    /** Ends listening and keeps what was heard (the recogniser reports the final text). */
    fun stop() {
        dictation.stop()
    }

    /** Ends listening at once (a send, another tab, a turn starting, the screen leaving); keeps what was heard. */
    fun cancel() {
        if (_listening.value) dictation.cancel()
    }

    fun fail(message: String) {
        _error.value = message
    }

    fun clearError() {
        _error.value = null
    }

    fun destroy() {
        cancel()
        dictation.destroy()
    }

    companion object {
        fun joinDictation(prefix: String, piece: String): String {
            if (prefix.isBlank()) return piece
            return prefix.trimEnd() + " " + piece
        }
    }
}
