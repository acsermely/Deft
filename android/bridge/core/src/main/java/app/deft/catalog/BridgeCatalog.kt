package app.deft.catalog

import app.deft.bridge.BridgeModules

object BridgeCatalog {
    data class CapInfo(
        val id: String,
        val kind: String,
        val risk: String,
        val methods: List<String>,
        val events: List<String>,
        val summary: String,
        val confirmEach: Boolean = false,
    )

    data class CatalogFile(
        val minWebView: Int = 124,
        val capabilities: Map<String, CapInfo> = emptyMap(),
    )

    const val MIN_WEBVIEW_MAJOR = 124
    const val ASSET_PATH = "agent/bridge-catalog.json"

    /**
     * Which capability owns each method: the merge of the module catalogs of the build ([BridgeModuleProvider.catalog]),
     * so a module that is not in the build owns no method. `net.fetch` is listed under `net.user` for the docs but
     * has no grant of its own (BridgeService.invokeFetch checks the origin policy), so it maps to no capability.
     */
    private val methodToCap: Map<String, Capability> by lazy {
        buildMap {
            for (p in BridgeModules.providers) for ((id, cap) in p.catalog.capabilities) {
                val capability = Capability.fromId(id) ?: continue
                for (m in cap.methods) if (m != NET_FETCH) put(m, capability)
            }
        }
    }

    private const val NET_FETCH = "net.fetch"

    /**
     * Review: which capability an event needs, from the same module catalogs. A queued event is purged when the app
     * loses the capability and is dropped on delivery unless the capability is still granted and declared.
     */
    private val eventToCaps: Map<String, Set<Capability>> by lazy {
        buildMap<String, MutableSet<Capability>> {
            for (p in BridgeModules.providers) for ((id, cap) in p.catalog.capabilities) {
                val capability = Capability.fromId(id) ?: continue
                for (e in cap.events) getOrPut(e) { mutableSetOf() }.add(capability)
            }
        }
    }

    /**
     * Events an app may get without any capability. `share.viewReceived` is listed under
     * `share.receive` and `android.role.browser`, but a `mailto:` / `web+deft:` link the app declares in
     * `handles` reaches it with neither.
     */
    val UNGATED_EVENTS: Set<String> = setOf("share.viewReceived")

    fun capabilityFor(method: String): Capability? = methodToCap[method]

    /** The capabilities that let an app receive [event]; empty for an event the catalog does not list. */
    fun capabilitiesForEvent(event: String): Set<Capability> = eventToCaps[event].orEmpty()

    fun allEvents(): Set<String> = eventToCaps.keys

    /** Whether a queued [event] may still reach an app whose granted-and-declared capabilities are [allowed]. */
    fun eventAllowed(event: String, allowed: Set<Capability>): Boolean =
        event in UNGATED_EVENTS || capabilitiesForEvent(event).any { it in allowed }

    fun methodsFor(cap: Capability): List<String> =
        methodToCap.filter { it.value == cap }.keys.sorted()

    fun allMethods(): Set<String> = methodToCap.keys

    /** The platform this build runs on, as named in the catalog's `platforms` entries. */
    const val PLATFORM = "android"

    /**
     * What this build offers, for `deftBridge.supports()` / `capabilities()`: every bridge capability, method and
     * event in the module catalogs of the build. Each listed entry is marked available on [PLATFORM] (the generator
     * refuses one that is not), so the build's own list is the answer. `net.fetch` is kept here although it has no
     * grant of its own.
     */
    val buildCapabilities: List<String> by lazy {
        BridgeModules.providers.flatMap { it.catalog.capabilities.keys }.filter { Capability.fromId(it) != null }.distinct().sorted()
    }

    val buildMethods: List<String> by lazy { (methodToCap.keys + NET_FETCH).sorted() }

    val buildEvents: List<String> by lazy { eventToCaps.keys.sorted() }
}
