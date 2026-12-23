package app.barebone.ui.home

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.barebone.BareboneApp
import androidx.compose.runtime.withFrameNanos
import app.barebone.bridge.BridgeService
import app.barebone.data.RecentLaunchEntity
import app.barebone.ui.settings.SettingsActivity
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.ui.workspace.WorkspaceLaunchActivity
import app.barebone.ui.theme.AppBareboneTheme
import app.barebone.ui.theme.LocalBareboneConfig
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class HomeActivity : ComponentActivity() {
    private val homeReset = MutableStateFlow(0)
    private val gesturesReady = MutableStateFlow(true)
    private var allowIme = false
    private var gestureGate = 0

    override fun onStart() {
        super.onStart()
        app.barebone.ui.setup.StarterApps.resume(this)
        val opened = app.barebone.ui.setup.OpenTracker.consumeHomeOpen()
        when {
            // A role prompt from setup just returned (becoming the home app starts home over setup): back to setup,
            // which moves on to its next step.
            app.barebone.ui.setup.SetupFlow.take(this) -> startActivity(app.barebone.ui.setup.SetupActivity.intent(this))
            // Each open of Barebone while another app is the home app asks again; Not now only skips this open.
            opened && app.barebone.ui.setup.SetupActivity.needed(this) ->
                startActivity(app.barebone.ui.setup.SetupActivity.intent(this))
        }
    }

    override fun onResume() {
        super.onResume()
        suppressHomeGestures()
        hideIdleImeSoon()
        app.barebone.bridge.StepStore.get(this).setHomeVisible(true)
    }

    override fun onPause() {
        super.onPause()
        app.barebone.bridge.StepStore.get(this).setHomeVisible(false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideIdleImeSoon()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            homeReset.value += 1
            suppressHomeGestures()
            hideIdleImeSoon()
        }
    }

    private fun suppressHomeGestures() {
        val token = ++gestureGate
        gesturesReady.value = false
        window.decorView.postDelayed({
            if (token == gestureGate) gesturesReady.value = true
        }, 450)
    }

    private fun hideIdleImeSoon() {
        hideIdleIme()
        window.decorView.post { hideIdleIme() }
    }

    private fun hideIdleIme() {
        if (allowIme) return
        currentFocus?.clearFocus()
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        NativeDrawer.warm(this)
        val repo = BareboneApp.instance.repository
        setContent {
            // Chromium start-up for the first web app, once home is up (runs once per process).
            LaunchedEffect(Unit) {
                withFrameNanos {
                    app.barebone.webview.WebViewWarmup.scheduleAfterFirstFrame(this@HomeActivity)
                }
            }
            AppBareboneTheme {
                val cfg = LocalBareboneConfig.current
                val light = cfg.colors.mode.equals("light", ignoreCase = true)
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
                val apps by repo.observeApps().collectAsState(initial = emptyList())
                val recentsRows by repo.observeRecents().collectAsState(initial = emptyList())
                var query by remember { mutableStateOf("") }
                var searchOpen by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()
                // The bar and the mic open the web Agent, or the way to install it.
                fun showAgent(action: String) {
                    scope.launch { AgentLink.open(this@HomeActivity, repo, action) }
                }
                val nativeApps by NativeDrawer.apps.collectAsState()
                val pagerState = rememberPagerState(pageCount = { 2 })
                val reset by homeReset.collectAsState()
                val searchGesturesReady by gesturesReady.collectAsState()
                val focusManager = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                val density = LocalDensity.current
                val agentSpanPx = with(density) {
                    (LocalConfiguration.current.screenHeightDp * 0.92f).dp.toPx()
                }
                var imeVisible by remember { mutableStateOf(false) }
                val imeInsets = WindowInsets.ime
                // Boolean only. Reading the inset height here would recompose the home
                // WebView on every frame of the keyboard animation.
                LaunchedEffect(imeInsets) {
                    snapshotFlow { imeInsets.getBottom(density) > 0 }
                        .distinctUntilChanged()
                        .collect { imeVisible = it }
                }
                var searchShown by remember { mutableStateOf(false) }
                var imeWanted by remember { mutableStateOf(false) }
                SideEffect { allowIme = imeWanted }
                LaunchedEffect(searchOpen, pagerState.currentPage, searchGesturesReady) {
                    if (!searchOpen && (pagerState.currentPage == 0 || !searchGesturesReady)) {
                        focusManager.clearFocus(true)
                        keyboard?.hide()
                    }
                }
                val pull = remember { Animatable(0f) }
                val openPx = with(density) { cfg.home.searchOpenDp.dp.toPx() }
                val searchSnapPx = openPx * cfg.home.searchSnap
                // Commit distance follows agentOpenDp, same scale as search (~100dp).
                // A swipe up only shows the hints, so nothing tracks the finger.
                val agentCommitPx = with(density) { cfg.home.agentOpenDp.dp.toPx() } * cfg.home.agentSnap
                val agentFlingPx = with(density) { 32.dp.toPx() }
                val searchSpringIn = remember { spring<Float>(dampingRatio = 0.82f, stiffness = 900f) }
                val searchSpringOut = remember { spring<Float>(dampingRatio = 0.9f, stiffness = 1100f) }
                val gesturesReadyRef = rememberUpdatedState(searchGesturesReady)
                val searchOpenRef = rememberUpdatedState(searchOpen)
                val openPxRef = rememberUpdatedState(openPx)
                val agentSpanRef = rememberUpdatedState(agentSpanPx)
                val agentCommitRef = rememberUpdatedState(agentCommitPx)
                val agentFlingRef = rememberUpdatedState(agentFlingPx)
                // Counts swipes up and to the right, which lead nowhere; each plays the hints once (SwipeHints), 0 hides them.
                var hints by remember { mutableIntStateOf(0) }
                var peekUp by remember { mutableFloatStateOf(0f) }
                var peekUpVelocity by remember { mutableFloatStateOf(0f) }
                var peekSampleAt by remember { mutableLongStateOf(0L) }
                val webLaunchables = remember(apps) { apps.map { Launchable.Web(it) } }
                val nativeLaunchables = remember(nativeApps) { nativeApps.map { Launchable.Native(it) } }
                val recents = remember(recentsRows, apps, nativeApps) {
                    recentsRows.mapNotNull { row ->
                        when (row.kind) {
                            RecentLaunchEntity.KIND_WEB ->
                                apps.find { it.id == row.webAppId }?.let { Launchable.Web(it) }
                            RecentLaunchEntity.KIND_NATIVE ->
                                nativeApps.find {
                                    it.packageName == row.packageName && it.activityName == row.activityName
                                }?.let { Launchable.Native(it) }
                            else -> null
                        }
                    }
                }
                val searchResults = remember(query, webLaunchables, nativeLaunchables) {
                    filterLaunchables(query, webLaunchables, nativeLaunchables)
                }

                fun open(item: Launchable) {
                    when (item) {
                        is Launchable.Web -> {
                            val slug = item.app.workspaceSlug
                            if (slug != null) {
                                startActivity(WorkspaceLaunchActivity.intent(this@HomeActivity, slug))
                            } else {
                                startActivity(WebViewHostActivity.intent(this@HomeActivity, item.app.id))
                                scope.launch { repo.recordWebLaunch(item.app) }
                            }
                        }
                        is Launchable.Native -> {
                            if (NativeDrawer.isSettings(item.app, this@HomeActivity)) {
                                startActivity(SettingsActivity.intent(this@HomeActivity))
                            } else {
                                val launch = Intent(Intent.ACTION_MAIN)
                                    .addCategory(Intent.CATEGORY_LAUNCHER)
                                    .setClassName(item.app.packageName, item.app.activityName)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                // The app may have been removed or disabled a moment ago; that must not take the home screen down.
                                if (runCatching { startActivity(launch) }.isFailure) {
                                    android.widget.Toast.makeText(this@HomeActivity, "${item.app.label} can't be opened.", android.widget.Toast.LENGTH_SHORT).show()
                                    return
                                }
                            }
                            scope.launch {
                                repo.recordNativeLaunch(item.app.packageName, item.app.activityName, item.app.label)
                            }
                        }
                    }
                }

                fun armSearch(pullPx: Float) {
                    if (pullPx > 0.5f && !searchShown) {
                        searchShown = true
                        hints = 0
                    }
                    if (!imeWanted && pullPx >= searchSnapPx) {
                        allowIme = true
                        imeWanted = true
                    }
                }

                fun clearSearchPull() {
                    searchOpen = false
                    imeWanted = false
                    searchShown = false
                    query = ""
                }

                suspend fun snapPull() {
                    val shouldOpen = pull.value > searchSnapPx
                    searchOpen = shouldOpen
                    if (shouldOpen) {
                        allowIme = true
                        imeWanted = true
                        searchShown = true
                    } else {
                        imeWanted = false
                    }
                    pull.animateTo(if (shouldOpen) openPx else 0f, if (shouldOpen) searchSpringIn else searchSpringOut)
                    if (!shouldOpen) {
                        query = ""
                        searchShown = false
                    }
                }

                fun finishHomePeek() {
                    if (peekUp > 0.5f && pull.value <= 0f && !searchOpenRef.value) {
                        val flung = peekUpVelocity > 800f && peekUp >= agentFlingRef.value
                        if (peekUp >= agentCommitRef.value || flung) hints++
                    } else if (pull.value > 0f) {
                        scope.launch { snapPull() }
                    }
                    peekUpVelocity = 0f
                    peekSampleAt = 0L
                }

                fun onHomePeekDelta(amount: Float) {
                    if (!gesturesReadyRef.value) return
                    val agent = !searchOpenRef.value && pull.value <= 0f && (peekUp > 0f || amount < 0f)
                    if (agent) {
                        if (peekUp <= 0.5f) {
                            peekUpVelocity = 0f
                            peekSampleAt = 0L
                        }
                        val now = SystemClock.uptimeMillis()
                        if (peekSampleAt != 0L) {
                            val dt = (now - peekSampleAt).coerceIn(1L, 48L)
                            val upward = -amount / dt * 1000f
                            peekUpVelocity = peekUpVelocity * 0.4f + upward * 0.6f
                        }
                        peekSampleAt = now
                        val span = agentSpanRef.value.coerceAtLeast(1f)
                        peekUp = (peekUp - amount).coerceIn(0f, span)
                    } else {
                        peekUp = 0f
                        val next = (pull.value + amount).coerceIn(0f, openPxRef.value * 1.15f)
                        scope.launch(start = CoroutineStart.UNDISPATCHED) { pull.snapTo(next) }
                        if (next == 0f) clearSearchPull() else armSearch(next)
                    }
                }

                fun onHomePeekFinished() {
                    finishHomePeek()
                    peekUp = 0f
                }

                suspend fun closeSearch() {
                    searchOpen = false
                    imeWanted = false
                    query = ""
                    pull.animateTo(0f, searchSpringOut)
                    searchShown = false
                }

                val nestedScroll = object : NestedScrollConnection {
                        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                            if (!searchGesturesReady || searchOpen) return Offset.Zero
                            if (available.y < 0f && pull.value > 0f) {
                                val next = (pull.value + available.y).coerceAtLeast(0f)
                                val consumed = next - pull.value
                                scope.launch(start = CoroutineStart.UNDISPATCHED) { pull.snapTo(next) }
                                if (next == 0f) clearSearchPull() else armSearch(next)
                                return Offset(0f, consumed)
                            }
                            return Offset.Zero
                        }

                        override fun onPostScroll(
                            consumed: Offset,
                            available: Offset,
                            source: NestedScrollSource,
                        ): Offset {
                            // The app list at its top. Only the finger pulls: a fling that reaches the top just stops there.
                            if (searchGesturesReady && !searchOpen && available.y > 0f && source == NestedScrollSource.UserInput) {
                                val next = (pull.value + available.y).coerceAtMost(openPx * 1.15f)
                                val consumedY = next - pull.value
                                scope.launch(start = CoroutineStart.UNDISPATCHED) { pull.snapTo(next) }
                                armSearch(next)
                                return Offset(0f, consumedY)
                            }
                            return Offset.Zero
                        }

                        override suspend fun onPreFling(available: Velocity): Velocity {
                            if (searchGesturesReady && !searchOpen && pull.value > 0f) {
                                snapPull()
                                return available
                            }
                            return Velocity.Zero
                        }
                }

                LaunchedEffect(reset) {
                    if (reset > 0) {
                        pagerState.animateScrollToPage(0)
                        closeSearch()
                    }
                }

                // Always on: with nothing left to close, Back does nothing here. Android 11 would finish the home screen.
                BackHandler {
                    if (searchOpen) {
                        scope.launch { closeSearch() }
                    } else if (pagerState.currentPage != 0) {
                        scope.launch { pagerState.animateScrollToPage(0) }
                    }
                }

                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().nestedScroll(nestedScroll)) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(cfg.colors.background)
                            .graphicsLayer {
                                val p = (pull.value / openPx).coerceIn(0f, 1f)
                                scaleX = 1f - 0.08f * p
                                scaleY = 1f - 0.08f * p
                            },
                    )
                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 1,
                        userScrollEnabled = !searchOpen && !searchShown,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val p = (pull.value / openPx).coerceIn(0f, 1f)
                                scaleX = 1f - 0.08f * p
                                scaleY = 1f - 0.08f * p
                                translationY = 48f * p
                                // The results are a list drawn where the app list is, so that one goes away; the home page only dims.
                                alpha = if (pagerState.currentPage == 0) 1f - 0.5f * p else 1f - p
                            },
                    ) { page ->
                        if (page == 0) {
                            HomeScreen(
                                recents = recents,
                                hints = hints,
                                onOpen = ::open,
                                onAskAi = { showAgent(AgentLink.ASK) },
                                onDictate = { showAgent(AgentLink.LISTEN) },
                                modifier = Modifier.fillMaxSize(),
                                peekEnabled = searchGesturesReady && !searchOpen,
                                onPeekDelta = ::onHomePeekDelta,
                                onSwipeRight = { hints++ },
                                onPeekEnd = ::onHomePeekFinished,
                                onPeekCancel = ::onHomePeekFinished,
                                chromeModifier = Modifier.pointerInput(Unit) {
                                        detectVerticalDragGestures(
                                            onDragStart = { peekUp = 0f },
                                            onDragCancel = { onHomePeekFinished() },
                                            onDragEnd = { onHomePeekFinished() },
                                            onVerticalDrag = { change, amount ->
                                                change.consume()
                                                onHomePeekDelta(amount)
                                            },
                                        )
                                    },
                            )
                        } else {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.background),
                            ) {
                                AllAppsPage(
                                    myApps = apps.filter { it.workspaceSlug != null },
                                    webApps = apps.filter { it.workspaceSlug == null || it.pinned },
                                    nativeApps = nativeApps,
                                    onOpen = ::open,
                                    onSettings = { startActivity(SettingsActivity.intent(this@HomeActivity)) },
                                )
                            }
                        }
                    }
                    val searchScrim = MaterialTheme.colorScheme.scrim
                    Box(
                        Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val p = (pull.value / openPx).coerceIn(0f, 1f)
                                if (p > 0f) drawRect(searchScrim.copy(alpha = 0.45f * p))
                            },
                    )
                    AppSearchOverlay(
                        progress = { pull.value / openPx },
                        query = query,
                        onQueryChange = { query = it },
                        results = searchResults,
                        imeWanted = imeWanted,
                        interactive = searchShown,
                        onOpen = { item ->
                            scope.launch { closeSearch() }
                            open(item)
                        },
                        onDismiss = { scope.launch { closeSearch() } },
                        onPullDelta = { amount ->
                            val next = (pull.value + amount).coerceIn(0f, openPx * 1.15f)
                            scope.launch(start = CoroutineStart.UNDISPATCHED) { pull.snapTo(next) }
                            if (next == 0f) clearSearchPull()
                        },
                        onPullEnd = { scope.launch { snapPull() } },
                    )
                }
                }
            }
        }
        window.decorView.post { BridgeService.start(this) }
    }
}
