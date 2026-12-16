package app.deft.bridge.speech

import android.content.Context
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.SpeechCatalog
import app.deft.bridge.modules.SpeechModule
import app.deft.catalog.Capability

/** The `speech` bridge module group. */
class SpeechProvider : BridgeModuleProvider {
    override val group = "speech"

    override val catalog = SpeechCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "speech" to SpeechModule(host),
    )

    override val argSchemas = mapOf(
        "speech.speak" to ArgSchema(
            stringMax = mapOf("text" to 4_000, "lang" to 35, "rate" to 8, "pitch" to 8, "id" to 256),
        ),
        "speech.stop" to ArgSchema(),
        "speech.voices" to ArgSchema(),
        "speech.recognize" to ArgSchema(stringMax = mapOf("lang" to 35, "offline" to 8)),
        "speech.cancel" to ArgSchema(),
    )

    // --- hand-written ---

    override fun leftScreen(webAppId: String, context: Context) = SpeechModule.stopListeningFor(webAppId)

    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        // Listening needs both the speech grant and the microphone grant.
        if (Capability.SPEECH_RECOGNIZE !in granted || Capability.MICROPHONE !in granted) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { SpeechModule.stopListeningFor(webAppId) }
        }
    }
}
