package app.barebone.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

@Composable
fun HomeScreen(
    recents: List<Launchable>,
    onOpen: (Launchable) -> Unit,
    onAskAi: () -> Unit,
    onDictate: () -> Unit,
    chromeModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        Column(
            chromeModifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.Bottom,
        ) {
            WidgetRow(modifier = Modifier.fillMaxWidth())
            RecentsDock(items = recents, onOpen = onOpen, modifier = Modifier.fillMaxWidth())
            HarnessBar(onAsk = onAskAi, onMic = onDictate, modifier = Modifier.fillMaxWidth())
        }
    }
}
