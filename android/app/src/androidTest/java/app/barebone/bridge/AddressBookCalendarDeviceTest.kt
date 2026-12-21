package app.barebone.bridge

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.barebone.bridge.modules.CalendarModule
import app.barebone.bridge.modules.ContactsModule
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The contacts and calendar modules on Android's own providers. Adds a contact and a local calendar, and removes them. */
@RunWith(AndroidJUnit4::class)
class AddressBookCalendarDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val contacts = ContactsModule(context)
    private val calendar = CalendarModule(context)
    private var contactId = ""
    private var calendarId = 0L

    private fun call(module: BridgeModule, method: String, vararg args: Pair<String, Any>): BridgeOutcome = runBlocking {
        module.invoke(
            BridgeRequest("device-test", "https://device.test", method, buildJsonObject {
                args.forEach { (k, v) ->
                    put(k, when (v) { is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) })
                }
            }),
        )
    }

    private fun value(out: BridgeOutcome) = (out as? BridgeOutcome.Ok ?: error("$out")).value!!

    @Before
    fun setUp() {
        val auto = InstrumentationRegistry.getInstrumentation().uiAutomation
        listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS, Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            .forEach { auto.grantRuntimePermission(context.packageName, it) }
        value(call(contacts, "contacts.create", "name" to "Zz Device Test", "phone" to "+3630111", "email" to "a@example.com"))
        contactId = value(call(contacts, "contacts.list", "query" to "Zz Device Test")).jsonArray.first().jsonObject["id"]!!.jsonPrimitive.content
        val raw = context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI, arrayOf("_id"), "contact_id=?", arrayOf(contactId), null,
        )!!.use { it.moveToFirst(); it.getLong(0) }
        context.contentResolver.insert(ContactsContract.Data.CONTENT_URI, ContentValues().apply {
            put("raw_contact_id", raw)
            put("mimetype", ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
            put("data1", "+3630222")
            put("data2", ContactsContract.CommonDataKinds.Phone.TYPE_HOME)
        })
        calendarId = ContentUris.parseId(context.contentResolver.insert(calendars(), ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, ACCOUNT)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, ACCOUNT)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, ACCOUNT)
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, ACCOUNT)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
            put(CalendarContract.Calendars.VISIBLE, 1)
        })!!)
    }

    @After
    fun tearDown() {
        if (contactId.isNotEmpty()) call(contacts, "contacts.delete", "id" to contactId)
        if (calendarId != 0L) context.contentResolver.delete(ContentUris.withAppendedId(calendars(), calendarId), null, null)
    }

    private fun contact(): JsonObject = value(call(contacts, "contacts.get", "id" to contactId)).jsonObject
    private fun phones() = contact()["phones"]!!.jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun editingOneNumberKeepsTheOthers() {
        assertEquals(listOf("+3630111", "+3630222"), phones())
        value0(call(contacts, "contacts.update", "id" to contactId, "phone" to "+3630999"))
        assertEquals(listOf("+3630999", "+3630222"), phones())
        value0(call(contacts, "contacts.update", "id" to contactId, "phone" to ""))
        assertEquals(listOf("+3630222"), phones())
        value0(call(contacts, "contacts.update", "id" to contactId, "org" to "Example Ltd"))
        assertEquals("Example Ltd", contact()["org"]!!.jsonPrimitive.content)
    }

    @Test
    fun renamingChangesOnlyTheName() {
        value0(call(contacts, "contacts.update", "id" to contactId, "name" to "Zz Renamed Person"))
        assertEquals("Zz Renamed Person", contact()["name"]!!.jsonPrimitive.content)
        assertEquals(2, phones().size)
        val gone = call(contacts, "contacts.update", "id" to "999999999", "name" to "Nobody")
        assertEquals(BridgeErrors.INVALID_ARGS, (gone as BridgeOutcome.Err).code)
    }

    @Test
    fun allDayEventsKeepTheirDates() {
        value(call(calendar, "calendar.create", "calendarId" to calendarId, "title" to "Holiday", "dtStart" to DAY0, "dtEnd" to DAY0 + 2 * DAY, "allDay" to true))
        val e = events().single()
        assertTrue(e["allDay"]!!.jsonPrimitive.boolean)
        assertFalse(e["recurring"]!!.jsonPrimitive.boolean)
        assertEquals(DAY0, e["dtStart"]!!.jsonPrimitive.long)
        assertEquals(DAY0 + 2 * DAY, e["dtEnd"]!!.jsonPrimitive.long)
        val mine = value(call(calendar, "calendar.listCalendars")).jsonArray.first { it.jsonObject["id"]!!.jsonPrimitive.long == calendarId }
        assertTrue(mine.jsonObject["writable"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun aRepeatingEventKeepsItsTimes() {
        context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, "Standup")
            put(CalendarContract.Events.DTSTART, DAY0 + 9 * HOUR)
            put(CalendarContract.Events.DURATION, "PT30M")
            put(CalendarContract.Events.RRULE, "FREQ=DAILY;COUNT=4")
            put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
        })
        val before = events()
        assertEquals(4, before.size)
        assertTrue(before.all { it["recurring"]!!.jsonPrimitive.boolean })
        val id = before[2]["eventId"]!!.jsonPrimitive.long
        val moved = call(calendar, "calendar.update", "eventId" to id, "dtStart" to DAY0 + 40 * HOUR, "dtEnd" to DAY0 + 41 * HOUR)
        assertEquals(BridgeErrors.INVALID_ARGS, (moved as BridgeOutcome.Err).code)
        value(call(calendar, "calendar.update", "eventId" to id, "title" to "Daily"))
        assertEquals(before.map { it["dtStart"] }, events().map { it["dtStart"] })
        assertTrue(events().all { it["title"]!!.jsonPrimitive.content == "Daily" })
    }

    private fun value0(out: BridgeOutcome) = assertTrue("$out", out is BridgeOutcome.Ok)

    private fun events() = value(
        call(calendar, "calendar.listEvents", "start" to DAY0 - DAY, "end" to DAY0 + 9 * DAY, "calendarId" to calendarId),
    ).jsonArray.map { it.jsonObject }

    private fun calendars() = CalendarContract.Calendars.CONTENT_URI.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, ACCOUNT)
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
        .build()

    private companion object {
        const val ACCOUNT = "barebone-device-test"
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR

        /** 1 March 2027, 00:00 UTC. */
        const val DAY0 = 1_803_859_200_000L
    }
}
