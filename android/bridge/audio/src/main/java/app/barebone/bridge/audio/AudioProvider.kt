package app.barebone.bridge.audio

import android.content.Context
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.AudioCatalog
import app.barebone.bridge.modules.AudioModule
import app.barebone.bridge.modules.AudioRoute
import app.barebone.catalog.Capability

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
