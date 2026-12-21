package app.barebone.ui.settings

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.webkit.GeolocationPermissions
import app.barebone.BareboneApp
import app.barebone.BuildConfig
import app.barebone.R
import app.barebone.agent.AgentKeyStore
import app.barebone.agent.OpenRouterSignIn
import app.barebone.agent.AgentModelChoices
import app.barebone.agent.AgentSession
import app.barebone.agent.AgentWeb
import app.barebone.background.BackgroundPolicy
import app.barebone.bridge.BridgeService
import app.barebone.catalog.Capability
import app.barebone.catalog.GrantLevel
import app.barebone.catalog.Risk
import app.barebone.catalog.isGranted
import app.barebone.config.ConfigStore
import app.barebone.config.Toml
import app.barebone.config.ThemeSettings
import app.barebone.config.parseAgent
import app.barebone.config.parseLimits
import app.barebone.config.parseLinks
import app.barebone.config.parseShell
import app.barebone.data.UsageLogEntity
import app.barebone.data.WebAppEntity
import app.barebone.data.declaredCapabilities
import app.barebone.device.DeviceTierProbe
import app.barebone.device.DeviceTierStore
import app.barebone.flavor.FlavorFeatures
import app.barebone.permissions.OsPermissionHelper
import app.barebone.registry.SiteIcon
import app.barebone.registry.WebsiteApps
import app.barebone.special.SpecialReview
import app.barebone.ui.handlers.HandlerAlias
import app.barebone.ui.handlers.HandlerDefaults
import app.barebone.ui.host.WebViewHostActivity
import app.barebone.ui.setup.SetupActivity
import app.barebone.ui.special.SpecialGrantActivity
import app.barebone.ui.theme.toCssHex
import app.barebone.ui.workspace.WorkspaceLaunchActivity
import app.barebone.workspace.BarebonePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The methods of the Settings page (`assets/settings/`), one entry per name. The page reaches this only through the
 * `bbSettings` message channel [SettingsActivity] adds to its own WebView: no web app or agent app has it, so these
 * methods can act for the user without a consent sheet (the user is on the Settings screen).
 *
 * [call] is pure routing and validation over [JsonObject] (kotlinx, so the JVM tests run it); a handler checks its
 * params before it touches anything, so a bad call changes nothing. [context] is only used when a handler needs it
 * (the activity that hosts the page).
 */
class SettingsBridge(private val context: () -> Context) {
    /** A refusal with the code the page sees (`bad_params`, `not_found`, ...). */
    class Failure(val code: String, message: String) : Exception(message)

    sealed class Outcome {
        data class Ok(val result: JsonElement) : Outcome()
        data class Err(val code: String, val message: String) : Outcome()
    }

    private val store: ConfigStore get() = BareboneApp.instance.configStore
    private val repo get() = BareboneApp.instance.repository
    private val myApps get() = BareboneApp.instance.myApps

