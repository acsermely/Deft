package app.barebone.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.barebone.BareboneApp
import app.barebone.R
import app.barebone.bluetooth.BluetoothRadioLock
import app.barebone.catalog.Capability
import app.barebone.catalog.CapabilityKind
import app.barebone.catalog.GrantLevel
import app.barebone.catalog.Risk
import app.barebone.data.GrantEntity
import app.barebone.data.WebAppEntity
import app.barebone.data.declaredCapabilities
import app.barebone.ui.special.SpecialGrantActivity
import kotlinx.coroutines.launch

@Composable
fun InstalledAppCard(
    app: WebAppEntity,
    grants: List<GrantEntity>,
    onOpen: () -> Unit,
    onGrant: (Capability, GrantLevel) -> Unit,
    onClearFolder: (() -> Unit)? = null,
    onUninstall: () -> Unit,
    uninstallLabel: String = "Uninstall",
    extraActions: @Composable () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    val caps = remember(app.requiredCapabilitiesJson) { app.declaredCapabilities() }
    val byCap = remember(grants) { grants.associate { it.capability to it.level } }
    val radioOwner by BluetoothRadioLock.ownerFlow.collectAsState()
    val http = app.origin.startsWith("http://")
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(16.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(app.name, style = MaterialTheme.typography.titleMedium)
            Text(app.origin, style = MaterialTheme.typography.bodySmall)
            Text(app.startUrl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (http) {
                Text(
                    "This origin is HTTP. On a local network someone else could impersonate this address and use any capabilities you grant.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onOpen) { Text("Open") }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Hide permissions" else "Permissions")
                }
                extraActions()
                TextButton(onClick = onUninstall) {
                    Text(uninstallLabel, color = MaterialTheme.colorScheme.error)
                }
            }
            if (expanded) {
                if (caps.isEmpty()) {
                    Text("No declared capabilities.", style = MaterialTheme.typography.bodySmall)
                } else {
                    caps.filter { it.risk != Risk.SPECIAL }.forEach { cap ->
                        val radioCaption = radioOwner?.takeIf { cap.id.startsWith("ble.") || cap.id.startsWith("android.bluetooth.") }?.let { owner ->
                            val (ownerId, ownerName) = owner
                            if (ownerId == app.id) {
                                stringResource(R.string.bt_radio_using)
                            } else {
                                stringResource(R.string.bt_radio_held, ownerName)
                            }
                        }
                        GrantRow(
                            cap = cap,
                            level = byCap[cap.id] ?: GrantLevel.DENIED.name,
                            onGrant = onGrant,
                            caption = radioCaption,
                        )
                    }
                }
                val special = caps.filter { it.risk == Risk.SPECIAL }
                if (special.isNotEmpty()) {
                    Text("Special permissions", style = MaterialTheme.typography.titleSmall)
                    special.forEach { cap ->
                        SpecialGrantRow(
                            appId = app.id,
                            cap = cap,
                            level = byCap[cap.id] ?: GrantLevel.DENIED.name,
                            onRemove = { onGrant(cap, GrantLevel.DENIED) },
                        )
                    }
                }
                if (Capability.BACKGROUND in caps) {
                    BackgroundSection(
                        appId = app.id,
                        granted = (byCap[Capability.BACKGROUND.id] ?: GrantLevel.DENIED.name) != GrantLevel.DENIED.name,
                    )
                }
                if (app.workspaceSlug != null) AgentToolsSection(appId = app.id, slug = app.workspaceSlug)
                OpenWithSection(appId = app.id)
                if (caps.any { it.id.startsWith("files.") }) {
                    val tree = app.filesTreeUri
                    Text(
                        when {
                            !tree.isNullOrBlank() -> "Files: picked folder"
                            else -> "Files: Downloads, or pick a folder"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!tree.isNullOrBlank() && onClearFolder != null) {
                        TextButton(onClick = onClearFolder) { Text("Clear folder") }
                    }
                }
            }
        }
    }
}

