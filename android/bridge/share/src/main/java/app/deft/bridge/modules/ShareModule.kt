package app.deft.bridge.modules

import android.content.Context
import android.util.Base64
import app.deft.bridge.BridgeErrors
import app.deft.bridge.BridgeModule
import app.deft.bridge.BridgeOutcome
import app.deft.bridge.BridgeRequest
import app.deft.bridge.jsonArg
import app.deft.share.ShareInbox
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** `intents.readShare`: the items shared into the app (`intents.shareReceived`), each read once. */
class ShareModule(private val context: Context) : BridgeModule {
    override fun handles(method: String): Boolean = method == "intents.readShare"

    override suspend fun invoke(request: BridgeRequest): BridgeOutcome {
        if (request.method != "intents.readShare") return BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        val id = jsonArg(request.args, "id")
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "id required")
        val (bytes, mime) = ShareInbox.forFilesDir(context.filesDir)
            .take(request.webAppId, id, System.currentTimeMillis())
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "unknown, expired or already read")
        return BridgeOutcome.Ok(
            buildJsonObject {
                put("mime", JsonPrimitive(mime))
                put("base64", JsonPrimitive(Base64.encodeToString(bytes, Base64.NO_WRAP)))
            },
        )
    }
}
