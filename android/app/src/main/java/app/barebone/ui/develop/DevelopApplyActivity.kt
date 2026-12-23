package app.barebone.ui.develop

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.barebone.bridge.DevelopFinding
import app.barebone.bridge.DevelopReview
import app.barebone.catalog.Capability
import app.barebone.ui.OverlayGuard
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.ui.theme.AppBareboneTheme

/**
 * The launcher's own Apply screen for changes a web app staged with `develop.write` that make an app declare a new
 * capability (other changes go live without it). It shows the new capabilities and whether the lint found errors; the
 * files with their diffs, the lint result and the other capabilities are folded under Details. Only the
 * Apply button here lets such a `develop.apply` write anything; Back, Cancel or leaving the screen is a no. Applying gives
 * the app no capability.
 */
class DevelopApplyActivity : ComponentActivity() {
    private var id: String = ""
    private var webAppId: String? = null
    private var decided = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OverlayGuard.protect(this)
        enableEdgeToEdge()
        id = intent.getStringExtra(EXTRA_ID).orEmpty()
        val pending = DevelopRequests.apply(id)
        if (pending == null) {
            finish()
            return
        }
        val review = pending.review
        webAppId = review.webAppId
        setTitle(review.developerName)
        setContent {
            AppBareboneTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ReviewContent(review, onApply = { decide(true) }, onCancel = { decide(false) })
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = decide(false)

    override fun onDestroy() {
        // Turning the phone rebuilds this screen; only its real end is an answer.
        if (isFinishing && !decided) DevelopRequests.apply(id)?.decision?.complete(false)
        super.onDestroy()
    }

    private fun decide(apply: Boolean) {
        if (decided) return
        decided = true
        DevelopRequests.apply(id)?.decision?.complete(apply)
        webAppId?.let { startActivity(WebViewHostActivity.intent(this, it).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }
        finish()
    }

    companion object {
        const val EXTRA_ID = "requestId"

        fun intent(context: Context, id: String): Intent =
            Intent(context, DevelopApplyActivity::class.java).putExtra(EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/** The user decides on two things: the new permissions, and whether to take a version with known problems. The rest is under Details. */
@Composable
private fun ReviewContent(review: DevelopReview, onApply: () -> Unit, onCancel: () -> Unit) {
    val errors = review.findings.count { it.severity == "error" }
    var details by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Update ${review.appName}?", style = MaterialTheme.typography.headlineSmall)
            Text(
                "${review.developerName} changed this app" + if (review.newCapabilities.isEmpty()) "." else ". It now also wants to use:",
                style = MaterialTheme.typography.bodyLarge,
            )
            for (id in review.newCapabilities) {
                val cap = Capability.fromId(id)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(cap?.title ?: id, style = MaterialTheme.typography.titleMedium)
                    cap?.let { Text(it.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            if (review.newCapabilities.isNotEmpty()) {
                Text(
                    "The app still asks you when it first uses " + if (review.newCapabilities.size == 1) "it." else "them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (errors > 0) {
                Text(
                    "The checks found $errors problem${if (errors == 1) "" else "s"}, so it may not work properly.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // A plain row, not a TextButton: that centres a short label and pushes it out of line with the text above.
            Text(
                if (details) "Hide details" else "Details",
                Modifier.fillMaxWidth().clickable(role = Role.Button) { details = !details }.padding(vertical = 14.dp),
                style = MaterialTheme.typography.labelLarge,
            )
            if (details) Details(review)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Cancel") }
            Button(onClick = onApply, modifier = Modifier.weight(1f)) { Text("Apply") }
        }
    }
}

@Composable
private fun Details(review: DevelopReview) {
    val kept = review.declaredCapabilities - review.newCapabilities.toSet()
    if (kept.isNotEmpty() || review.removedCapabilities.isNotEmpty()) {
        Section("Other permissions")
        for (id in kept) Text(Capability.fromId(id)?.title ?: id, style = MaterialTheme.typography.bodyMedium)
        for (id in review.removedCapabilities) {
            Text("Removed: ${Capability.fromId(id)?.title ?: id}", style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (review.findings.isNotEmpty()) {
        Section("Problems and warnings")
        for (f in review.findings.sortedBy { if (it.severity == "error") 0 else 1 }.take(10)) FindingRow(f)
    }
    Section("Files")
    for (c in review.changes) ChangeRow(c.path, c.state, c.added, c.removed, c.diff)
}

@Composable
private fun Section(title: String) = Text(title, style = MaterialTheme.typography.titleMedium)

@Composable
private fun FindingRow(f: DevelopFinding) {
    Text("${f.path}:${f.line} ${f.id} ${f.message}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
}

@Composable
private fun ChangeRow(path: String, state: String, added: Int, removed: Int, diff: String) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$state  $path  +$added -$removed", style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        if (open) {
            Text(diff.ifBlank { "(diff too long to show)" }, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
    }
}
