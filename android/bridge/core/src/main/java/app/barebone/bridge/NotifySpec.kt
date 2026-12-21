package app.barebone.bridge

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Parsed `notifications.post` / `notifications.createChannel` arguments, free of Android types so
 * the rules can be unit-tested. [OriginNotifications] turns these into real notifications.
 */
object NotifySpec {
    val ID = Regex("^[A-Za-z0-9_.-]{1,64}$")
    val CHANNEL_ID = Regex("^[a-z0-9_-]{1,32}$")
    const val DEFAULT_CHANNEL = "default"
    const val MAX_CHANNELS = 10
    const val MAX_ACTIONS = 3
    const val MAX_IMAGE_BYTES = 1024 * 1024

    enum class Importance { MIN, LOW, DEFAULT, HIGH }

    data class Channel(val id: String, val name: String, val importance: Importance, val description: String?)

    data class Action(val id: String, val title: String, val open: Boolean)

    data class Reply(val actionId: String, val label: String, val title: String)

    data class Progress(val value: Int, val max: Int, val indeterminate: Boolean)

    /**
     * `live`: an Android 16 Live Update (a promoted ongoing notification with a status-bar chip).
     * [countdownTo] and [chronometerFrom] are epoch ms; at most one of them is set. [progress]
     * splits `max` into [LiveProgress.segments] equal parts.
     */
    data class Live(val chip: String?, val countdownTo: Long?, val chronometerFrom: Long?, val progress: LiveProgress?)

    data class LiveProgress(val value: Int, val max: Int, val segments: Int)

    const val MAX_CHIP = 16
    const val MAX_SEGMENTS = 20

    /** Epoch ms bounds for live timers: after 2001 and before 2286, so seconds by mistake are caught. */
    private val EPOCH_MS = 1_000_000_000_000L..9_999_999_999_999L

    data class Post(
        val id: String,
        val channel: String,
        val title: String,
        val body: String,
        val url: String?,
        val actions: List<Action>,
        val reply: Reply?,
        val progress: Progress?,
        val ongoing: Boolean,
        val silent: Boolean,
        val group: String?,
        val imageBase64: String?,
        val live: Live? = null,
    )

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull ?: (str(key) == "true")
    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
    private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.let {
        it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.takeIf { d -> d % 1.0 == 0.0 }?.toLong()
    }

    fun channel(args: JsonObject): Result<Channel> {
        val id = args.str("id") ?: return fail("id required")
        if (!CHANNEL_ID.matches(id)) return fail("channel id must be 1-32 chars [a-z0-9_-]")
        val name = args.str("name")?.trim()?.takeIf { it.isNotEmpty() }?.take(40) ?: return fail("name required")
        val importance = when (args.str("importance") ?: "default") {
            "min" -> Importance.MIN
            "low" -> Importance.LOW
            "default" -> Importance.DEFAULT
            "high" -> Importance.HIGH
            else -> return fail("importance must be min, low, default or high")
        }
        return Result.success(Channel(id, name, importance, args.str("description")?.take(200)))
    }

    /** [generatedId] is used when the app gives no id (a new notification each time). */
    fun post(args: JsonObject, generatedId: () -> String): Result<Post> {
        val title = args.str("title") ?: return fail("title required")
        val body = args.str("body") ?: return fail("body required")
        val id = args.str("id") ?: generatedId()
        if (!ID.matches(id)) return fail("id must be 1-64 chars [A-Za-z0-9_.-]")
        val channel = args.str("channel") ?: DEFAULT_CHANNEL
        if (!CHANNEL_ID.matches(channel)) return fail("channel must be 1-32 chars [a-z0-9_-]")
        val actions = (args["actions"] as? JsonArray).orEmpty().map { el ->
            val o = el as? JsonObject ?: return fail("each action must be {id, title}")
            val aid = o.str("id")?.takeIf { ID.matches(it) } ?: return fail("action id must be 1-64 chars [A-Za-z0-9_.-]")
            val at = o.str("title")?.takeIf { it.isNotBlank() }?.take(40) ?: return fail("action $aid needs a title")
            Action(aid, at, o.bool("open"))
        }
        val reply = (args["reply"] as? JsonObject)?.let { o ->
            val aid = o.str("actionId") ?: "reply"
            if (!ID.matches(aid)) return fail("reply.actionId must be 1-64 chars [A-Za-z0-9_.-]")
            Reply(aid, o.str("label")?.take(60) ?: "Reply", o.str("title")?.take(40) ?: "Reply")
        }
        if (actions.size + (if (reply != null) 1 else 0) > MAX_ACTIONS) return fail("at most $MAX_ACTIONS actions including reply")
        if (actions.map { it.id }.toSet().size != actions.size) return fail("action ids must be unique")
        if (reply != null && actions.any { it.id == reply.actionId }) return fail("reply.actionId clashes with an action id")
        val progress = (args["progress"] as? JsonObject)?.let { o ->
            val max = o.int("max") ?: 100
            val value = o.int("value") ?: 0
            if (max !in 1..1_000_000 || value !in 0..max) return fail("progress needs 0 <= value <= max, max 1..1000000")
            Progress(value, max, o.bool("indeterminate"))
        }
        val group = args.str("group")
        if (group != null && !ID.matches(group)) return fail("group must be 1-64 chars [A-Za-z0-9_.-]")
        val image = args["image"]?.let { BridgeBytes.base64(it) ?: return fail("image must be bytes") }
        if (image != null && image.length > MAX_IMAGE_BYTES * 4 / 3 + 4) return fail("image larger than $MAX_IMAGE_BYTES bytes")
        val live = args["live"]?.let { el ->
            val o = el as? JsonObject ?: return fail("live must be {chip?, countdown?, chronometer?, progress?}")
            live(o).getOrElse { return Result.failure(it) }
        }
        if (live?.progress != null && progress != null) return fail("give progress or live.progress, not both")
        return Result.success(
            Post(
                id = id,
                channel = channel,
                title = title.take(200),
                body = body.take(4000),
                url = args.str("url"),
                actions = actions,
                reply = reply,
                progress = progress,
                // A Live Update must be ongoing to be promoted.
                ongoing = args.bool("ongoing") || live != null,
                silent = args.bool("silent"),
                group = group,
                imageBase64 = image,
                live = live,
            ),
        )
    }

