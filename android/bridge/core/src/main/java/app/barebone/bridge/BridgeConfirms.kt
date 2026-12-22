package app.barebone.bridge

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

enum class ConfirmChoice {
    ALLOW,
    DENY,
}

object BridgeConfirms {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<ConfirmChoice>>()

    fun register(id: String): CompletableDeferred<ConfirmChoice> {
        val d = CompletableDeferred<ConfirmChoice>()
        pending[id] = d
        return d
    }

    fun complete(id: String, choice: ConfirmChoice) {
        pending.remove(id)?.complete(choice)
    }

    fun complete(id: String, allowed: Boolean) {
        complete(id, if (allowed) ConfirmChoice.ALLOW else ConfirmChoice.DENY)
    }
}
