package app.barebone.bridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifySpecTest {
    private fun args(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun post(s: String) = NotifySpec.post(args(s)) { "generated" }

    @Test
    fun minimalPostGetsDefaults() {
        val p = post("""{"title":"Hi","body":"There"}""").getOrThrow()
        assertEquals("generated", p.id)
        assertEquals(NotifySpec.DEFAULT_CHANNEL, p.channel)
        assertTrue(p.actions.isEmpty())
        assertNull(p.reply)
    }

    @Test
    fun richPostParses() {
        val p = post(
            """{"id":"order-1","channel":"orders","title":"Shipped","body":"Your order is on the way",
               "actions":[{"id":"track","title":"Track","open":true}],
               "reply":{"actionId":"msg","label":"Message the shop"},
               "progress":{"value":3,"max":5},"ongoing":true,"silent":true,"group":"orders"}""",
        ).getOrThrow()
        assertEquals("order-1", p.id)
        assertEquals(listOf(NotifySpec.Action("track", "Track", true)), p.actions)
        assertEquals("msg", p.reply!!.actionId)
        assertEquals(NotifySpec.Progress(3, 5, false), p.progress)
        assertTrue(p.ongoing && p.silent)
    }

    @Test
    fun badPostsAreRejected() {
        assertTrue(post("""{"body":"x"}""").isFailure)
        assertTrue(post("""{"title":"t","body":"b","id":"has space"}""").isFailure)
        assertTrue(post("""{"title":"t","body":"b","channel":"Bad Channel"}""").isFailure)
        assertTrue(post("""{"title":"t","body":"b","actions":[{"id":"a","title":"A"},{"id":"b","title":"B"},{"id":"c","title":"C"}],"reply":{}}""").isFailure)
        assertTrue(post("""{"title":"t","body":"b","actions":[{"id":"a","title":"A"},{"id":"a","title":"B"}]}""").isFailure)
        assertTrue(post("""{"title":"t","body":"b","progress":{"value":9,"max":5}}""").isFailure)
    }

    @Test
    fun channelsAndNamespacing() {
        val c = NotifySpec.channel(args("""{"id":"orders","name":"Order updates","importance":"high"}""")).getOrThrow()
        assertEquals(NotifySpec.Importance.HIGH, c.importance)
        assertTrue(NotifySpec.channel(args("""{"id":"orders","name":"x","importance":"loud"}""")).isFailure)
        val tag = NotifySpec.tag("myapp:shop", "order-1")
        assertEquals("order-1", NotifySpec.idFromTag("myapp:shop", tag))
        assertNull(NotifySpec.idFromTag("myapp:other", tag))
    }

    private val end = 1_800_000_000_000L

    @Test
    fun livePostParsesAndIsOngoing() {
        val p = post("""{"title":"Tea","body":"Steeping","live":{"chip":"4m","countdown":$end,"progress":{"value":2,"max":10,"segments":3}}}""").getOrThrow()
        assertEquals(NotifySpec.Live("4m", end, null, NotifySpec.LiveProgress(2, 10, 3)), p.live)
        assertTrue(p.ongoing)
        val sw = post("""{"title":"Run","body":"","live":{"chronometer":$end}}""").getOrThrow().live!!
        assertEquals(end, sw.chronometerFrom)
        assertNull(sw.countdownTo)
        assertEquals(NotifySpec.Live(null, null, null, null), post("""{"title":"t","body":"b","live":{}}""").getOrThrow().live)
        assertNull(post("""{"title":"t","body":"b"}""").getOrThrow().live)
    }

    @Test
    fun badLiveIsRejected() {
        fun bad(live: String) = assertTrue(live, post("""{"title":"t","body":"b","live":$live}""").isFailure)
        bad("true")
        bad("""{"chip":""}""")
        bad("""{"chip":"seventeen chars!!"}""")
        bad("""{"countdown":1700000000}""") // seconds, not ms
        bad("""{"countdown":"soon"}""")
        bad("""{"countdown":$end,"chronometer":$end}""")
        bad("""{"progress":{"max":10}}""")
        bad("""{"progress":{"value":11,"max":10}}""")
        bad("""{"progress":{"value":1,"max":10,"segments":0}}""")
        bad("""{"progress":{"value":1,"max":10,"segments":21}}""")
        bad("""{"progress":{"value":1,"max":2,"segments":3}}""")
        bad("""{"timer":$end}""")
        assertTrue(post("""{"title":"t","body":"b","progress":{"value":1},"live":{"progress":{"value":1}}}""").isFailure)
    }

    @Test
    fun segmentLengthsSumToMax() {
        assertEquals(listOf(4, 3, 3), NotifySpec.segmentLengths(10, 3))
        assertEquals(listOf(100), NotifySpec.segmentLengths(100, 1))
    }

    @Test
    fun liveFallsBackBelowAndroid16() {
        val live = NotifySpec.Live("4m", end, null, NotifySpec.LiveProgress(1, 4, 4))
        assertEquals(NotifySpec.LivePlan(promote = false, progressStyle = false), NotifySpec.livePlan(live, 35, canPostPromoted = true, channelIsMin = false))
        assertEquals(NotifySpec.LivePlan(promote = true, progressStyle = true), NotifySpec.livePlan(live, 36, canPostPromoted = true, channelIsMin = false))
        // The user turned live notifications off, or the channel is min importance: not promoted, ProgressStyle still drawn.
        assertEquals(NotifySpec.LivePlan(promote = false, progressStyle = true), NotifySpec.livePlan(live, 36, canPostPromoted = false, channelIsMin = false))
        assertEquals(NotifySpec.LivePlan(promote = false, progressStyle = true), NotifySpec.livePlan(live, 36, canPostPromoted = true, channelIsMin = true))
        assertEquals(NotifySpec.LivePlan(promote = true, progressStyle = false), NotifySpec.livePlan(live.copy(progress = null), 36, canPostPromoted = true, channelIsMin = false))
    }
}
