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
            .addMigrations(app.barebone.data.MIGRATION_12_13, app.barebone.data.MIGRATION_13_14, app.barebone.data.MIGRATION_14_15)
            .fallbackToDestructiveMigration()
            .build()
        repository = AppRepository(database)
        // What the bridge modules reach from receivers, tiles and listeners: the launcher's repository, screens and service.
        app.barebone.bridge.HostRuntime.install(this, repository, LauncherHost.ui)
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
        // Folders of features this build no longer has (bundled samples, CDN dependency store, asset packs, package
        // installs and their overlays, pins and rollback copies). Nothing reads them any more. The samples are hosted
        // websites now, so the rows of the old bundled copies (`bundled:<id>`) are uninstalled with their grants.
        // DEVICE-UNCHECKED (cleanup): update a phone that had bundled samples open and check they leave the home list
        // and Settings, and that the app starts normally.
        Thread {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    for (row in database.webApps().all()) {
                        if (row.id.startsWith("bundled:")) runCatching { repository.uninstall(row.id) }
                    }
                }
            }
            for (name in listOf("bundled", "deps", "packs", "overlay", "keys", "rollback", "staging")) {
                runCatching { File(filesDir, "barebone/$name").deleteRecursively() }
            }
        }.start()
        agentWorkspace = AgentWorkspace(File(filesDir, "config/agent.recents"))
        AgentSession.syncPreviewSlug()
        NativeDrawer.warm(this)
        // Daily "still want this?" review of special access (30-day reminder, 90-day removal).
        runCatching { app.barebone.special.SpecialReviewRunner.ensureScheduled(this) }
        Thread {
            runCatching { kotlinx.coroutines.runBlocking { app.barebone.special.SpecialReviewRunner.runCheck(this@BareboneApp) } }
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
