package app.barebone.bridge

import app.barebone.catalog.Capability
import app.barebone.catalog.CapabilityKind
import app.barebone.catalog.GrantLevel
import app.barebone.catalog.isUserDenial
import app.barebone.data.AppRepository
import app.barebone.data.GrantEntity
import app.barebone.data.InstalledWebApp

/**
 * The capability ids a page's bridge allow-list holds (host, agent preview, background run,
 * live wallpaper). Review: only capabilities the manifest still declares; a grant row
 * left from an older manifest adds nothing. [BridgeService.invoke] checks the same on every call.
 */
object GrantedPrefixes {
    fun of(declared: List<Capability>, rows: List<GrantEntity>): Set<String> {
        val byId = rows.associate { it.capability to it.level }
        val declaredIds = declared.map { it.id }.toSet()
        val ids = mutableSetOf<String>()
        for (cap in declared) {
            if (cap.kind != CapabilityKind.BRIDGE) continue
            val level = byId[cap.id]
            if (level == null || level != GrantLevel.DENIED.name) ids += cap.id
        }
        for (row in rows) {
            if (row.level != GrantLevel.DENIED.name && row.capability in declaredIds) ids += row.capability
        }
        return ids
    }

    /** Reads the app's current row, so a stale [app] cannot list a capability the manifest dropped. */
    suspend fun forApp(repository: AppRepository, app: InstalledWebApp): Set<String> {
        val declared = repository.getApp(app.id)?.requiredCapabilities ?: return emptySet()
        return of(declared, repository.grantsForApp(app.id))
    }

    /**
     * What one foreground page's bridge may do, read fresh. [granted] is what the page sees (its caps and shims):
     * exactly [of]. [askable] is what a call may reach BridgeService with: a bridge capability that is granted, never
     * decided, or DENIED without a user denial, so BridgeService grants it or asks at the point of use. [declared] is
     * the bridge capabilities the manifest still declares; it only tells a refusal's reason apart. [held] is the declared
     * ones with a granted row: [granted] also lists a declared capability that was never decided (the page may call it
     * and BridgeService asks), but only a held one is reported as `granted` by `capabilities()`.
     *
     * The `other*` sets are the same for declared capabilities that are not bridge ones (camera, microphone, ...: the
     * page uses the browser API and the launcher asks at its prompt). They only feed `capabilities()`, so a website,
     * which declares those for every site, sees them as declared like any other.
     */
    data class Gates(
        val granted: Set<String>,
        val askable: Set<String>,
        val declared: Set<String>,
        val held: Set<String> = granted,
        val otherDeclared: Set<String> = emptySet(),
        val otherHeld: Set<String> = emptySet(),
        val otherAskable: Set<String> = emptySet(),
    )

    fun gatesOf(declared: List<Capability>, rows: List<GrantEntity>): Gates {
        val bridge = declared.filter { it.kind == CapabilityKind.BRIDGE }
        val byId = rows.associateBy { it.capability }
        val askable = bridge.filter { cap ->
            val row = byId[cap.id]
            !isUserDenial(row?.level, row?.deniedByUser == true)
        }.map { it.id }.toSet()
        val declaredIds = bridge.map { it.id }.toSet()
        val held = rows.filter { it.capability in declaredIds && it.level != GrantLevel.DENIED.name }.map { it.capability }.toSet()
        val other = declared.filter { it.kind != CapabilityKind.BRIDGE }
        val otherIds = other.map { it.id }.toSet()
        return Gates(
            granted = of(declared, rows),
            askable = askable,
            declared = declaredIds,
            held = held,
            otherDeclared = otherIds,
            otherHeld = rows.filter { it.capability in otherIds && it.level != GrantLevel.DENIED.name }.map { it.capability }.toSet(),
            otherAskable = other.filter { cap ->
                val row = byId[cap.id]
                !isUserDenial(row?.level, row?.deniedByUser == true)
            }.map { it.id }.toSet(),
        )
    }

    suspend fun gatesForApp(repository: AppRepository, app: InstalledWebApp): Gates {
        val declared = repository.getApp(app.id)?.requiredCapabilities ?: return Gates(emptySet(), emptySet(), emptySet())
        return gatesOf(declared, repository.grantsForApp(app.id))
    }
}
