package app.barebone.bridge.modules

import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.RunContext

// DEVICE-UNCHECKED (headless background runner): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: a background task runs after the app process is killed and shows in the audit log.
// Remove this note once checked.
/** `background.*`: a background run says it has finished, so its page closes early. */
class BackgroundModule(private val service: BridgeHost) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = when (request.method) {
        "background.done" -> if (!request.background || request.context != RunContext.RUN) {
            BridgeOutcome.Err(BridgeErrors.FAILED, "Only a background run can call this")
        } else {
            service.backgroundDone(request.webAppId)
            BridgeOutcome.Ok()
        }
        else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
    }
}
