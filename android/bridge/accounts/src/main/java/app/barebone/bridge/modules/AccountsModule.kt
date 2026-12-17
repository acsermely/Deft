package app.barebone.bridge.modules

import app.barebone.bridge.HostRuntime
import android.content.Context
import app.barebone.account.BareboneAccounts
import app.barebone.bridge.AccountsSpec
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.HostSurfaces
import app.barebone.data.InstalledWebApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// DEVICE-UNCHECKED (accounts and sync): built and unit-tested, but the developer
// has not checked it on a real device yet. Check: an app registers its own account and a sync job runs.
// Remove this note once checked.
/**
 * `android.accounts.*`.
 *
 * - `android.accounts.own` (medium): the app's own accounts under the launcher's account type, shown in
 *   system Settings as "<name> · <App name>", with a sync adapter that wakes the app's background
 *   runner (trigger `sync`). An app only ever sees and changes its own accounts.
 * - `android.accounts.read` (special): `listAll`, the other accounts on the phone that Android lets the
 *   launcher see. Foreground only.
 */
class AccountsModule(private val context: Context) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome = withContext(Dispatchers.IO) {
        if (request.method == "android.accounts.listAll") return@withContext listAll(request)
        val app = HostRuntime.repository.getApp(request.webAppId)
            ?: return@withContext BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, "Unknown app")
        when (request.method) {
            "android.accounts.add" -> add(request, app)
            "android.accounts.list" -> BridgeOutcome.Ok(
                buildJsonArray {
                    for ((name, period) in BareboneAccounts.list(context, app)) {
                        add(buildJsonObject { put("name", name); put("periodicSeconds", period) })
                    }
                },
            )
            "android.accounts.remove" -> withName(request) { name ->
                if (BareboneAccounts.remove(context, app, name)) BridgeOutcome.Ok() else noSuch()
            }
            "android.accounts.requestSync" -> withName(request) { name ->
                if (BareboneAccounts.requestSync(context, app, name)) BridgeOutcome.Ok() else noSuch()
            }
            "android.accounts.setPeriodicSync" -> withName(request) { name ->
                when (val s = AccountsSpec.parsePeriodicSeconds(request.args)) {
                    is AccountsSpec.Parsed.Bad -> BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, s.message)
                    is AccountsSpec.Parsed.Ok ->
                        if (BareboneAccounts.setPeriodicSync(context, app, name, s.value)) BridgeOutcome.Ok() else noSuch()
                }
            }
            else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        }
    }

    private fun noSuch() = BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "no such account")

    private inline fun withName(request: BridgeRequest, block: (String) -> BridgeOutcome): BridgeOutcome =
        when (val n = AccountsSpec.parseName(request.args)) {
            is AccountsSpec.Parsed.Bad -> BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, n.message)
            is AccountsSpec.Parsed.Ok -> block(n.value)
        }

    private fun add(request: BridgeRequest, app: InstalledWebApp): BridgeOutcome = withName(request) { name ->
        when (BareboneAccounts.add(context, app, name)) {
            BareboneAccounts.AddResult.Added, BareboneAccounts.AddResult.Exists -> BridgeOutcome.Ok(
                buildJsonObject {
                    put("name", name)
                    put("shownAs", AccountsSpec.displayName(name, app.name))
                },
            )
            BareboneAccounts.AddResult.TooMany ->
                BridgeOutcome.Err(BridgeErrors.IN_USE, "at most ${AccountsSpec.MAX_PER_APP} accounts; remove one first")
            BareboneAccounts.AddResult.Taken ->
                BridgeOutcome.Err(BridgeErrors.IN_USE, "Another app already has an account with this name")
            BareboneAccounts.AddResult.Failed ->
                BridgeOutcome.Err(BridgeErrors.FAILED, "Android did not add the account")
        }
    }

    private fun listAll(request: BridgeRequest): BridgeOutcome {
        HostSurfaces.forRequest(request)
            ?: return BridgeOutcome.Err(BridgeErrors.UNAVAILABLE, BridgeErrors.NOT_ON_SCREEN)
        val rows = BareboneAccounts.listAll(context)
        return BridgeOutcome.Ok(
            buildJsonArray {
                for ((name, type) in rows) add(buildJsonObject { put("name", name); put("type", type) })
            },
            metadata = """{"count":${rows.size}}""",
        )
    }
}