    private val handlers: Map<String, suspend (JsonObject) -> JsonElement> = mapOf(
        "state.get" to h { _ -> stateGet() },
        "theme.set" to h(this::themeSet),
        "theme.reduceTransparency" to h { p -> val on = p.reqBool("on"); io { store.setReduceTransparency(on) }; JsonNull },
        "theme.monochromeIcons" to h { p -> val on = p.reqBool("on"); io { store.setMonochromeIcons(on) }; JsonNull },
        "home.set" to h(this::homeSet),
        "links.set" to h(this::linksSet),
        "limits.set" to h(this::limitsSet),
        "agent.set" to h(this::agentSet),
        "agent.signOut" to h { _ -> io { AgentKeyStore.clear(context()) }; JsonNull },
        "agent.signIn" to h { _ -> onMain { OpenRouterSignIn.startNotifying(context()) }; JsonNull },
        "agent.pasteKey" to h { _ -> onMain { context().startActivity(Intent(context(), AgentPasteKeyActivity::class.java)) }; JsonNull },
        "apps.list" to h { _ -> appsList() },
        "apps.detail" to h(this::appsDetail),
        "apps.open" to h(this::appsOpen),
        "apps.setGrant" to h(this::appsSetGrant),
        "apps.reviewSpecial" to h(this::appsReviewSpecial),
        "apps.setTools" to h(this::appsSetTools),
        "apps.forgetOpenWith" to h(this::appsForgetOpenWith),
        "apps.clearFolder" to h(this::appsClearFolder),
        "apps.clearCache" to h(this::appsClearCache),
        "apps.runBackground" to h(this::appsRunBackground),
        "apps.uninstall" to h(this::appsUninstall),
        "apps.exportProject" to h(this::appsExportProject),
        "apps.deleteProject" to h(this::appsDeleteProject),
        "apps.resetGrants" to h(this::appsResetGrants),
        "log.list" to h(this::logList),
        "config.files" to h { _ -> io { JsonArray(store.listFiles().map { JsonPrimitive(it) }) } },
        "config.read" to h { p -> val path = p.reqStr("path"); io { JsonPrimitive(store.read(path)) } },
        "config.write" to h { p ->
            val path = p.reqStr("path")
            val body = p.reqStr("body", allowEmpty = true)
            io { store.write(path, body) }
            JsonNull
        },
        "config.reset" to h { p -> val file = p.optStr("file"); io { store.reset(file) }; JsonNull },
        "device.resetTier" to h { _ -> deviceResetTier() },
        "open.androidSettings" to h { _ -> startExternal(Intent(Settings.ACTION_SETTINGS)) },
        "open.setup" to h { _ -> startExternal(SetupActivity.intent(context())) },
        "open.defaultApps" to h { _ -> openDefaultApps() },
        "open.url" to h(this::openUrl),
    )

    private fun h(block: suspend (JsonObject) -> JsonElement): suspend (JsonObject) -> JsonElement = block

    /** Every method name; the page and the tests are checked against this list. */
    val methods: Set<String> get() = handlers.keys

    suspend fun call(method: String, params: JsonObject): Outcome {
        val handler = handlers[method] ?: return Outcome.Err("unknown_method", "unknown method: $method")
        return try {
            Outcome.Ok(handler(params))
        } catch (e: Failure) {
            Outcome.Err(e.code, e.message ?: e.code)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            Outcome.Err("bad_params", e.message ?: "bad params")
        } catch (e: Exception) {
            Outcome.Err("failed", e.message ?: "Could not finish")
        }
    }

    // ---- state ----

    private suspend fun stateGet(): JsonElement = io {
        val config = store.config.value
        val keySource = AgentKeyStore.source(context())
        val roles = context().getSystemService(RoleManager::class.java)
        buildJsonObject {
            put("version", BuildConfig.VERSION_NAME)
            put("debug", BuildConfig.DEBUG)
            put("sharedFolders", FlavorFeatures.sharedFolders != null)
            putJsonObject("theme") {
                put("accent", config.theme.accent)
                put("appearance", config.theme.appearance)
                put("reduceTransparency", config.theme.reduceTransparency)
                put("monochromeIcons", config.theme.monochromeIcons)
                putJsonArray("presets") {
                    ThemeSettings.PRESETS.forEach { (name, value) ->
                        add(buildJsonObject { put("name", name); put("value", value) })
                    }
                }
                put("wallpaperValue", ThemeSettings.WALLPAPER)
            }
            putJsonObject("home") {
                put("typeScale", config.shell.typeScale)
                put("recentsCount", config.shell.recentsCount)
                put("wallpaper", config.shell.wallpaper.toCssHex())
                put("searchCenter", config.shell.searchCenter)
            }
            putJsonObject("links") {
                put("fallbackBrowser", config.links.fallbackBrowser)
                put("customTabs", config.links.customTab)
            }
            putJsonObject("limits") {
                put("maxTextBytes", config.limits.maxTextBytes)
                put("maxBinaryBytes", config.limits.maxBinaryBytes)
                put("maxFiles", config.limits.maxFiles)
                put("maxPackageBytes", config.limits.maxPackageBytes)
            }
            putJsonObject("agent") {
                put("signedIn", keySource != null)
                put("keySource", keySource)
                put("model", config.agent.model)
                putJsonArray("models") {
                    AgentModelChoices.ALL.forEach { c ->
                        add(buildJsonObject { put("id", c.id); put("label", c.label); put("free", c.free) })
                    }
                }
                put("modelKnown", AgentModelChoices.find(config.agent.model) != null)
                put("freeNote", if (AgentModelChoices.isFree(config.agent.model)) AgentModelChoices.FREE_TRAINING_NOTE else "")
                put("effort", config.agent.effort)
                putJsonArray("efforts") { AgentModelChoices.EFFORTS.forEach { add(JsonPrimitive(it)) } }
                put("fast", config.agent.fast)
                put("webRead", config.agent.webRead)
                put("webLabel", AgentWeb.SETTING)
                put("maxTokens", config.agent.maxTokens)
                put("contextWindow", config.agent.contextWindow)
            }
            putJsonObject("roles") {
                put("home", roles?.isRoleHeld(RoleManager.ROLE_HOME) == true)
                put("browser", roles?.isRoleHeld(RoleManager.ROLE_BROWSER) == true)
            }
        }
    }

