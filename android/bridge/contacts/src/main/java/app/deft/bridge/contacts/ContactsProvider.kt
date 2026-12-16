package app.deft.bridge.contacts

import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.ContactsCatalog

/** The `contacts` bridge module group. */
class ContactsProvider : BridgeModuleProvider {
    override val group = "contacts"

    override val catalog = ContactsCatalog.catalog
}
