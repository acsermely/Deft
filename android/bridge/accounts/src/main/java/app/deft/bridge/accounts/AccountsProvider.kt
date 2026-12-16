package app.deft.bridge.accounts

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.AccountsCatalog

/** The `accounts` bridge module group. */
class AccountsProvider : BridgeModuleProvider {
    override val group = "accounts"

    override val catalog = AccountsCatalog.catalog
}