    // ---- config writers ----

    /** A config file as it is on disk now (not the flow's value, which lags a write by a main-thread post). */
    private fun onDisk(file: String): Map<String, String> =
        Toml.parse(runCatching { store.read(file) }.getOrDefault(""))

    private suspend fun themeSet(p: JsonObject): JsonElement {
        val accent = p.optStr("accent")
        val appearance = p.optStr("appearance")
        if (accent == null && appearance == null) throw Failure("bad_params", "accent or appearance is required")
        if (accent != null && ThemeSettings.normalizeAccent(accent) == null) throw Failure("bad_params", "unknown accent: $accent")
        if (appearance != null && appearance.trim().lowercase() !in ThemeSettings.APPEARANCES) {
            throw Failure("bad_params", "appearance must be one of ${ThemeSettings.APPEARANCES}")
        }
        io {
            val current = ThemeSettings.fromMap(onDisk("theme.toml"))
            store.setTheme(accent ?: current.accent, appearance)
        }
        return JsonNull
    }

    private suspend fun homeSet(p: JsonObject): JsonElement {
        val typeScale = p.optNum("typeScale")
        val recents = p.optNum("recentsCount")
        val wallpaper = p.optStr("wallpaper")
        val center = p.optBool("searchCenter")
        if (typeScale == null && recents == null && wallpaper == null && center == null) {
            throw Failure("bad_params", "nothing to change")
        }
        if (wallpaper != null && !HEX.matches(wallpaper.trim())) throw Failure("bad_params", "wallpaper must be a #hex colour")
        io {
            val shell = parseShell(onDisk("shell.toml"))
            store.write(
                "shell.toml",
                Toml.encode(
                    listOf(
                        "dock_radius" to shell.dockRadius,
                        "dock_alpha" to shell.dockAlpha,
                        "search_center" to (center ?: shell.searchCenter),
                        "wallpaper" to (wallpaper?.trim() ?: shell.wallpaper.toCssHex()),
                        "type_scale" to (typeScale?.toFloat()?.coerceIn(0.8f, 1.4f) ?: shell.typeScale),
                        "recents_count" to (recents?.toInt()?.coerceIn(0, 8) ?: shell.recentsCount),
                    ),
                ),
            )
        }
        return JsonNull
    }

    private suspend fun linksSet(p: JsonObject): JsonElement {
        val browser = p.optStr("fallbackBrowser")
        val tabs = p.optBool("customTabs")
        if (browser == null && tabs == null) throw Failure("bad_params", "nothing to change")
        io {
            val links = parseLinks(onDisk("links.toml"))
            store.write(
                "links.toml",
                Toml.encode(
                    listOf(
                        "fallback_browser" to (browser?.trim() ?: links.fallbackBrowser),
                        "open_in" to (if (tabs ?: links.customTab) "tab" else "browser"),
                    ),
                ),
            )
        }
        return JsonNull
    }

