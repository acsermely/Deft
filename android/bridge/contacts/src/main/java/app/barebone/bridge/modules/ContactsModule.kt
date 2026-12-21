package app.barebone.bridge.modules

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import app.barebone.bridge.BridgeErrors
import app.barebone.bridge.BridgeModule
import app.barebone.bridge.BridgeOutcome
import app.barebone.bridge.BridgeRequest
import app.barebone.bridge.jsonArg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

class ContactsModule(private val context: Context) : BridgeModule {
    override suspend fun invoke(request: BridgeRequest): BridgeOutcome {
        return when (request.method) {
            "contacts.list", "contacts.search" -> list(request)
            "contacts.get" -> get(request)
            "contacts.create" -> create(request)
            "contacts.update" -> update(request)
            "contacts.delete" -> delete(request)
            else -> BridgeOutcome.Err(BridgeErrors.UNSUPPORTED, request.method)
        }
    }

    private fun list(request: BridgeRequest): BridgeOutcome {
        val query = jsonArg(request.args, "query").orEmpty()
        val limit = request.args["limit"]?.jsonPrimitive?.intOrNull ?: 100
        val contacts = loadContacts(query, limit)
        val arr = buildJsonArray {
            for ((id, row) in contacts) {
                add(row.toJson(id))
            }
        }
        return BridgeOutcome.Ok(arr)
    }

