package app.barebone

import app.barebone.flavor.FlavorFeatures
import android.app.Application
import android.content.res.Configuration
import androidx.room.Room
import app.barebone.agent.AgentSession
import app.barebone.config.ConfigStore
import app.barebone.data.AppDatabase
import app.barebone.data.AppRepository
import app.barebone.ui.home.NativeDrawer
import app.barebone.workspace.AgentWorkspace
import app.barebone.workspace.MyAppsStore
import app.barebone.workspace.WorkspaceDirs
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class BareboneApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var repository: AppRepository
        private set
    lateinit var configStore: ConfigStore
        private set
    lateinit var myApps: MyAppsStore
        private set
    lateinit var agentWorkspace: AgentWorkspace
        private set

    /** Process-scoped background work (database snapshot, startup syncs). Lives as long as the process. */
    val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Night bit of the uiMode last seen; only a flip of this bit can change a resolved "auto" appearance. */
    private var lastNightMode = -1

    /**
     * Appearance "auto" is resolved against the OS at load time, so an OS light/dark flip needs a reload.
     * Other configuration changes (rotation, font scale, locale) do not, so they are ignored.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val night = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night == lastNightMode) return
        lastNightMode = night
        if (!::configStore.isInitialized) return
        if (configStore.config.value.theme.appearance == "auto") configStore.reload()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Before anything reads the catalog. Called directly, not looked up by name, so R8 keeps it.
        app.barebone.bridge.BridgeModules.install(BridgeProviders.all)
        lastNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        // Shows the home-app prompt each time Barebone is opened while it isn't the home app.
        app.barebone.ui.setup.OpenTracker.install(this)
        database = Room.databaseBuilder(this, AppDatabase::class.java, "barebone.db")
            .addMigrations(
                app.barebone.data.MIGRATION_12_13, app.barebone.data.MIGRATION_13_14, app.barebone.data.MIGRATION_14_15,
                app.barebone.data.MIGRATION_15_16, app.barebone.data.MIGRATION_16_17,
            )
            .build()
        repository = AppRepository(database)
        // The host activity reads installed apps from this snapshot before loadUrl, so it must be filled from the database
        // off the main thread. Process-scoped: it lives as long as the database.
        repository.startSnapshot(ioScope)
        // What the bridge modules reach from receivers, tiles and listeners: the launcher's repository, screens and service.
        app.barebone.bridge.HostRuntime.install(this, repository, LauncherHost.ui)
        app.barebone.bridge.HostRuntime.develop = app.barebone.ui.develop.LauncherDevelop(this)
        app.barebone.bridge.BridgeHost.install(LauncherHost.launcher)
        app.barebone.bridge.BridgeModules.onAppCreate(this)
        // An app that keeps running with a foreground service keeps its WebViews resumed until the last one ends.
        app.barebone.background.AppForegroundService.addListener { _, active ->
            if (active) app.barebone.webview.WebViewHostRuntime.fgsStarted() else app.barebone.webview.WebViewHostRuntime.fgsEnded()
        }
        app.barebone.webview.LocalOriginPathHandler.assets = assets
        configStore = ConfigStore(this).also { it.start() }
        // Accent from wallpaper (8.3): re-resolve when the system wallpaper colours change, without a restart.
        // The callback can fire repeatedly, so it is debounced and the reload runs off the main thread.
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val reload = Runnable {
                if (configStore.config.value.theme.accent == app.barebone.config.ThemeSettings.WALLPAPER) {
                    Thread { runCatching { configStore.reload() } }.start()
                }
            }
            android.app.WallpaperManager.getInstance(this).addOnColorsChangedListener(
                { _, _ ->
                    main.removeCallbacks(reload)
                    main.postDelayed(reload, 500)
                },
                main,
            )
        }
        // Frame-time probe (8.4): about 1 s after launch, off the critical path. Reloads only if the tier changed.
        app.barebone.device.DeviceTierProbe.schedule(this) { configStore.reload() }
        Thread { runCatching { app.barebone.agent.AgentKeyStore.importProvisioned(this) } }.start()
        // Before any WebView loads a profile: profiles of deleted apps that were in use when they were removed.
        runCatching { app.barebone.webview.BareboneWebViewConfig.deletePendingProfiles(this) }
        WorkspaceDirs.ensure(this)
        myApps = MyAppsStore(this)
        agentWorkspace = AgentWorkspace(File(filesDir, "config/agent.recents"))
        // Reads every saved agent session's metadata, so it runs on IO. AgentSession.ensureLoaded is guarded by its
        // lock, so a main-thread caller that gets there first simply does the load itself.
        ioScope.launch { AgentSession.syncPreviewSlug() }
        NativeDrawer.warm(this)
        // Daily "still want this?" review of special access (30-day reminder, 90-day removal).
        runCatching { app.barebone.special.SpecialReviewRunner.ensureScheduled(this) }
        Thread {
            runCatching { kotlinx.coroutines.runBlocking { app.barebone.special.SpecialReviewRunner.runCheck(this@BareboneApp) } }
        }.start()
        // The usage log is trimmed at most once a day (30 days, newest 20,000 rows); see UsageLogRetention.
        Thread {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    repository.pruneUsageLogIfDue(getSharedPreferences(app.barebone.data.UsageLogRetention.PREF_FILE, MODE_PRIVATE))
                }
            }
        }.start()
        // Catch up on `periodic:N` work for manifests that changed while no hook ran
        // (after an update or an agent edit).
        Thread {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    app.barebone.background.PeriodicTriggers.syncAll(this@BareboneApp, repository)
                }
            }
        }.start()
        // Each bridge module restores what an update or a force stop dropped (geofences are proximity alerts).
        app.barebone.bridge.BridgeModules.onAppStarted(this)
        // "Open with" aliases follow the installed apps' `handles` (after an update or an agent edit).
        app.barebone.ui.handlers.HandlerAliases.syncSoon(this)
        // Role components follow the special role grants.
        app.barebone.roles.RoleComponents.syncSoon(this)
    }

    companion object {
        lateinit var instance: BareboneApp
            private set
    }
}
