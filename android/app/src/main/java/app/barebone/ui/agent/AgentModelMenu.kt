package app.barebone.ui.agent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.barebone.BareboneApp
import app.barebone.agent.AgentModelChoices
import app.barebone.config.AgentConfig
import app.barebone.ui.theme.BareboneTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The thin line under the prompt input: `model · effort`, and at the right end how full the session's context is.
 * The model opens the model menu; the effort opens a menu with the effort levels and the Fast switch. Every change
 * is saved to agent.toml at once. The percentage opens the token counts and, from half full, Compact.
 */
@Composable
fun AgentModelLine(
    enabled: Boolean = true,
    contextTokens: Int = 0,
    onCompact: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val store = BareboneApp.instance.configStore
    val config by store.config.collectAsState()
    val agent = config.agent
    val scope = rememberCoroutineScope()
    var modelMenu by remember { mutableStateOf(false) }
    var effortMenu by remember { mutableStateOf(false) }
    var contextMenu by remember { mutableStateOf(false) }

    fun save(next: AgentConfig) {
        scope.launch(Dispatchers.IO) { runCatching { store.write("agent.toml", next.toToml()) } }
    }

    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val effortLabel = agent.effort.replaceFirstChar { it.uppercase() } + if (agent.fast) " · Fast" else ""
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        // Model and effort in a row of their own that takes all the free width, so the percentage ends at the right
        // edge. (With the model's weight(fill = false) beside a weighted Spacer in one row, the part of the model's
        // share it did not use was left over after the percentage, as a gap at the right.)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f, fill = false)) {
                LineItem(
                    AgentModelChoices.find(agent.model)?.label ?: agent.model.substringAfterLast('/'),
                    muted,
                    enabled,
                ) { modelMenu = true }
                LineMenu(expanded = modelMenu, onDismiss = { modelMenu = false }) {
                    AgentModelChoices.ALL.forEach { choice ->
                        DropdownMenuItem(
                            text = { Text(if (choice.free) "${choice.label} (free)" else choice.label) },
                            trailingIcon = { if (agent.model == choice.id) Icon(Icons.Outlined.Check, contentDescription = "Selected") },
                            onClick = {
                                modelMenu = false
                                save(agent.copy(model = choice.id))
                            },
                        )
                    }
                    if (AgentModelChoices.isFree(agent.model)) {
                        Text(
                            AgentModelChoices.FREE_TRAINING_NOTE,
                            style = MaterialTheme.typography.bodySmall,
                            color = muted,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            Text("·", style = MaterialTheme.typography.labelSmall, color = muted)
            Box {
                LineItem(effortLabel, muted, enabled) { effortMenu = true }
                LineMenu(expanded = effortMenu, onDismiss = { effortMenu = false }) {
                    AgentModelChoices.EFFORTS.forEach { level ->
                        DropdownMenuItem(
                            text = { Text(level.replaceFirstChar { it.uppercase() }) },
                            trailingIcon = { if (agent.effort == level) Icon(Icons.Outlined.Check, contentDescription = "Selected") },
                            onClick = {
                                effortMenu = false
                                save(agent.copy(effort = level))
                            },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Fast") },
                        trailingIcon = { Switch(checked = agent.fast, onCheckedChange = { save(agent.copy(fast = it)) }) },
                        onClick = { save(agent.copy(fast = !agent.fast)) },
                    )
                }
            }
        }
        val window = agent.contextWindow.coerceAtLeast(1)
        val percent = (contextTokens.toLong() * 100 / window).toInt().coerceIn(0, 100)
        Box {
            // Readable at a glance: muted until half full (when Compact appears), accent from there.
            // No end padding: the number ends at the row's right edge, in line with the composer above it.
            LineItem("$percent%", if (percent >= COMPACT_FROM_PERCENT) BareboneTheme.colors.accent else muted, true, endPadding = 0.dp) {
                contextMenu = true
            }
            LineMenu(expanded = contextMenu, onDismiss = { contextMenu = false }, alignEnd = true) {
                Text(
                    "Context",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
                Text(
                    "${"%,d".format(contextTokens)} / ${"%,d".format(window)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 8.dp),
                )
                if (percent >= COMPACT_FROM_PERCENT) {
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Compact") },
                        enabled = enabled,
                        onClick = {
                            contextMenu = false
                            onCompact()
                        },
                    )
                }
            }
        }
    }
}

/** From this share of the context window the menu offers Compact. */
private const val COMPACT_FROM_PERCENT = 50

/** The launcher's menu look, as the composer's attach menu: sheet background, no tint, 12dp corners. */
@Composable
internal fun LauncherMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(12.dp),
    ) { content() }
}

/**
 * [LauncherMenu]'s look, opening just above the tapped item on the model line. A DropdownMenu keeps 48dp from the
 * window's bottom edge, and this line sits closer than that, so it never opened above its anchor: it was pinned 48dp
 * above the window bottom instead, with a gap between it and the item. Above the item, or below it when there is no
 * room above; [alignEnd] lines its right edge up with the item's (the percentage at the right of the line).
 */
@Composable
private fun LineMenu(expanded: Boolean, onDismiss: () -> Unit, alignEnd: Boolean = false, content: @Composable () -> Unit) {
    if (!expanded) return
    val gap = with(LocalDensity.current) { 4.dp.roundToPx() }
    val position = remember(gap, alignEnd) { AboveAnchor(gap, alignEnd) }
    Popup(popupPositionProvider = position, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.background,
            shadowElevation = 3.dp,
        ) {
            // As DropdownMenu lays out its items: as wide as the widest, scrolling when taller than the window.
            Column(Modifier.width(IntrinsicSize.Max).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                content()
            }
        }
    }
}

private class AboveAnchor(private val gap: Int, private val alignEnd: Boolean) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val left = if (alignEnd) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val x = left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val above = anchorBounds.top - gap - popupContentSize.height
        return IntOffset(x, if (above >= 0) above else anchorBounds.bottom + gap)
    }
}

@Composable
private fun LineItem(text: String, color: Color, enabled: Boolean, endPadding: Dp = 4.dp, onClick: () -> Unit) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = if (enabled) color else color.copy(alpha = color.alpha * 0.5f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clickable(enabled = enabled, onClick = onClick)
            .padding(start = 4.dp, end = endPadding, top = 4.dp, bottom = 4.dp),
    )
}
