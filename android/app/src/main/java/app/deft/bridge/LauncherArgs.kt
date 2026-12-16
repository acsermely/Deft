package app.deft.bridge

import app.deft.flavor.FlavorFeatures
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The argument limits and confirm texts that have not moved into a bridge module yet (see LauncherProvider). */
object LauncherArgs {
    private const val SHORT = 256
    private const val BODY = 4_096
    private const val DEFAULT_STRING = 8_192

    val schemas: Map<String, ArgSchema> = FlavorFeatures.argSchemas + mapOf(
        "background.done" to ArgSchema(),
        "contacts.list" to ArgSchema(stringMax = mapOf("query" to SHORT)),
        "contacts.search" to ArgSchema(stringMax = mapOf("query" to SHORT)),
        "contacts.get" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "contacts.create" to ArgSchema(
            stringMax = mapOf("name" to SHORT, "phone" to 32, "email" to SHORT, "org" to SHORT),
        ),
        "contacts.update" to ArgSchema(
            stringMax = mapOf("id" to SHORT, "name" to SHORT, "phone" to 32, "email" to SHORT, "org" to SHORT),
        ),
        "contacts.delete" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "files.pickTree" to ArgSchema(),
        "files.pickMedia" to ArgSchema(stringMax = mapOf("mime" to SHORT)),
        "files.listVolumes" to ArgSchema(),
        "net.fetch" to ArgSchema(stringMax = mapOf("url" to NetFetchSpec.MAX_URL)),
        "files.listDir" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.stat" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.read" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.write" to ArgSchema(
            stringMax = mapOf("path" to DEFAULT_STRING, "content" to 512 * 1024, "base64" to 400_000),
        ),
        "files.copy" to ArgSchema(
            stringMax = mapOf("from" to DEFAULT_STRING, "to" to DEFAULT_STRING),
        ),
        "files.move" to ArgSchema(
            stringMax = mapOf("from" to DEFAULT_STRING, "to" to DEFAULT_STRING),
        ),
        "files.rename" to ArgSchema(
            stringMax = mapOf("path" to DEFAULT_STRING, "name" to SHORT),
        ),
        "files.delete" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.share" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "files.openWith" to ArgSchema(stringMax = mapOf("path" to DEFAULT_STRING)),
        "calendar.listCalendars" to ArgSchema(),
        "calendar.listEvents" to ArgSchema(stringMax = mapOf("calendarId" to SHORT)),
        "calendar.create" to ArgSchema(
            stringMax = mapOf("calendarId" to SHORT, "title" to SHORT, "description" to BODY),
        ),
        "calendar.update" to ArgSchema(
            stringMax = mapOf("eventId" to SHORT, "title" to SHORT, "description" to BODY),
        ),
        "calendar.delete" to ArgSchema(stringMax = mapOf("eventId" to SHORT)),
        "alarms.schedule" to ArgSchema(
            stringMax = mapOf("title" to SHORT, "body" to BODY, "url" to DEFAULT_STRING),
        ),
        "alarms.cancel" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "alarms.list" to ArgSchema(),
        "notify.post" to ArgSchema(
            stringMax = mapOf("title" to SHORT, "body" to BODY, "url" to DEFAULT_STRING, "id" to 64, "channel" to 32, "group" to 64, "image" to 1_400_000),
            arrayMax = mapOf("actions" to 3),
        ),
        "notify.update" to ArgSchema(
            stringMax = mapOf("title" to SHORT, "body" to BODY, "url" to DEFAULT_STRING, "id" to 64, "channel" to 32, "group" to 64, "image" to 1_400_000),
            arrayMax = mapOf("actions" to 3),
        ),
        "notify.cancel" to ArgSchema(stringMax = mapOf("id" to 64)),
        "notify.list" to ArgSchema(),
        "notify.createChannel" to ArgSchema(stringMax = mapOf("id" to 32, "name" to 40, "importance" to 16, "description" to 200)),
        "notify.deleteChannel" to ArgSchema(stringMax = mapOf("id" to 32)),
        "notify.listChannels" to ArgSchema(),
        "intents.open" to ArgSchema(stringMax = mapOf("url" to DEFAULT_STRING)),
        "intents.start" to ArgSchema(
            stringMax = mapOf("action" to SHORT, "type" to SHORT, "data" to DEFAULT_STRING),
        ),
        "intents.startForResult" to ArgSchema(
            stringMax = mapOf("action" to SHORT, "type" to SHORT, "data" to DEFAULT_STRING),
        ),
        "intents.readShare" to ArgSchema(stringMax = mapOf("id" to SHORT)),
        "intents.share" to ArgSchema(
            stringMax = mapOf("title" to SHORT, "text" to 64 * 1024, "url" to DEFAULT_STRING),
            arrayMax = mapOf("files" to 10),
        ),
        "files.saveAs" to ArgSchema(
            stringMax = mapOf("name" to SHORT, "mime" to SHORT, "base64" to 7_000_000),
        ),
        "tiles.request" to ArgSchema(stringMax = mapOf("label" to 30)),
        "tiles.update" to ArgSchema(stringMax = mapOf("label" to 30, "subtitle" to 40, "active" to 8, "open" to 8)),
        "tiles.release" to ArgSchema(),
        "widgets.update" to ArgSchema(stringMax = mapOf("id" to 32, "title" to 40, "text" to 120, "value" to 16, "url" to DEFAULT_STRING)),
        "widgets.remove" to ArgSchema(stringMax = mapOf("id" to 32)),
        "widgets.list" to ArgSchema(),
        "keystore.generate" to ArgSchema(
            stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH, "alg" to 16, "requireBiometric" to 8, "validitySeconds" to 8),
        ),
        "keystore.sign" to ArgSchema(stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH, "base64" to 400_000)),
        "keystore.encrypt" to ArgSchema(stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH, "base64" to 400_000)),
        "keystore.decrypt" to ArgSchema(
            stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH, "iv" to 64, "ciphertext" to 400_000),
        ),
        "keystore.list" to ArgSchema(),
        "keystore.delete" to ArgSchema(stringMax = mapOf("alias" to KeystoreAliases.MAX_LENGTH)),
        "nfc.read" to ArgSchema(),
        "nfc.scanStart" to ArgSchema(),
        "nfc.scanStop" to ArgSchema(),
        "nfc.writeNdef" to ArgSchema(stringMax = mapOf("tagId" to SHORT), arrayMax = mapOf("records" to 16)),
        "nfc.hceRegister" to ArgSchema(arrayMax = mapOf("aids" to 16)),
        "nfc.hceUnregister" to ArgSchema(),
        "nfc.hceRespond" to ArgSchema(stringMax = mapOf("requestId" to SHORT, "base64" to 6_000)),
        "nfc.makeReadOnly" to ArgSchema(stringMax = mapOf("tagId" to SHORT)),
        "nfc.transceive" to ArgSchema(stringMax = mapOf("tagId" to SHORT, "tech" to 32, "base64" to 6_000)),
        "usb.list" to ArgSchema(),
        "usb.requestPermission" to ArgSchema(stringMax = mapOf("deviceName" to SHORT)),
        "usb.open" to ArgSchema(stringMax = mapOf("deviceName" to SHORT)),
        "usb.close" to ArgSchema(stringMax = mapOf("deviceName" to SHORT)),
        "usb.claimInterface" to ArgSchema(stringMax = mapOf("deviceName" to SHORT)),
        "usb.releaseInterface" to ArgSchema(stringMax = mapOf("deviceName" to SHORT)),
        "usb.controlTransfer" to ArgSchema(
            stringMax = mapOf("deviceName" to SHORT, "base64" to 90_000),
        ),
        "usb.bulkTransfer" to ArgSchema(stringMax = mapOf("deviceName" to SHORT, "base64" to 90_000)),
        "usb.interruptTransfer" to ArgSchema(stringMax = mapOf("deviceName" to SHORT, "base64" to 90_000)),
        // Base64 of at most 64 KiB (65,536 bytes is 87,384 characters).
        "net.discover" to ArgSchema(stringMax = mapOf("type" to 64)),
        "net.discoverStop" to ArgSchema(),
        "net.resolve" to ArgSchema(stringMax = mapOf("name" to SHORT, "type" to 64)),
        "net.tcpConnect" to ArgSchema(stringMax = mapOf("host" to 253, "port" to 8, "timeoutMs" to 8)),
        "net.tcpSend" to ArgSchema(stringMax = mapOf("socketId" to 32, "base64" to 88_000)),
        "net.udpSend" to ArgSchema(
            stringMax = mapOf("host" to 253, "port" to 8, "base64" to 88_000),
        ),
        "net.udpListen" to ArgSchema(stringMax = mapOf("port" to 8)),
        "net.close" to ArgSchema(stringMax = mapOf("socketId" to 32)),
        "wifi.scan" to ArgSchema(),
        "wifi.info" to ArgSchema(),
        "wifi.openPanel" to ArgSchema(),
        "wifi.suggest" to ArgSchema(stringMax = mapOf("ssid" to 128, "passphrase" to 64)),
        // A sign-in URL is at most 8 KiB; the nonce is 32 hex characters.
        "auth.prepare" to ArgSchema(),
        "auth.start" to ArgSchema(stringMax = mapOf("url" to 8_192, "nonce" to 32)),
        // WebAuthn options JSON, at most 16 KiB (PasskeyPolicy.MAX_REQUEST_BYTES also counts bytes).
        "passkeys.status" to ArgSchema(),
        "passkeys.create" to ArgSchema(stringMax = mapOf("requestJson" to PasskeyPolicy.MAX_REQUEST_BYTES)),
        "passkeys.get" to ArgSchema(stringMax = mapOf("requestJson" to PasskeyPolicy.MAX_REQUEST_BYTES)),
        // Type is one of five short names; title and text show in the notification.
        "fgs.start" to ArgSchema(stringMax = mapOf("type" to 20, "title" to 80, "text" to 200)),
        "fgs.update" to ArgSchema(stringMax = mapOf("title" to 80, "text" to 200)),
        "fgs.stop" to ArgSchema(),
        "push.register" to ArgSchema(),
        "push.unregister" to ArgSchema(),
        "push.status" to ArgSchema(),
        // Numbers are checked in LocationSpec; ids are short names.
        "location.watchBackground" to ArgSchema(stringMax = mapOf("intervalMs" to 24, "minDistanceM" to 24)),
        "location.watchStop" to ArgSchema(stringMax = mapOf("watchId" to 32)),
        "accounts.add" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "accounts.list" to ArgSchema(),
        "accounts.remove" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "accounts.requestSync" to ArgSchema(stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2)),
        "accounts.setPeriodicSync" to ArgSchema(
            stringMax = mapOf("name" to AccountsSpec.NAME_MAX * 2, "seconds" to 16),
        ),
        "accounts.listAll" to ArgSchema(),
        // ArtworkUrl may be a data: image (MediaSessionSpec.ARTWORK_URL_MAX); eight action names.
        "media.setMetadata" to ArgSchema(
            stringMax = mapOf(
                "title" to SHORT, "artist" to SHORT, "album" to SHORT,
                "artworkUrl" to MediaSessionSpec.ARTWORK_URL_MAX, "durationMs" to 16,
            ),
        ),
        "media.setState" to ArgSchema(stringMax = mapOf("state" to 16, "positionMs" to 16, "rate" to 16)),
        "media.setActions" to ArgSchema(arrayMax = mapOf("actions" to 8)),
        "media.release" to ArgSchema(),
        // sms.*, telephony.*, media.query/thumbnail/read, usage, geofences, admin, calls, ime, notifications, a11y.
    )


    val alwaysConfirm: Set<String> = setOf("nfc.makeReadOnly", "keystore.delete", "wifi.suggest") + FlavorFeatures.alwaysConfirm

    fun confirmSummary(method: String, args: JsonObject): String? {
        fun s(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        FlavorFeatures.confirmSummary(method, args)?.let { return it }
        return when (method) {
            "nfc.makeReadOnly" -> "Lock this NFC tag read-only. This cannot be undone."
            "keystore.delete" -> "Delete the key ${s("alias")}. Anything locked with it can no longer be opened. This cannot be undone."
            "wifi.suggest" -> "Suggest the Wi-Fi network ${s("ssid")} for this phone to join" +
                if (args["passphrase"] != null) " (with a password)." else " (open network, no password)."
            else -> null
        }
    }
}
