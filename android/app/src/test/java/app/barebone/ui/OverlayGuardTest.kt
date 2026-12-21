package app.barebone.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every launcher approval screen hides overlays and drops obscured touches (tapjacking). */
class OverlayGuardTest {
    @Test
    fun approvalScreensCallProtect() {
        val root = "src/main/java/app/barebone/ui"
        for (path in listOf(
            "consent/ConsentActivity.kt", "confirm/ConfirmActivity.kt", "special/SpecialGrantActivity.kt",
            "handlers/HandlerPickerActivity.kt", "settings/SettingsActivity.kt", "settings/AgentPasteKeyActivity.kt", "agentapp/AgentActivity.kt", "develop/DevelopApplyActivity.kt",
            // Bridge modules' own approval screens.
            "../../../../../../../bridge/keystore/src/main/java/app/barebone/ui/keystore/KeystoreAuthActivity.kt",
        )) {
            val source = File("$root/$path").readText()
            assertTrue(path, Regex("""super\.onCreate\(savedInstanceState\)\s+OverlayGuard\.protect\(this\)""").containsMatchIn(source))
        }
    }
}
