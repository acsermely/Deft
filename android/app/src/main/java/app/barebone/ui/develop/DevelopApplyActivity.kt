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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
 * capability (other changes go live without it): the files that change (each with
 * its diff), the lint result on exactly those files, and the capabilities the app declares, new ones marked. Only the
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
        if (!decided) DevelopRequests.apply(id)?.decision?.complete(false)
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

@Composable
private fun ReviewContent(review: DevelopReview, onApply: () -> Unit, onCancel: () -> Unit) {
    val errors = review.findings.count { it.severity == "error" }
    val warnings = review.findings.size - errors
    val added = review.changes.sumOf { it.added }
    val removed = review.changes.sumOf { it.removed }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${review.developerName} wants to change ${review.appName}", style = MaterialTheme.typography.titleLarge)
            Text(
                "${review.changes.size} file${if (review.changes.size == 1) "" else "s"} change (+$added, -$removed). " +
                    "Nothing has changed in the app yet.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Section("Permissions the app declares")
            if (review.declaredCapabilities.isEmpty()) {
                Text("None.", style = MaterialTheme.typography.bodyMedium)
            }
            for (id in review.declaredCapabilities) {
                val cap = Capability.fromId(id)
                val isNew = id in review.newCapabilities
                Text(
                    (if (isNew) "NEW  " else "") + (cap?.title ?: id) + " (" + id + ")",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isNew) FontWeight.Bold else FontWeight.Normal,
                    color = if (isNew) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                cap?.let { Text(it.description, style = MaterialTheme.typography.bodySmall) }
            }
            for (id in review.removedCapabilities) {
                Text("Removed: ${Capability.fromId(id)?.title ?: id} ($id)", style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                "Applying does not give the app any of these. It asks you when it first uses one.",
                style = MaterialTheme.typography.bodySmall,
            )
            Section("Lint")
            Text(
                if (review.findings.isEmpty()) "No problems found." else "$errors error${if (errors == 1) "" else "s"}, $warnings warning${if (warnings == 1) "" else "s"}.",
                style = MaterialTheme.typography.bodyMedium,
                color = if (errors > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            for (f in review.findings.sortedBy { if (it.severity == "error") 0 else 1 }.take(10)) FindingRow(f)
            Section("Files")
            for (c in review.changes) ChangeRow(c.path, c.state, c.added, c.removed, c.diff)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onCancel) { Text("Cancel") }
            Button(onClick = onApply) { Text("Apply changes") }
        }
    }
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