    private suspend fun limitsSet(p: JsonObject): JsonElement {
        val text = p.optNum("maxTextBytes")
        val binary = p.optNum("maxBinaryBytes")
        val files = p.optNum("maxFiles")
        val pkg = p.optNum("maxPackageBytes")
        if (text == null && binary == null && files == null && pkg == null) throw Failure("bad_params", "nothing to change")
        io {
            val now = parseLimits(onDisk("limits.toml"))
            // Clamped like parseLimits does, so what is written is what will be used.
            val next = BarebonePaths.clampLimits(
                text = text?.toLong() ?: now.maxTextBytes,
                binary = binary?.toLong() ?: now.maxBinaryBytes,
                files = files?.toInt() ?: now.maxFiles,
                pkg = pkg?.toLong() ?: now.maxPackageBytes,
            )
            store.write(
                "limits.toml",
                Toml.encode(
                    listOf(
                        "max_text_bytes" to next.maxTextBytes.toInt(),
                        "max_binary_bytes" to next.maxBinaryBytes.toInt(),
                        "max_files" to next.maxFiles,
                        "max_package_bytes" to next.maxPackageBytes.toInt(),
                    ),
                ),
            )
        }
        return JsonNull
    }

    private suspend fun agentSet(p: JsonObject): JsonElement {
        val model = p.optStr("model")?.trim()
        val effort = p.optStr("effort")
        val fast = p.optBool("fast")
        val webRead = p.optBool("webRead")
        val maxTokens = p.optNum("maxTokens")
        val window = p.optNum("contextWindow")
        if (listOf<Any?>(model, effort, fast, webRead, maxTokens, window).all { it == null }) {
            throw Failure("bad_params", "nothing to change")
        }
        if (model != null && model.isEmpty()) throw Failure("bad_params", "model is empty")
        if (effort != null && effort !in AgentModelChoices.EFFORTS) throw Failure("bad_params", "effort must be one of ${AgentModelChoices.EFFORTS}")
        io {
            val agent = parseAgent(onDisk("agent.toml"))
            val next = agent.copy(
                model = model ?: agent.model,
                effort = effort ?: agent.effort,
                fast = fast ?: agent.fast,
                webRead = webRead ?: agent.webRead,
                maxTokens = maxTokens?.toInt()?.coerceIn(256, 32_768) ?: agent.maxTokens,
                contextWindow = window?.toInt()?.coerceIn(8_000, 2_000_000) ?: agent.contextWindow,
            )
            store.write("agent.toml", next.toToml())
        }
        return JsonNull
    }

    private suspend fun deviceResetTier(): JsonElement {
        io {
            DeviceTierStore.reset(context())
            DeviceTierProbe.schedule(context()) { store.reload() }
            store.reload()
        }
        return JsonNull
    }

    // ---- apps ----

    private suspend fun rows(): List<WebAppEntity> = repo.observeApps().first()

    private suspend fun rowOrNull(id: String): WebAppEntity? = rows().find { it.id == id }

    private suspend fun row(id: String): WebAppEntity = rowOrNull(id) ?: throw Failure("not_found", "unknown app")

    private fun grantedCount(grants: List<app.barebone.data.GrantEntity>): Int =
        grants.count { it.level != GrantLevel.DENIED.name }

    private fun item(app: WebAppEntity?, proj: app.barebone.workspace.ProjectInfo?, grants: Int): JsonObject = buildJsonObject {
        if (app != null) {
            put("id", app.id)
            put("name", app.name)
            put("origin", app.origin)
            put("startUrl", app.startUrl)
            put("kind", if (app.workspaceSlug != null) "mine" else "website")
            put("slug", app.workspaceSlug)
            put("insecure", app.origin.startsWith("http://"))
            put("icon", iconDataUrl(app))
        } else {
            put("id", JsonNull)
            put("name", proj?.name ?: "")
            put("origin", "")
            put("startUrl", "")
            put("kind", "mine")
            put("slug", proj?.slug)
            put("insecure", false)
            put("icon", JsonNull)
        }
        put("grantCount", grants)
    }

