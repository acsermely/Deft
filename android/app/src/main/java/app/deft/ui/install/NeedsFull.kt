package app.deft.ui.install

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.deft.registry.InstallGate

/** Opens deft.fyi, where Deft Full is downloaded, in the browser. */
fun openDeftFullDownload(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(InstallGate.DOWNLOAD_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * The "Needs Deft Full" text and buttons, for a sheet that already has its own surface (the install sheet).
 * DEVICE-UNCHECKED (flavors): on the play build, open an install link to a site whose manifest declares
 * `sms.read`; the sheet should show this before any download, and nothing should be installed.
 */
@Composable
fun NeedsFullContent(message: String, onClose: () -> Unit) {
    val context = LocalContext.current
    Text(InstallGate.TITLE, style = MaterialTheme.typography.titleMedium)
    Text(message, style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onClose) { Text("Close") }
        Button(onClick = { openDeftFullDownload(context) }) { Text("Get Deft Full") }
    }
}

/**
 * The same as a dialog, for the agent panel and the Documents/myapps import.
 * DEVICE-UNCHECKED (flavors): on the play build, ask the agent to add `sms.send` to an app and Apply; the dialog
 * should name the app and "Send SMS", and "Get Deft Full" should open deft.fyi in the browser.
 */
@Composable
fun NeedsFullDialog(message: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(InstallGate.TITLE) },
        text = { Text(message) },
        confirmButton = {
            Button(onClick = {
                openDeftFullDownload(context)
                onDismiss()
            }) { Text("Get Deft Full") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
