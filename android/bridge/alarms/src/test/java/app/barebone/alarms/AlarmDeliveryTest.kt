package app.barebone.alarms

import app.barebone.data.AlarmEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull

class AlarmDeliveryTest {
    @Test
    fun firedAlarmBecomesEventAndNotification() {
        val f = AlarmDelivery.plan(AlarmEntity("a1", "clock", 1234L, "Wake", "Up now", "/x"))
        val o = Json.parseToJsonElement(f.payloadJson).jsonObject
        assertEquals("a1", o["id"]!!.jsonPrimitive.content)
        assertEquals("Wake", o["title"]!!.jsonPrimitive.content)
        assertEquals("Up now", o["body"]!!.jsonPrimitive.content)
        assertEquals("/x", o["url"]!!.jsonPrimitive.content)
        assertEquals("1234", o["triggerAt"]!!.jsonPrimitive.content)
        assertEquals("Wake", f.title)
        assertEquals("Up now", f.body)
        assertEquals("/x", f.url)
    }

    @Test
    fun alarmWithoutUrlOmitsIt() {
        val f = AlarmDelivery.plan(AlarmEntity("a2", "clock", 1L, "t", "b", null))
        assertFalse(Json.parseToJsonElement(f.payloadJson).jsonObject.containsKey("url"))
        assertNull(f.url)
    }
}