    /** The website icon the home drawer shows, as a small PNG data URL; null for apps without one. */
    private fun iconDataUrl(app: WebAppEntity): String? {
        if (app.tier != WebsiteApps.TIER) return null
        return runCatching {
            val bitmap = SiteIcon.decode(WebsiteApps.iconFile(context(), app.id)) ?: return null
            val size = 96
            val scaled = if (bitmap.width > size) android.graphics.Bitmap.createScaledBitmap(bitmap, size, size * bitmap.height / bitmap.width, true) else bitmap
            val out = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            "data:image/png;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }.getOrNull()
    }

    private suspend fun appsList(): JsonElement = io {
        val apps = rows()
        val byApp = repo.observeGrants().first().groupBy { it.webAppId }
        val onDisk = runCatching { myApps.listProjects() }.getOrDefault(emptyList())
        val slugs = apps.mapNotNull { it.workspaceSlug }.toSet()
        buildJsonArray {
            apps.forEach { add(item(it, null, grantedCount(byApp[it.id].orEmpty()))) }
            onDisk.filter { it.slug !in slugs }.forEach { add(item(null, it, 0)) }
        }
    }

    private suspend fun appsDetail(p: JsonObject): JsonElement {
        val id = p.optStr("id")
        val slug = p.optStr("slug")
        if (id == null && slug == null) throw Failure("bad_params", "id or slug is required")
        return io {
            val apps = rows()
            val app = if (id != null) apps.find { it.id == id } else apps.find { it.workspaceSlug == slug }
            val proj = (app?.workspaceSlug ?: slug)?.let { s -> runCatching { myApps.listProjects() }.getOrDefault(emptyList()).find { it.slug == s } }
            if (app == null && proj == null) throw Failure("not_found", "unknown app")
            val grants = if (app != null) repo.grantsForApp(app.id) else emptyList()
            val byCap = grants.associate { it.capability to it.level }
            val caps = app?.declaredCapabilities().orEmpty()
            val tools = if (app?.workspaceSlug != null) repo.toolChoices(app.id, app.workspaceSlug) else emptyList()
            val toolsOn = if (app != null && tools.isNotEmpty()) repo.toolsEnabled(app.id) else false
            val runs = if (app != null && Capability.BACKGROUND in caps) repo.observeBackgroundRuns(app.id).first() else emptyList()
            buildJsonObject {
                put("app", item(app, proj, grantedCount(grants)))
                putJsonArray("grants") {
                    caps.filter { it.risk != Risk.SPECIAL }.forEach { cap ->
                        val level = byCap[cap.id] ?: GrantLevel.DENIED.name
                        add(buildJsonObject {
                            put("cap", cap.id); put("title", cap.title); put("description", cap.description)
                            put("level", level); put("granted", level != GrantLevel.DENIED.name)
                        })
                    }
                }
                putJsonArray("special") {
                    caps.filter { it.risk == Risk.SPECIAL }.forEach { cap ->
                        add(buildJsonObject {
                            put("cap", cap.id); put("title", cap.title); put("description", cap.description)
                            put("granted", (byCap[cap.id] ?: GrantLevel.DENIED.name) != GrantLevel.DENIED.name)
                        })
                    }
                }
                if (app != null && Capability.BACKGROUND in caps) {
                    putJsonObject("background") {
                        put("declared", true)
                        put("granted", (byCap[Capability.BACKGROUND.id] ?: GrantLevel.DENIED.name) != GrantLevel.DENIED.name)
                        putJsonArray("runs") {
                            runs.forEach { r -> add(buildJsonObject { put("at", r.timestamp); put("result", backgroundRunResult(r)) }) }
                        }
                    }
                } else {
                    put("background", JsonNull)
                }
                if (app != null && tools.isNotEmpty()) {
                    putJsonObject("tools") {
                        putJsonArray("available") {
                            tools.forEach { (t, _) ->
                                add(buildJsonObject { put("name", t.name + if (t.isolate) " (isolated)" else ""); put("description", t.description) })
                            }
                        }
                        put("enabled", toolsOn)
                    }
                } else {
                    put("tools", JsonNull)
                }
                putJsonArray("openWith") {
                    if (app != null) {
                        HandlerDefaults(context()).forApp(app.id).forEach { alias ->
                            add(buildJsonObject {
                                put("key", alias.key)
                                put("label", alias.label.replaceFirstChar { it.uppercase() } + " from other apps")
                            })
                        }
                    }
                }
                if (app != null && caps.any { it.id.startsWith("files.") }) {
                    putJsonObject("files") {
                        val tree = app.filesTreeUri
                        put("folder", if (tree.isNullOrBlank()) null else (Uri.parse(tree).lastPathSegment ?: "Picked folder"))
                    }
                } else {
                    put("files", JsonNull)
                }
                if (proj != null) {
                    putJsonObject("project") { put("slug", proj.slug); put("path", proj.dir.path) }
                } else {
                    put("project", JsonNull)
                }
            }
        }
    }

    private suspend fun appsOpen(p: JsonObject): JsonElement {
        val id = p.optStr("id")
        val slug = p.optStr("slug")
        if (id == null && slug == null) throw Failure("bad_params", "id or slug is required")
        val intent = if (id != null) {
            val app = io { row(id) }
            if (app.workspaceSlug != null) WorkspaceLaunchActivity.intent(context(), app.workspaceSlug)
            else WebViewHostActivity.intent(context(), app.id)
        } else {
            val known = io { runCatching { myApps.listProjects() }.getOrDefault(emptyList()).any { it.slug == slug } }
            if (!known) throw Failure("not_found", "unknown project")
            WorkspaceLaunchActivity.intent(context(), slug!!)
        }
        onMain { context().startActivity(intent) }
        return JsonNull
    }

    private suspend fun appsSetGrant(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        val cap = Capability.fromId(p.reqStr("cap")) ?: throw Failure("bad_params", "unknown capability")
        val level = runCatching { GrantLevel.valueOf(p.reqStr("level")) }.getOrNull() ?: throw Failure("bad_params", "unknown level")
        // Special access is granted through its review sheet (screen lock, audit), never from here; removing it is fine.
        if (cap.risk == Risk.SPECIAL && level != GrantLevel.DENIED) {
            throw Failure("bad_params", "special access is granted through review")
        }
        io {
            val app = row(id)
            if (cap !in app.declaredCapabilities()) throw Failure("bad_params", "the app does not declare ${cap.id}")
            repo.setGrant(app.id, cap, level)
            // Same side effects as the old dashboard: "Remove" on special access is audited, location is forgotten.
            SpecialReview.dashboardAudit(cap, level)?.let { repo.log(app.id, "special", cap.id, null, it) }
            if (cap == Capability.LOCATION && level == GrantLevel.DENIED) {
                withContext(Dispatchers.Main) { GeolocationPermissions.getInstance().clear(app.origin) }
            }
        }
        return JsonNull
    }

    private suspend fun appsReviewSpecial(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        val cap = Capability.fromId(p.reqStr("cap")) ?: throw Failure("bad_params", "unknown capability")
        if (cap.risk != Risk.SPECIAL || !cap.available) throw Failure("bad_params", "${cap.id} has no review")
        io { row(id) }
        onMain { context().startActivity(SpecialGrantActivity.intent(context(), id, cap)) }
        return JsonNull
    }

    private suspend fun appsSetTools(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        val on = p.reqBool("on")
        io { row(id); repo.setToolsEnabled(id, on) }
        return JsonNull
    }

    private suspend fun appsForgetOpenWith(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        val key = p.reqStr("key")
        val alias = HandlerAlias.entries.find { it.key == key } ?: throw Failure("bad_params", "unknown key")
        io {
            val defaults = HandlerDefaults(context())
            if (defaults.get(alias) == id) defaults.clear(alias)
        }
        return JsonNull
    }

    private suspend fun appsClearFolder(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        io { row(id); repo.clearFilesTreeUri(id) }
        return JsonNull
    }

    private suspend fun appsClearCache(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        val row = io { row(id) }
        val ok = onMain {
            app.barebone.webview.BareboneWebViewConfig.clearAppCache(
                context(),
                app.barebone.webview.BareboneWebViewConfig.profileName(row.originId, row.origin),
            )
        }
        if (!ok) throw Failure("unsupported", "This phone's WebView cannot clear one app's cache")
        return JsonNull
    }

    private suspend fun appsRunBackground(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        io {
            row(id)
            if (!repo.grantLevel(id, Capability.BACKGROUND).isGranted()) throw Failure("not_granted", "Background is not allowed for this app")
        }
        BridgeService.backgroundTrigger(context(), id, BackgroundPolicy.MANUAL)
        return JsonNull
    }

    private suspend fun appsUninstall(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        io { row(id); repo.uninstall(id) }
        return JsonNull
    }

    private suspend fun appsExportProject(p: JsonObject): JsonElement {
        val slug = p.reqStr("slug")
        val folders = FlavorFeatures.sharedFolders ?: throw Failure("unavailable", "Export is not available in this build")
        // All files access is needed to write to Documents; the same switch the agent panel's folder picker opens.
        if (!folders.canRead()) {
            onMain { context().startActivity(folders.allFilesAccessIntent(context())) }
            return JsonPrimitive("Allow all files access, then export again")
        }
        return io {
            val dest = folders.export(myApps, slug)
            JsonPrimitive("Exported to Documents/barebone-export/${dest.name}")
        }
    }

    private suspend fun appsDeleteProject(p: JsonObject): JsonElement {
        val slug = p.reqStr("slug")
        io {
            val row = rows().find { it.workspaceSlug == slug }
            runCatching { AgentSession.closeWorkspace(slug, deleteSessions = true) }
            myApps.deleteProject(slug)
            if (row != null) repo.uninstall(row.id)
        }
        return JsonNull
    }

    private suspend fun appsResetGrants(p: JsonObject): JsonElement {
        val id = p.reqStr("id")
        if (!BuildConfig.DEBUG) throw Failure("unavailable", "Only in debug builds")
        io { row(id); repo.resetGrants(id) }
        return JsonNull
    }

    // ---- activity ----

    private suspend fun logList(p: JsonObject): JsonElement {
        val id = p.optStr("id")
        val limit = (p.optNum("limit")?.toInt() ?: 200).coerceIn(1, 200)
        return io {
            val names = rows().associate { it.id to it.name }
            val recent = repo.observeLog().first()
            val start = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            val summary = recent.filter { it.timestamp >= start && it.outcome == "ok" && it.webAppId != null }
                .groupBy { it.webAppId!! }
            val entries = if (id != null) repo.logFor(id, limit) else recent.take(limit)
            buildJsonObject {
                putJsonArray("summary") {
                    summary.entries.sortedByDescending { it.value.size }.forEach { (appId, list) ->
                        add(buildJsonObject { put("appId", appId); put("appName", names[appId] ?: appId); put("count", list.size) })
                    }
                }
                putJsonArray("entries") {
                    entries.forEach { r ->
                        add(buildJsonObject {
                            put("at", r.timestamp)
                            put("appId", r.webAppId)
                            put("appName", r.webAppId?.let { names[it] ?: it } ?: "")
                            put("capability", r.capability)
                            put("method", r.method)
                            put("result", r.outcome)
                            put("detail", logDetail(r))
                        })
                    }
                }
                put(
                    "gmsNote",
                    if (OsPermissionHelper.isGmsPresent(context())) {
                        context().getString(R.string.gms_honesty)
                    } else {
                        "Google Play Services was not found. OEM and baseband telemetry can still exist outside this app."
                    },
                )
            }
        }
    }

    // ---- open ----

    private suspend fun startExternal(intent: Intent): JsonElement {
        onMain { context().startActivity(intent) }
        return JsonNull
    }

    private suspend fun openDefaultApps(): JsonElement {
        onMain {
            try {
                context().startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            } catch (_: android.content.ActivityNotFoundException) {
                context().startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
        return JsonNull
    }

    private suspend fun openUrl(p: JsonObject): JsonElement {
        val url = p.reqStr("url")
        val uri = Uri.parse(url)
        if (uri.scheme != "https" || uri.host.isNullOrEmpty()) throw Failure("bad_params", "only https links open")
        onMain { context().startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)) }
        return JsonNull
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }
    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    companion object {
        private val HEX = Regex("#([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})")
        private val json = Json { ignoreUnknownKeys = true }

        /** A page message, or null when it is not `{id, method, params}`. */
        class Request(val id: Int, val method: String, val params: JsonObject)

        fun parseRequest(raw: String?): Request? {
            val obj = runCatching { json.parseToJsonElement(raw.orEmpty()) as? JsonObject }.getOrNull() ?: return null
            val id = (obj["id"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.toInt() ?: return null
            val method = (obj["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val params = when (val p = obj["params"]) {
                null, JsonNull -> JsonObject(emptyMap())
                is JsonObject -> p
                else -> return null
            }
            return Request(id, method, params)
        }

        fun reply(id: Int, outcome: Outcome): String = when (outcome) {
            is Outcome.Ok -> buildJsonObject { put("id", id); put("ok", true); put("result", outcome.result) }
            is Outcome.Err -> buildJsonObject {
                put("id", id); put("ok", false)
                putJsonObject("error") { put("code", outcome.code); put("message", outcome.message) }
            }
        }.toString()

        fun event(topic: String): String =
            buildJsonObject { put("event", "changed"); put("topic", topic) }.toString()

        private fun logDetail(row: UsageLogEntity): String = when {
            row.outcome != "ok" -> "${row.capability} was ${row.outcome.replace('_', ' ')}"
            row.method.isNullOrBlank() -> "used ${row.capability}"
            else -> "${row.method} (${row.capability})"
        }

        /** One background run for the page: "<trigger> · finished · 1.2 s" (the page shows the time itself). */
        private fun backgroundRunResult(row: UsageLogEntity): String {
            val meta = runCatching { Json.parseToJsonElement(row.metadata.orEmpty()) as? JsonObject }.getOrNull()
            val trigger = (meta?.get("trigger") as? JsonPrimitive)?.content ?: "?"
            val ms = (meta?.get("ms") as? JsonPrimitive)?.content?.toLongOrNull()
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
            return "$trigger · $result$duration"
        }

        // ---- param helpers: each throws bad_params, before the handler changes anything ----

        private fun JsonObject.prim(name: String): JsonPrimitive? {
            val el = this[name] ?: return null
            if (el is JsonNull) return null
            return el as? JsonPrimitive ?: throw Failure("bad_params", "$name has the wrong type")
        }

        internal fun JsonObject.optStr(name: String): String? {
            val p = prim(name) ?: return null
            if (!p.isString) throw Failure("bad_params", "$name must be a string")
            return p.content
        }

        internal fun JsonObject.reqStr(name: String, allowEmpty: Boolean = false): String {
            val s = optStr(name) ?: throw Failure("bad_params", "$name is required")
            if (s.isEmpty() && !allowEmpty) throw Failure("bad_params", "$name is empty")
            return s
        }

        internal fun JsonObject.optBool(name: String): Boolean? {
            val p = prim(name) ?: return null
            return (if (p.isString) null else p.booleanOrNull) ?: throw Failure("bad_params", "$name must be true or false")
        }

        internal fun JsonObject.reqBool(name: String): Boolean = optBool(name) ?: throw Failure("bad_params", "$name is required")

        internal fun JsonObject.optNum(name: String): Double? {
            val p = prim(name) ?: return null
            val d = (if (p.isString) null else p.doubleOrNull) ?: throw Failure("bad_params", "$name must be a number")
            if (d.isNaN() || d.isInfinite()) throw Failure("bad_params", "$name must be a number")
            return d
        }
    }
}
