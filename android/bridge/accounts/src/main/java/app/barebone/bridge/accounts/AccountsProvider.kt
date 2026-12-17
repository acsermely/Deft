package app.barebone.bridge.accounts

import android.content.Context
import app.barebone.account.BareboneAccounts
import app.barebone.bridge.AccountsSpec
import app.barebone.bridge.ArgSchema
import app.barebone.bridge.BridgeHost
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.HostRuntime
import app.barebone.bridge.gen.AccountsCatalog
import app.barebone.bridge.modules.AccountsModule
import app.barebone.catalog.Capability

/** The `accounts` bridge module group. */
class AccountsProvider : BridgeModuleProvider {
    override val group = "accounts"

    override val catalog = AccountsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "android.accounts" to AccountsModule(host),
    )

    override val argSchemas = mapOf(
        "android.accounts.add" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "android.accounts.list" to ArgSchema(),
        "android.accounts.remove" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "android.accounts.requestSync" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "android.accounts.setPeriodicSync" to ArgSchema(
            stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2, "seconds" to 16),
        ),
        "android.accounts.listAll" to ArgSchema(),
    )

    // --- hand-written ---
    /** Without `android.accounts.own` (a revoke or an uninstall) the app's accounts go, with their syncs. */
    override suspend fun grantsChanged(context: Context, webAppId: String, granted: Set<Capability>) {
        if (Capability.ACCOUNTS_OWN in granted) return
        val app = HostRuntime.repository.getApp(webAppId) ?: return
        BareboneAccounts.forgetOwner(context, BareboneAccounts.owner(app))
    }
}