@Composable
private fun GrantRow(
    cap: Capability,
    level: String,
    onGrant: (Capability, GrantLevel) -> Unit,
    caption: String? = null,
) {
    val denied = level == GrantLevel.DENIED.name
    val kind = if (cap.kind == CapabilityKind.BRIDGE) "Launcher bridge" else "Standard web API"
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text("${cap.title} ($kind)", style = MaterialTheme.typography.titleSmall)
                Text(level, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (denied) {
                Button(onClick = { onGrant(cap, cap.defaultGrant) }) { Text("Allow") }
            } else {
                TextButton(onClick = { onGrant(cap, GrantLevel.DENIED) }) { Text("Revoke") }
            }
        }
        Text(cap.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!caption.isNullOrBlank()) {
            Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}


/**
 * The agent tools the app declares, with one switch "Let the agent use this app's tools". Off takes effect at the
 * agent's next request (it re-reads this setting before every one) and a call already offered is refused when it runs.
 */
@Composable
private fun AgentToolsSection(appId: String, slug: String) {
    val repo = BareboneApp.instance.repository
    val scope = rememberCoroutineScope()
    var tools by remember(appId) { mutableStateOf<List<Pair<app.barebone.registry.BareboneTool, Boolean>>>(emptyList()) }
    var enabled by remember(appId) { mutableStateOf(true) }
    LaunchedEffect(appId) {
        tools = repo.toolChoices(appId, slug)
        enabled = repo.toolsEnabled(appId)
    }
    if (tools.isEmpty()) return
    Text("Agent tools", style = MaterialTheme.typography.titleSmall)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Let the agent use this app's tools", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 8.dp))
        Switch(
            checked = enabled,
            onCheckedChange = { on ->
                enabled = on
                scope.launch { repo.setToolsEnabled(appId, on) }
            },
        )
    }
    tools.forEach { (tool, consented) ->
        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text(tool.name + if (tool.isolate) " (isolated)" else "", style = MaterialTheme.typography.bodyMedium)
            Text(tool.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!consented) {
                Text(
                    "Not allowed yet: open the app or Apply it to review this tool.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}


/**
 * "Always" choices from the "Open with" picker that name this app. "Ask again" clears
 * one, so the picker shows the list next time.
 */
@Composable
private fun OpenWithSection(appId: String) {
    val context = LocalContext.current
    val defaults = remember { app.barebone.ui.handlers.HandlerDefaults(context) }
    var aliases by remember(appId) { mutableStateOf(defaults.forApp(appId)) }
    if (aliases.isEmpty()) return
    Text("Opens without asking", style = MaterialTheme.typography.titleSmall)
    aliases.forEach { alias ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                alias.label.replaceFirstChar { it.uppercase() } + " from other apps",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                defaults.clear(alias)
                aliases = defaults.forApp(appId)
            }) { Text("Ask again") }
        }
    }
}

/**
 * The app's last background runs, from the audit log. The "Run in the background"
 * grant above is the kill switch; "Run now" starts one run by hand (trigger `manual`).
 */
@Composable
private fun BackgroundSection(appId: String, granted: Boolean) {
    val context = LocalContext.current
    val repo = BareboneApp.instance.repository
    val runs by remember(appId) { repo.observeBackgroundRuns(appId) }.collectAsState(initial = emptyList())
    Text("Background runs", style = MaterialTheme.typography.titleSmall)
    Text(
        if (granted) {
            "Each run lasts at most 30 seconds. Revoke \"${Capability.BACKGROUND.title}\" above to stop all runs at once."
        } else {
            "Allow \"${Capability.BACKGROUND.title}\" above to let the app run when it is closed."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (granted) {
        TextButton(onClick = {
            app.barebone.bridge.BridgeService.backgroundTrigger(
                context,
                appId,
                app.barebone.background.BackgroundPolicy.MANUAL,
            )
        }) { Text("Run now") }
    }
    if (runs.isEmpty()) {
        Text("No runs yet.", style = MaterialTheme.typography.bodySmall)
    }
    runs.forEach { row ->
        Text(backgroundRunLine(row), style = MaterialTheme.typography.bodySmall)
    }
}

private fun backgroundRunLine(row: app.barebone.data.UsageLogEntity): String {
    val meta = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(row.metadata.orEmpty()) as? kotlinx.serialization.json.JsonObject
    }.getOrNull()
    val trigger = (meta?.get("trigger") as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "?"
    val ms = (meta?.get("ms") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
    val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
        .format(java.util.Date(row.timestamp))
    val result = when (row.outcome) {
        "ok" -> "finished"
        "timeout" -> "stopped at 30 s"
        "cancelled" -> "stopped"
        "error" -> "failed"
        "not_granted" -> "not allowed"
        "not_declared" -> "trigger not declared"
        "queue_full" -> "skipped, too many waiting"
        "rate_limited" -> "skipped, hourly limit"
        else -> row.outcome
    }
    val duration = ms?.let { " · %.1f s".format(it / 1000.0) }.orEmpty()
    return "$time · $trigger · $result$duration"
}

/** Special access is never a one-tap Allow here; "Review" opens the grant sheet. */
@Composable
private fun SpecialGrantRow(
    appId: String,
    cap: Capability,
    level: String,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val denied = level == GrantLevel.DENIED.name
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(cap.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    when {
                        !denied -> "Allowed"
                        !cap.available -> "Not available yet"
                        else -> "Not allowed. Asks for your screen lock."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                !denied -> TextButton(onClick = onRemove) { Text("Remove") }
                cap.available -> Button(onClick = {
                    context.startActivity(SpecialGrantActivity.intent(context, appId, cap))
                }) { Text("Review") }
            }
        }
        Text(cap.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun ConfirmActionDialog(
    title: String,
    body: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirm, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
