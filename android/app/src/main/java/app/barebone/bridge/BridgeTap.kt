package app.barebone.bridge

/**
 * Watches one page's bridge traffic (agent `apps.preview` records what the app did during a run). Called from
 * the bridge's threads; implementations must be thread-safe and cheap. Never changes the traffic.
 */
interface BridgeTap {
    /** [argsJson] is the call's arguments as JSON. */
    fun call(method: String, argsJson: String)

    /** [valueJson] is the returned value as JSON (null when none); [message] the error text of a failed call. */
    fun result(method: String, ok: Boolean, code: String?, valueJson: String?, message: String?)
    fun subscribe(event: String)
    fun event(event: String, payloadJson: String)
}
