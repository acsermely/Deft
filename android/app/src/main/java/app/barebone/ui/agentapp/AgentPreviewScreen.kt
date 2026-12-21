package app.barebone.ui.agentapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.barebone.ui.agent.AgentMyAppPreview

/**
 * The live preview of the app being built, over the agent page. The preview is a native WebView with the app's own
 * bridge (an iframe could not hold it), so it cannot be drawn inside the page; the page hands the screen over with
 * `preview.open` and takes it back with `preview.close` (or Back). The header is the sheet's Preview header.
 */
@Composable
fun AgentPreviewScreen(
    slug: String,
    title: String,
    onBack: () -> Unit,
    onOpenApp: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Outlined.ChevronLeft, contentDescription = "Back to chat", tint = MaterialTheme.colorScheme.onSurface)
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onOpenApp) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = "Open app", tint = MaterialTheme.colorScheme.onSurface)
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close", tint = MaterialTheme.colorScheme.onSurface)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AgentMyAppPreview(slug = slug, modifier = Modifier.fillMaxSize())
            }
        }
    }
}
