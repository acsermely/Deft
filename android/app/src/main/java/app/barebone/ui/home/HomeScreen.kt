package app.barebone.ui.home

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * The first home page: the clock, the web apps and apps made with the agent ([HomeList.homePage]) and Add website,
 * under the native chrome pinned to the bottom (widget cards from `widgets.update`, the recents dock and the agent
 * bar). This is where the HTML home canvas used to be. Android apps are on the all-apps page (swipe left).
 * [chromeModifier] carries the swipe-up-for-agent / pull-down-for-search gesture of [HomeActivity].
 */
@Composable
fun HomeScreen(
    sections: List<HomeList.Section>,
    recents: List<Launchable>,
    onOpen: (Launchable) -> Unit,
    onAskAi: () -> Unit,
    onDictate: () -> Unit,
    onAddWebsite: () -> Unit,
    onDashboard: () -> Unit,
    onSettings: () -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    chromeModifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    // dp from the bottom of the page to the top of the chrome; the list keeps its last row above it.
    var chromeClearance by remember { mutableIntStateOf(0) }
    Box(modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().statusBarsPadding(),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = (chromeClearance + 8).dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "clock") { ClockHeader(onDashboard = onDashboard, onSettings = onSettings) }
            if (sections.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "No web apps yet. Add a website, or ask the agent to build one. Swipe left for all apps.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 16.dp),
                    )
                }
            }
            for (section in sections) {
                item(key = "h:" + section.title) { SectionTitle(section.title) }
                items(section.items, key = { it.key }) { item -> AppListRow(item) { onOpen(item) } }
            }
            item(key = "add") {
                TextButton(onClick = onAddWebsite, modifier = Modifier.padding(top = 12.dp)) { Text("Add website") }
            }
        }
        Column(
            chromeModifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                // Measured outside the system-bar padding, so the clearance includes the bottom inset.
                .onSizeChanged { chromeClearance = ChromeClearance.dp(it.height, density) }
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.Bottom,
        ) {
            WidgetRow(modifier = Modifier.fillMaxWidth())
            RecentsDock(items = recents, onOpen = onOpen, modifier = Modifier.fillMaxWidth())
            HarnessBar(onAsk = onAskAi, onMic = onDictate, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** Time and date in the phone's own format (12/24 h), redrawn on the minute; the dashboard and Android settings beside it. */
@Composable
private fun ClockHeader(onDashboard: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L - now % 60_000L)
            now = System.currentTimeMillis()
        }
    }
    val time = remember(now) { DateFormat.getTimeFormat(context).format(Date(now)) }
    val date = remember(now) {
        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM")
        DateFormat.format(pattern, now).toString()
    }
    Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(time, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Light, color = MaterialTheme.colorScheme.onSurface)
            Text(date, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onDashboard) { Icon(Icons.Outlined.Tune, contentDescription = "Dashboard", tint = MaterialTheme.colorScheme.onSurface) }
        IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Android settings", tint = MaterialTheme.colorScheme.onSurface) }
    }
}
