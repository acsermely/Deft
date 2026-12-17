package app.barebone.bridge.contacts

import app.barebone.bridge.ArgSchema
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import app.barebone.bridge.BridgeHost
import app.barebone.catalog.Capability
import app.barebone.catalog.isGranted
import app.barebone.bridge.BridgeModuleProvider
import app.barebone.bridge.gen.ContactsCatalog
import app.barebone.bridge.modules.ContactsModule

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

    // --- hand-written ---
    // The service the observer runs in (its scope ends with it); a new service instance observes again.
    @Volatile
    private var observing: BridgeHost? = null

    /** `contacts.changed` to every app that holds `contacts.read`, while the bridge service runs. */
    override fun onServiceStart(host: BridgeHost) {
        if (observing === host) return
        observing = host
        ContactsModule.observe(host, host.hostScope) {
            for (app in host.repository.allApps()) {
                if (host.repository.grantLevel(app.id, Capability.CONTACTS_READ).isGranted()) {
                    host.emit(app.id, "contacts.changed", "{}")
                }
            }
        }
        // observe() no-ops without READ_CONTACTS; a later start retries.
        if (ContextCompat.checkSelfPermission(host, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            observing = null
        }
    }
}
