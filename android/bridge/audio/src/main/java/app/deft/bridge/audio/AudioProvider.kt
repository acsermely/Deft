package app.deft.bridge.audio

import android.content.Context
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AudioCatalog
import app.deft.bridge.modules.AudioModule
import app.deft.bridge.modules.AudioRoute
import app.deft.catalog.Capability

/** The `audio` bridge module group. */
class AudioProvider : BridgeModuleProvider {
    override val group = "audio"

    override val catalog = AudioCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "audio" to AudioModule(host),
    )

    override val argSchemas = mapOf(
        "audio.getVolumes" to ArgSchema(),
        "audio.setVolume" to ArgSchema(stringMax = mapOf("stream" to 16, "value" to 8)),
        "audio.getRingerMode" to ArgSchema(),
        "audio.setRingerMode" to ArgSchema(stringMax = mapOf("mode" to 16)),
        "audio.devices" to ArgSchema(),
        "audio.route" to ArgSchema(stringMax = mapOf("target" to 16)),
    )

    // --- hand-written ---

    override fun leftScreen(webAppId: String, context: Context) = AudioRoute.resetFor(webAppId, context)

    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (Capability.AUDIO_CONTROL !in granted) AudioRoute.resetFor(webAppId, context)
    }
}