    private val LIVE_KEYS = setOf("chip", "countdown", "chronometer", "progress")

    fun live(o: JsonObject): Result<Live> {
        o.keys.firstOrNull { it !in LIVE_KEYS }?.let { return fail("live has no \"$it\"; it takes chip, countdown, chronometer, progress") }
        val chip = if ("chip" in o) {
            val c = o.str("chip")?.trim() ?: return fail("live.chip must be a string")
            if (c.isEmpty() || c.length > MAX_CHIP) return fail("live.chip must be 1-$MAX_CHIP characters")
            c
        } else null
        fun time(key: String): Result<Long?> {
            if (key !in o) return Result.success(null)
            val t = o.long(key) ?: return fail("live.$key must be a time in epoch milliseconds")
            if (t !in EPOCH_MS) return fail("live.$key must be a time in epoch milliseconds (Date.now() style)")
            return Result.success(t)
        }
        val countdown = time("countdown").getOrElse { return Result.failure(it) }
        val chronometer = time("chronometer").getOrElse { return Result.failure(it) }
        if (countdown != null && chronometer != null) return fail("give live.countdown or live.chronometer, not both")
        val progress = o["progress"]?.let { el ->
            val p = el as? JsonObject ?: return fail("live.progress must be {value, max?, segments?}")
            val max = p.int("max") ?: 100
            val value = p.int("value") ?: return fail("live.progress.value required")
            val segments = p.int("segments") ?: 1
            if (max !in 1..1_000_000 || value !in 0..max) return fail("live.progress needs 0 <= value <= max, max 1..1000000")
            if (segments !in 1..minOf(MAX_SEGMENTS, max)) return fail("live.progress.segments must be 1..$MAX_SEGMENTS and at most max")
            LiveProgress(value, max, segments)
        }
        return Result.success(Live(chip, countdown, chronometer, progress))
    }

    /** Segment lengths for Android's ProgressStyle: [segments] parts summing to [max], the remainder spread over the first ones. */
    fun segmentLengths(max: Int, segments: Int): List<Int> = List(segments) { i -> max / segments + if (i < max % segments) 1 else 0 }

    /**
     * What a Live Update becomes on this phone. Android promotes a notification to a Live Update
     * only on API 36+, when the app may post promoted notifications (the user can turn that off per
     * app) and the channel is not min importance. Otherwise it falls back to a plain ongoing
     * notification with the same timer and progress bar.
     */
    data class LivePlan(val promote: Boolean, val progressStyle: Boolean)

    const val API_LIVE_UPDATES = 36

    fun livePlan(live: Live, sdkInt: Int, canPostPromoted: Boolean, channelIsMin: Boolean): LivePlan {
        val api = sdkInt >= API_LIVE_UPDATES
        return LivePlan(promote = api && canPostPromoted && !channelIsMin, progressStyle = api && live.progress != null)
    }

    /** Android channel ids and notification tags are namespaced by app, so apps cannot touch each other's. */
    fun androidChannelId(webAppId: String, channel: String) = "barebone:$webAppId:$channel"
    fun groupId(webAppId: String) = "barebone:$webAppId"
    fun tag(webAppId: String, id: String) = "barebone:$webAppId:$id"
    fun idFromTag(webAppId: String, tag: String?): String? = tag?.takeIf { it.startsWith("barebone:$webAppId:") }?.removePrefix("barebone:$webAppId:")

    private fun <T> fail(message: String): Result<T> = Result.failure(IllegalArgumentException(message))
}
