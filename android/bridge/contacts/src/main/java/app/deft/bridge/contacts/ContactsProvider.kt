package app.deft.bridge.contacts

import app.deft.bridge.ArgSchema
import app.deft.bridge.BridgeHost
import app.deft.bridge.BridgeModuleProvider
import app.deft.bridge.gen.ContactsCatalog
import app.deft.bridge.modules.ContactsModule

/** The `contacts` bridge module group. */
class ContactsProvider : BridgeModuleProvider {
    override val group = "contacts"

    override val catalog = ContactsCatalog.catalog

    override fun modules(host: BridgeHost) = listOf(
        "contacts" to ContactsModule(host),
    )

    override val argSchemas = mapOf(
        "contacts.list" to ArgSchema(stringMax = mapOf("query" to 256)),
        "contacts.search" to ArgSchema(stringMax = mapOf("query" to 256)),
        "contacts.get" to ArgSchema(stringMax = mapOf("id" to 256)),
        "contacts.create" to ArgSchema(
            stringMax = mapOf("name" to 256, "phone" to 32, "email" to 256, "org" to 256),
        ),
        "contacts.update" to ArgSchema(
            stringMax = mapOf("id" to 256, "name" to 256, "phone" to 32, "email" to 256, "org" to 256),
        ),
        "contacts.delete" to ArgSchema(stringMax = mapOf("id" to 256)),
    )
}
