package app.barebone.ui.install

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.barebone.registry.InstallGate

/** The refusal text and a close button, for a sheet that already has its own surface (the install sheet). */
@Composable
fun InstallRefusedContent(message: String, onClose: () -> Unit) {
    Text(InstallGate.TITLE, style = MaterialTheme.typography.titleMedium)
    Text(message, style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onClose) { Text("Close") }
    }
}

/** The same as a dialog, for the agent panel and the Documents/myapps import. */
@Composable
fun InstallRefusedDialog(message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(InstallGate.TITLE) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