    private fun get(request: BridgeRequest): BridgeOutcome {
        val id = jsonArg(request.args, "id") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "id required")
        val row = loadContacts("", 1, contactId = id)[id]
            ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not found")
        return BridgeOutcome.Ok(row.toJson(id))
    }

    private fun create(request: BridgeRequest): BridgeOutcome {
        val name = jsonArg(request.args, "name") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "name required")
        val phone = jsonArg(request.args, "phone")
        val email = jsonArg(request.args, "email")
        val org = jsonArg(request.args, "org")
        val ops = ArrayList<ContentProviderOperation>()
        ops += ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
            .build()
        ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
            .build()
        if (!phone.isNullOrBlank()) ops += phoneOp(phone)
        if (!email.isNullOrBlank()) ops += emailOp(email)
        if (!org.isNullOrBlank()) ops += orgOp(org)
        val results = context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        val uri = results.firstOrNull()?.uri
        return BridgeOutcome.Ok(buildJsonObject { put("rawContactUri", JsonPrimitive(uri?.toString() ?: "")) })
    }

    private fun update(request: BridgeRequest): BridgeOutcome {
        val id = jsonArg(request.args, "id") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "id required")
        val name = jsonArg(request.args, "name")
        val phone = jsonArg(request.args, "phone")
        val email = jsonArg(request.args, "email")
        val org = jsonArg(request.args, "org")
        val rawId = rawContactId(id) ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "not found")
        if (!name.isNullOrBlank()) replaceFirst(rawId, id, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, name, null)
        if (phone != null) replaceFirst(rawId, id, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, phone, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        if (email != null) replaceFirst(rawId, id, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, email, ContactsContract.CommonDataKinds.Email.TYPE_OTHER)
        if (org != null) replaceFirst(rawId, id, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE, org, null)
        return BridgeOutcome.Ok()
    }

    private fun delete(request: BridgeRequest): BridgeOutcome {
        val id = jsonArg(request.args, "id") ?: return BridgeOutcome.Err(BridgeErrors.INVALID_ARGS, "id required")
        val uri = ContactsContract.RawContacts.CONTENT_URI.buildUpon()
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "false")
            .build()
        context.contentResolver.delete(uri, "${ContactsContract.RawContacts.CONTACT_ID}=?", arrayOf(id))
        return BridgeOutcome.Ok()
    }

    /**
     * Changes the first [mime] row of the contact, the one `phones[0]` / `emails[0]` / `org` shows, and leaves the others:
     * an app that edits one number must not delete the rest. A blank [value] removes that row; without a row one is added.
     */
    private fun replaceFirst(rawId: Long, contactId: String, mime: String, value: String, type: Int?) {
        val resolver = context.contentResolver
        val first = resolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=? AND ${ContactsContract.Data.DATA1} != ''",
            arrayOf(contactId, mime),
            DATA_ORDER,
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
        val row = first?.let { ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, it) }
        val values = android.content.ContentValues().apply { put(ContactsContract.Data.DATA1, value) }
        when {
            row != null && value.isBlank() -> resolver.delete(row, null, null)
            row != null -> resolver.update(row, values, null, null)
            value.isNotBlank() -> {
                values.put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                values.put(ContactsContract.Data.MIMETYPE, mime)
                if (type != null) values.put(ContactsContract.Data.DATA2, type)
                resolver.insert(ContactsContract.Data.CONTENT_URI, values)
            }
        }
    }

    private fun rawContactId(contactId: String): Long? {
        context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID}=?",
            arrayOf(contactId),
            null,
        )?.use { c ->
            if (c.moveToNext()) return c.getLong(0)
        }
        return null
    }

    private fun phoneOp(number: String): ContentProviderOperation =
        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
            .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            .build()

    private fun emailOp(address: String): ContentProviderOperation =
        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, address)
            .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_OTHER)
            .build()

    private fun orgOp(company: String): ContentProviderOperation =
        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, company)
            .build()

    private fun loadContacts(query: String, limit: Int, contactId: String? = null): LinkedHashMap<String, ContactRow> {
        val map = linkedMapOf<String, ContactRow>()
        val nameSelection = when {
            contactId != null -> "${ContactsContract.Contacts._ID}=?"
            query.isBlank() -> null
            else -> "${ContactsContract.Contacts.DISPLAY_NAME} LIKE ?"
        }
        val nameArgs = when {
            contactId != null -> arrayOf(contactId)
            query.isBlank() -> null
            else -> arrayOf("%$query%")
        }
        context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME),
            nameSelection,
            nameArgs,
            "${ContactsContract.Contacts.DISPLAY_NAME} ASC",
        )?.use { c ->
            while (c.moveToNext() && map.size < limit) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: ""
                map[id] = ContactRow(name)
            }
        }
        if (map.isEmpty()) return map
        // SQLite takes at most 999 values in one IN list on older phones.
        for (ids in map.keys.toList().chunked(500)) {
            val placeholders = ids.joinToString(",") { "?" }
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.CONTACT_ID,
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.Data.DATA1,
                ),
                "${ContactsContract.Data.CONTACT_ID} IN ($placeholders)",
                ids.toTypedArray(),
                DATA_ORDER,
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val row = map[id] ?: continue
                    val mime = c.getString(1) ?: continue
                    val data1 = c.getString(2) ?: ""
                    when (mime) {
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotBlank()) row.phones += data1
                        }
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotBlank()) row.emails += data1
                        }
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                            if (data1.isNotBlank() && row.org.isEmpty()) row.org = data1
                        }
                        ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE -> row.hasPhoto = true
                    }
                }
            }
        }
        for ((id, row) in map) {
            if (row.hasPhoto) {
                row.photoUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id.toLong())
                    .toString() + "/display_photo"
            }
        }
        return map
    }

    private data class ContactRow(
        var name: String,
        val phones: MutableList<String> = mutableListOf(),
        val emails: MutableList<String> = mutableListOf(),
        var org: String = "",
        var hasPhoto: Boolean = false,
        var photoUri: String? = null,
    ) {
        fun toJson(id: String): JsonObject = buildJsonObject {
            put("id", JsonPrimitive(id))
            put("name", JsonPrimitive(name))
            put("phones", JsonArray(phones.map { JsonPrimitive(it) }))
            put("emails", JsonArray(emails.map { JsonPrimitive(it) }))
            put("org", JsonPrimitive(org))
            if (photoUri != null) put("photoUri", JsonPrimitive(photoUri))
        }
    }

    companion object {
        /** The order rows are listed in, so an update changes the row the app was shown first. */
        private const val DATA_ORDER = "${ContactsContract.Data._ID} ASC"

        fun observe(context: Context, scope: CoroutineScope, onChange: suspend () -> Unit) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            scope.launch {
                val handler = Handler(Looper.getMainLooper())
                val observer = object : ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean) {
                        handler.removeCallbacksAndMessages(null)
                        handler.postDelayed({
                            scope.launch { onChange() }
                        }, 400L)
                    }
                }
                try {
                    context.contentResolver.registerContentObserver(
                        ContactsContract.Contacts.CONTENT_URI,
                        true,
                        observer,
                    )
                } catch (_: SecurityException) {
                    return@launch
                }
                try {
                    awaitCancellation()
                } finally {
                    handler.removeCallbacksAndMessages(null)
                    context.contentResolver.unregisterContentObserver(observer)
                }
            }
        }
    }
}
