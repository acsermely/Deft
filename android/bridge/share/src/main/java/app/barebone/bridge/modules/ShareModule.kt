package app.barebone.bridge.modules

import app.barebone.bridge.BridgeBytes
import android.content.Context
import android.util.Base64
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.jsonArg
import app.barebone.share.ShareInbox
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** `share.read`: the items shared into the app (`share.received`), each read once. */
class ShareModule(private val context: Context) : BridgeModule {

    override suspend fun invoke(request: BridgeRequest): BridgeOutcome {
        if (request.method != "share.read") return BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        val id = jsonArg(request.args, "id")
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "id required")
        val (bytes, mime) = ShareInbox.forFilesDir(context.filesDir)
            .take(request.webAppId, id, System.currentTimeMillis())
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "unknown, expired or already read")
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("mime", JsonPrimitive(mime))
                put("data", BridgeBytes.json(bytes))
            },
        )
    }
}
