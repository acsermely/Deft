package app.barebone.ui.agentapp

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.barebone.ui.settings.SettingsBridge.Outcome

/** The agent page's method contract: unknown names and bad params are refused before anything is touched. */
class AgentBridgeTest {
    /** Nothing may be reached from a call that fails validation: every member throws. */
    private val host = object : AgentHost {
        override val context: Context get() = error("no context in a JVM test")
        override suspend fun pick(kind: String, room: Int): List<Uri> = error("picker")
        override suspend fun requestAllFilesAccess(): Boolean = error("files access")
        override fun voiceStart(tabId: String) = error("voice")
        override fun voiceStop() = error("voice")
        override fun voiceCancel() = error("voice")
        override fun askNotifications() = error("notifications")
        override fun previewOpen(slug: String) = error("preview")
        override fun previewClose() = error("preview")
        override fun toast(text: String) = error("toast")
        override fun onPageDraft(tabId: String, text: String) = error("draft")
        override suspend fun snapshot(): JsonObject = error("snapshot")
    }
    private val bridge = AgentBridge(host)

    private fun call(method: String, json: String = "{}"): Outcome =
        runBlocking { bridge.call(method, Json.parseToJsonElement(json) as JsonObject) }

    private fun assertErr(code: String, outcome: Outcome) {
        assertTrue("expected $code but got $outcome", outcome is Outcome.Err)
        assertEquals(code, (outcome as Outcome.Err).code)
    }

    @Test
    fun unknownMethodIsRefused() {
        assertErr("unknown_method", call("nope"))
        assertErr("unknown_method", call(""))
        assertErr("unknown_method", call("Send"))
        assertErr("unknown_method", call("send "))
        assertErr("unknown_method", call("attach.pickk"))
    }

    @Test
    fun theContractNamesAreAllThere() {
        val expected = setOf(
            "state.get", "send", "stop", "apply", "reject", "answer", "consent", "compact", "newChat", "clearHome",
            "select", "selectSession", "deleteSession", "openEmpty", "bind", "open", "close", "createWorkspace",
            "setDraft", "dismissRefused", "markSeen", "attach.pick", "attach.remove", "voice.start", "voice.stop",
            "settings.set", "signIn", "pasteKey", "preview.open", "preview.close", "app.open", "notifications.ask", "copy",
            "open.url", "open.settings",
        )
        assertEquals(expected, bridge.methods)
    }

    @Test
    fun missingOrWrongTypedParamsAreBadParams() {
        assertErr("bad_params", call("send"))
        assertErr("bad_params", call("send", """{"tabId":"home"}"""))
        assertErr("bad_params", call("send", """{"tabId":"home","text":5}"""))
        assertErr("bad_params", call("send", """{"text":"hi"}"""))
        assertErr("bad_params", call("answer"))
        assertErr("bad_params", call("answer", """{"answers":"yes"}"""))
        assertErr("bad_params", call("answer", """{"answers":[1,2]}"""))
        assertErr("bad_params", call("consent"))
        assertErr("bad_params", call("consent", """{"allow":"yes"}"""))
        assertErr("bad_params", call("newChat"))
        assertErr("bad_params", call("select"))
        assertErr("bad_params", call("select", """{"id":""}"""))
        assertErr("bad_params", call("selectSession"))
        assertErr("bad_params", call("deleteSession"))
        assertErr("bad_params", call("bind"))
        assertErr("bad_params", call("bind", """{"tabId":"tab:1"}"""))
        assertErr("bad_params", call("bind", """{"tabId":"tab:1","slug":"Not A Slug"}"""))
        assertErr("bad_params", call("open"))
        assertErr("bad_params", call("open", """{"slug":"a b"}"""))
        assertErr("bad_params", call("close"))
        assertErr("bad_params", call("createWorkspace"))
        assertErr("bad_params", call("createWorkspace", """{"name":""}"""))
        assertErr("bad_params", call("createWorkspace", """{"name":"Has Space"}"""))
        assertErr("bad_params", call("createWorkspace", """{"name":"x y"}"""))
        assertErr("bad_params", call("setDraft", """{"tabId":"home"}"""))
        assertErr("bad_params", call("setDraft", """{"text":"x"}"""))
        assertErr("bad_params", call("markSeen"))
        assertErr("bad_params", call("attach.pick"))
        assertErr("bad_params", call("attach.pick", """{"tabId":"home"}"""))
        assertErr("bad_params", call("attach.pick", """{"tabId":"home","kind":"video"}"""))
        assertErr("bad_params", call("attach.remove", """{"tabId":"home"}"""))
        assertErr("bad_params", call("attach.remove", """{"tabId":"home","id":"abc"}"""))
        assertErr("bad_params", call("voice.start"))
        assertErr("bad_params", call("settings.set"))
        assertErr("bad_params", call("settings.set", """{"effort":"ultra"}"""))
        assertErr("bad_params", call("settings.set", """{"model":"vendor/unknown"}"""))
        assertErr("bad_params", call("settings.set", """{"fast":"yes"}"""))
        assertErr("bad_params", call("preview.open"))
        assertErr("bad_params", call("preview.open", """{"slug":"A B"}"""))
        assertErr("bad_params", call("app.open"))
        assertErr("bad_params", call("app.open", """{"slug":"../x"}"""))
        assertErr("bad_params", call("copy"))
        assertErr("bad_params", call("open.url"))
    }

    @Test
    fun aMistypedParamIsNotCoercedIntoAString() {
        assertErr("bad_params", call("send", """{"tabId":7,"text":"x"}"""))
        assertErr("bad_params", call("setDraft", """{"tabId":"home","text":null}"""))
    }
}
