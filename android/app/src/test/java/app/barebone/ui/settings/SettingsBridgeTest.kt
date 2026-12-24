package app.barebone.ui.settings

import app.barebone.TestProviders
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Settings page's method contract: unknown names and bad params are refused before anything is touched. */
class SettingsBridgeTest {
    // Capability ids are read from the bridge catalog, which the full build installs at start-up.
    init {
        TestProviders.install()
    }

    // No Android context: a handler that reached for one would throw and show up as "failed", not "bad_params".
    private val bridge = SettingsBridge { error("no context in a JVM test") }

    private fun call(method: String, json: String = "{}"): SettingsBridge.Outcome =
        runBlocking { bridge.call(method, Json.parseToJsonElement(json) as JsonObject) }

    private fun assertErr(code: String, outcome: SettingsBridge.Outcome) {
        assertTrue("expected $code but got $outcome", outcome is SettingsBridge.Outcome.Err)
        assertEquals(code, (outcome as SettingsBridge.Outcome.Err).code)
    }

    @Test
    fun unknownMethodIsRefused() {
        assertErr("unknown_method", call("nope"))
        assertErr("unknown_method", call(""))
        assertErr("unknown_method", call("apps.list "))
        assertErr("unknown_method", call("State.get"))
    }

    @Test
    fun theContractNamesAreAllThere() {
        val expected = setOf(
            "state.get", "theme.set", "theme.reduceTransparency", "theme.monochromeIcons", "home.set", "links.set",
            "limits.set", "apps.list", "apps.detail", "apps.open",
            "apps.setGrant", "apps.reviewSpecial", "apps.forgetOpenWith", "apps.clearFolder", "apps.clearCache",
            "apps.runBackground", "apps.uninstall", "apps.exportProject", "apps.shareProject", "apps.installFile",
            "apps.deleteProject", "apps.resetGrants",
            "log.list", "config.files", "config.read", "config.write", "config.reset", "device.resetTier",
            "update.check", "update.install",
            "open.androidSettings", "open.setup", "open.defaultApps", "open.url",
        )
        assertEquals(expected, bridge.methods)
    }

    @Test
    fun missingOrWrongTypedParamsAreBadParams() {
        assertErr("bad_params", call("theme.reduceTransparency"))
        assertErr("bad_params", call("theme.reduceTransparency", """{"on":"yes"}"""))
        assertErr("bad_params", call("theme.monochromeIcons", """{"on":1}"""))
        assertErr("bad_params", call("theme.set"))
        assertErr("bad_params", call("theme.set", """{"accent":5}"""))
        assertErr("bad_params", call("theme.set", """{"appearance":"sepia"}"""))
        assertErr("bad_params", call("theme.set", """{"accent":"not a colour"}"""))
        assertErr("bad_params", call("home.set"))
        assertErr("bad_params", call("home.set", """{"wallpaper":"red"}"""))
        assertErr("bad_params", call("home.set", """{"typeScale":"big"}"""))
        assertErr("bad_params", call("links.set"))
        assertErr("bad_params", call("limits.set", """{"maxFiles":"many"}"""))
        assertErr("bad_params", call("apps.detail"))
        assertErr("bad_params", call("apps.open"))
        assertErr("bad_params", call("apps.setGrant", """{"id":"a"}"""))
        assertErr("bad_params", call("apps.setGrant", """{"id":"a","cap":"no.such.cap","level":"WHILE_USING"}"""))
        assertErr("bad_params", call("apps.uninstall"))
        assertErr("bad_params", call("apps.deleteProject", """{"slug":""}"""))
        assertErr("bad_params", call("config.read"))
        assertErr("bad_params", call("config.write", """{"path":"theme.toml"}"""))
        assertErr("bad_params", call("open.url"))
        assertErr("bad_params", call("log.list", """{"limit":"all"}"""))
    }

    @Test
    fun specialAccessIsNeverGrantedFromTheBridge() {
        // Removing is fine (it needs a real app row, so it reaches the repository); granting is refused up front.
        assertErr("bad_params", call("apps.setGrant", """{"id":"a","cap":"clipboard.watch","level":"WHILE_USING"}"""))
    }

    @Test
    fun requestParsing() {
        val ok = SettingsBridge.parseRequest("""{"id":7,"method":"state.get","params":{"x":1}}""")
        assertNotNull(ok)
        assertEquals(7, ok!!.id)
        assertEquals("state.get", ok.method)
        assertEquals(1, ok.params["x"]!!.jsonPrimitive.int)
        assertEquals(0, SettingsBridge.parseRequest("""{"id":1,"method":"m"}""")!!.params.size)
        assertNull(SettingsBridge.parseRequest(null))
        assertNull(SettingsBridge.parseRequest("not json"))
        assertNull(SettingsBridge.parseRequest("""{"method":"m"}"""))
        assertNull(SettingsBridge.parseRequest("""{"id":"1","method":"m"}"""))
        assertNull(SettingsBridge.parseRequest("""{"id":1,"method":5}"""))
        assertNull(SettingsBridge.parseRequest("""{"id":1,"method":"m","params":[1]}"""))
    }

    @Test
    fun replyAndEventShapes() {
        val ok = Json.parseToJsonElement(SettingsBridge.reply(3, SettingsBridge.Outcome.Ok(JsonPrimitive("x")))).jsonObject
        assertEquals(3, ok["id"]!!.jsonPrimitive.int)
        assertTrue(ok["ok"]!!.jsonPrimitive.boolean)
        assertEquals("x", ok["result"]!!.jsonPrimitive.content)
        val err = Json.parseToJsonElement(SettingsBridge.reply(4, SettingsBridge.Outcome.Err("bad_params", "no"))).jsonObject
        assertEquals(false, err["ok"]!!.jsonPrimitive.boolean)
        assertEquals("bad_params", err["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
        assertEquals("no", err["error"]!!.jsonObject["message"]!!.jsonPrimitive.content)
        val event = Json.parseToJsonElement(SettingsBridge.event("apps")).jsonObject
        assertEquals("changed", event["event"]!!.jsonPrimitive.content)
        assertEquals("apps", event["topic"]!!.jsonPrimitive.content)
    }
}
