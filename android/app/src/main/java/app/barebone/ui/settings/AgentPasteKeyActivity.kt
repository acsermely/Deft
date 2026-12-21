package app.barebone.ui.settings

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.barebone.agent.OpenRouterSignIn
import app.barebone.ui.OverlayGuard
import app.barebone.ui.theme.AppBareboneTheme

/**
 * "Paste a key": a small native dialog (secure window, overlays blocked) where an existing OpenRouter API key is
 * pasted, validated and stored natively. The key never enters a WebView or a page message. It closes itself once a
 * key is stored; the page then gets its usual agent-state push. Guarded: not in READABLE_LAUNCHER_ACTIVITIES.
 */
class AgentPasteKeyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OverlayGuard.protect(this)
        enableEdgeToEdge()
        setContent {
            AppBareboneTheme {
                val context = LocalContext.current
                var draft by remember { mutableStateOf("") }
                var error by remember { mutableStateOf<String?>(null) }
                fun save() {
                    val problem = problemWith(draft)
                    if (problem != null) {
                        error = problem
                        return
                    }
                    OpenRouterSignIn.savePastedKey(context, draft)
                    draft = ""
                    finish()
                }
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Paste an API key", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Paste an OpenRouter API key. It is stored encrypted on this device, not in config files.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it; error = null },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("OpenRouter API key") },
                            isError = error != null,
                            supportingText = error?.let { { Text(it) } },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { save() }),
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                            TextButton(onClick = { finish() }) { Text("Cancel") }
                            Button(onClick = { save() }, enabled = draft.isNotBlank()) { Text("Save key") }
                        }
                    }
                }
            }
        }
    }

    companion object {
        /** Null when [raw] looks like a key; otherwise what to tell the user. */
        internal fun problemWith(raw: String): String? {
            val key = raw.trim()
            return when {
                key.length < 16 -> "That is too short to be an API key."
                key.any { it.isWhitespace() } -> "A key has no spaces or line breaks."
                else -> null
            }
        }
    }
}
