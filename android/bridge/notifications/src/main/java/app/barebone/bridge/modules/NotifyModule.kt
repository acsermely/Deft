package app.barebone.bridge.modules

import app.barebone.bridge.HostRuntime
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.barebone.bridge.OsPermissions
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.NotifySpec
import app.barebone.bridge.OriginNotifications
import app.barebone.bridge.jsonArg
import app.barebone.data.originOf
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID

/** `notifications.*`: channels, rich posts, update, cancel, list. */
class NotifyModule(
    private val context: Context,
) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome {
        val appName = HostRuntime.repository.getApp(request.webAppId)?.name ?: "Web app"
        return when (request.method) {
            "notifications.post", "notifications.update" -> post(request, appName)
            "notifications.cancel" -> {
                val id = jsonArg(request.args, "id") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "id required")
                OriginNotifications.cancel(context, request.webAppId, id)
                BridgeOutcome.Ok()
            }
            "notifications.list" -> BridgeOutcome.Ok(
                buildJsonArray { OriginNotifications.active(context, request.webAppId).forEach { add(JsonPrimitive(it)) } },
            )
            "notifications.createChannel" -> {
                val ch = NotifySpec.channel(request.args).getOrElse { return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, it.message ?: "bad channel") }
                val existing = OriginNotifications.channels(context, request.webAppId)
                if (existing.none { it.first == ch.id } && existing.size >= NotifySpec.MAX_CHANNELS) {
                    return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "at most ${NotifySpec.MAX_CHANNELS} channels")
                }
                OriginNotifications.createChannel(context, request.webAppId, appName, ch)
                BridgeOutcome.Ok()
            }
            "notifications.deleteChannel" -> {
                val id = jsonArg(request.args, "id") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "id required")
                OriginNotifications.deleteChannel(context, request.webAppId, id)
                BridgeOutcome.Ok()
            }
            "notifications.listChannels" -> BridgeOutcome.Ok(
                buildJsonArray {
                    OriginNotifications.channels(context, request.webAppId).forEach { (id, name) ->
                        add(buildJsonObject { put("id", JsonPrimitive(id)); put("name", JsonPrimitive(name)) })
                    }
                },
            )
            else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        }
    }

    private suspend fun post(request: BridgeRequest, appName: String): BridgeOutcome {
        val spec = NotifySpec.post(request.args) { UUID.randomUUID().toString() }
            .getOrElse { return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, it.message ?: "bad notification") }
        if (request.method == "notifications.update" && jsonArg(request.args, "id") == null) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "notifications.update needs the id of a posted notification")
        }
        val url = spec.url
        if (url != null && originOf(url) != request.origin) {
            return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "url must be same origin")
        }
        // POST_NOTIFICATIONS is a runtime permission from Android 13 (minSdk is 30).
        if (Build.VERSION.SDK_INT >= 33) {
            OsPermissions.ensure(context, request.webAppId, request.background, listOf(Manifest.permission.POST_NOTIFICATIONS), "POST_NOTIFICATIONS not granted")
                ?.let { return it }
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return BridgeOutcome.Err(BridgeErrors.OS_PERMISSION_MISSING, "POST_NOTIFICATIONS not granted")
        }
        return runCatching { OriginNotifications.post(context, request.webAppId, appName, spec) }
            .fold(
                onSuccess = { promoted ->
                    BridgeOutcome.Ok(
                        buildJsonObject {
                            put("id", JsonPrimitive(spec.id))
                            if (spec.live != null) put("promoted", JsonPrimitive(promoted))
                        },
                    )
                },
                onFailure = { BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, it.message ?: "could not post") },
            )
    }
}
