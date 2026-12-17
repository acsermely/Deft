package app.barebone.ui.agent

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.barebone.agent.AgentTabView
import app.barebone.agent.SessionItem
import app.barebone.ui.dashboard.ConfirmActionDialog
import app.barebone.ui.theme.BareboneTheme
import app.barebone.workspace.AgentWorkspace

/**
 * The slim line under the workspace tabs: the shown session's name on the left (tap for this workspace's history),
 * New chat on the right. Home has one session, so its name opens nothing and the right side clears it instead.
 * The accent dot by the name means another session finished or needs the user; the row it came from carries it too.
 */
@Composable
internal fun SessionBar(
    tab: AgentTabView,
    busy: Boolean,
    onPick: (String) -> Unit,
    onNewChat: () -> Unit,
    onClearHome: () -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val home = AgentWorkspace.isHomeSlug(tab.workspaceId)
    var open by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<SessionItem?>(null) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.labelLarge
    Row(
        modifier
            .fillMaxWidth()
            .height(32.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            // No start padding: the name lines up with the first tab above it.
            Row(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .then(if (home) Modifier else Modifier.clickable { open = true })
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    tab.sessionTitle,
                    style = style,
                    color = muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!home) {
                    Icon(
                        Icons.Outlined.ExpandMore,
                        contentDescription = "Session history",
                        tint = muted,
                        modifier = Modifier.padding(start = 2.dp).size(18.dp),
                    )
                }
                if (tab.unreadOther) {
                    Spacer(Modifier.width(6.dp))
                    AccentDot()
                }
            }
            LauncherMenu(expanded = open, onDismiss = { open = false }) {
                tab.sessions.forEach { item ->
                    SessionRow(
                        item = item,
                        shown = item.id == tab.sessionId,
                        onClick = {
                            open = false
                            if (item.id != tab.sessionId) onPick(item.id)
                        },
                        onDelete = { confirmDelete = item },
                    )
                }
            }
        }
        // Same type and colour as the name, ending under the close button's glyph (IconButton insets it 12dp).
        val actionEnabled = if (home) !tab.sessionBlank && !busy else !tab.sessionBlank
        Text(
            if (home) "Clear" else "New chat",
            style = style,
            color = if (actionEnabled) MaterialTheme.colorScheme.onSurface else muted.copy(alpha = 0.5f),
            maxLines = 1,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = actionEnabled) { if (home) confirmClear = true else onNewChat() }
                .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        )
    }
    if (confirmClear) {
        ConfirmActionDialog(
            title = "Clear the Home chat?",
            body = "The conversation is deleted and Home starts a clean one.",
            confirm = "Clear",
            onConfirm = {
                confirmClear = false
                onClearHome()
            },
            onDismiss = { confirmClear = false },
        )
    }
    confirmDelete?.let { item ->
        ConfirmActionDialog(
            title = "Delete \u201c${item.title}\u201d?",
            body = "The conversation is deleted. The app's files stay as they are.",
            confirm = "Delete",
            onConfirm = {
                confirmDelete = null
                onDelete(item.id)
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
private fun SessionRow(
    item: SessionItem,
    shown: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    DropdownMenuItem(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 52.dp),
        // Rows line their titles up; the spinner or accent dot sits after the title, so no empty leading slot.
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (shown) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    when {
                        item.busy -> CircularProgressIndicator(
                            Modifier.padding(start = 8.dp).size(12.dp),
                            strokeWidth = 1.5.dp,
                        )
                        item.unread || (item.pending && !shown) -> AccentDot(Modifier.padding(start = 8.dp))
                    }
                }
                Text(
                    if (item.saved) ago(item.updatedAt) else "New chat",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingIcon = if (item.saved && !item.busy) {
            {
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = "Delete ${item.title}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            null
        },
    )
}

private fun ago(time: Long): String {
    val now = System.currentTimeMillis()
    if (now - time < DateUtils.MINUTE_IN_MILLIS) return "Just now"
    return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
}

@Composable
internal fun AccentDot(modifier: Modifier = Modifier) {
    Box(modifier.size(8.dp).background(BareboneTheme.colors.accent, CircleShape))
}
