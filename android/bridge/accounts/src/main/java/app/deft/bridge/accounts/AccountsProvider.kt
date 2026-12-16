package app.deft.bridge.accounts

import android.content.Context
import app.deft.account.DeftAccounts
import app.deft.bridge.AccountsSpec
import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.HostRuntime
import app.deft.bridge.gen.AccountsCatalog
import app.deft.bridge.modules.AccountsModule
import app.deft.catalog.Capability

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
        DeftAccounts.forgetOwner(context, DeftAccounts.owner(app))
    }
}
