package app.barebone.ui.agentapp

import app.barebone.agent.AgentAttachment
import app.barebone.agent.AgentError
import app.barebone.agent.AgentLine
import app.barebone.agent.AgentTabView
import app.barebone.agent.PendingTool
import app.barebone.agent.SessionItem
import app.barebone.agent.ToolCall
import app.barebone.agent.ToolCallFn
import app.barebone.agent.ToolKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The JSON the page receives, and when native sends what. */
class AgentStateTest {
    private val noThumb: (AgentAttachment.Image) -> String? = { null }

    private fun view(
        id: String = "home",
        lines: List<AgentLine> = emptyList(),
        pendingTools: List<PendingTool> = emptyList(),
        error: AgentError? = null,
        busy: Boolean = false,
    ) = AgentTabView(
        id = id, workspaceId = id, title = "Home", empty = false, busy = busy, pending = pendingTools.isNotEmpty(),
        hasProposal = false, snippet = null, state = if (busy) "working" else "idle", lines = lines, error = error,
        pendingTools = pendingTools, sessionId = "s1", sessionTitle = "Home", sessionBlank = lines.isEmpty(),
        sessions = listOf(SessionItem("s1", "Home", 5L, busy = busy, pending = false, unread = false, saved = true)),
        contextTokens = 50_000,
    )

    private fun meta(tabs: List<AgentTabView>, drafts: Map<String, String> = emptyMap(), selected: String = "home") = AgentMeta(
        selectedId = selected, tabIds = tabs.map { it.id }, drafts = drafts, refused = null, signedIn = true,
        agent = AgentSettingsView("z-ai/glm-5.3-flash", "minimal", true, 100_000),
        listening = false, partial = null, dictationError = null, previewOpen = false, previewSlug = null,
        notificationsAllowed = true, workspaces = WorkspacesView.EMPTY,
    )

    private fun ui(tabs: List<AgentTabView>, drafts: Map<String, String> = emptyMap(), staged: Map<String, List<AgentAttachment>> = emptyMap()) =
        AgentUiState(meta(tabs, drafts), tabs, staged)

    @Test
    fun aTabCarriesEverythingTheSheetShowed() {
        val tab = view(
            lines = listOf(
                AgentLine("1", "user", "hi", listOf(AgentAttachment.Text(1, "a.txt", "x", false))),
                AgentLine("2", "assistant", "hello"),
            ),
            error = AgentError("NO_CREDITS", "No credits", http = 402),
        )
        val json = AgentStateJson.tab(tab, listOf(AgentAttachment.Pdf(2, "b.pdf", "", 10)), 100_000, noThumb)
        assertEquals("home", json["id"]!!.jsonPrimitive.content)
        assertEquals(50, json["contextPercent"]!!.jsonPrimitive.int)
        assertEquals("text", json["lines"]!!.jsonArray[0].jsonObject["attachments"]!!.jsonArray[0].jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals("assistant", json["lines"]!!.jsonArray[1].jsonObject["role"]!!.jsonPrimitive.content)
        val error = json["error"]!!.jsonObject
        assertEquals("settings", error["action"]!!.jsonPrimitive.content)
        assertEquals("NO_CREDITS: No credits (HTTP 402)", error["display"]!!.jsonPrimitive.content)
        assertEquals("pdf", json["staged"]!!.jsonArray[0].jsonObject["kind"]!!.jsonPrimitive.content)
        assertEquals("2", json["staged"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("s1", json["sessions"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, AgentStateJson.tab(view(), emptyList(), 1, noThumb)["error"])
    }

    @Test
    fun aQuestionCarriesItsPromptAndOptions() {
        val call = ToolCall("c1", function = ToolCallFn("question", """{"header":"Pick","prompt":"Which?","options":["A","B"]}"""))
        val json = AgentStateJson.pendingTool(PendingTool(call, ToolKind.QUESTION, "preview"))
        val q = json["questions"]!!.jsonArray[0].jsonObject
        assertEquals("Pick", q["header"]!!.jsonPrimitive.content)
        assertEquals("Which?", q["prompt"]!!.jsonPrimitive.content)
        assertEquals(listOf("A", "B"), q["options"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("QUESTION", json["kind"]!!.jsonPrimitive.content)
    }

    @Test
    fun aConsentNamesItsTitleAndCaps() {
        val call = ToolCall("c2", function = ToolCallFn("apps.preview", "{}"))
        val json = AgentStateJson.pendingTool(PendingTool(call, ToolKind.CONSENT, "Share?", listOf("sms.read")))
        assertEquals("Share this app's data with the AI?", json["consentTitle"]!!.jsonPrimitive.content)
        assertEquals("sms.read", json["consentCaps"]!!.jsonArray[0].jsonPrimitive.content)
        assertNull(json["questions"])
    }

    @Test
    fun contextPercentIsClamped() {
        assertEquals(0, AgentStateJson.contextPercent(0, 0))
        assertEquals(100, AgentStateJson.contextPercent(500, 100))
        assertEquals(50, AgentStateJson.contextPercent(50, 100))
    }

    @Test
    fun errorsGetTitlesAndActions() {
        assertEquals("signIn", AgentStateJson.errorAction("NO_KEY"))
        assertEquals("compact", AgentStateJson.errorAction("context_overflow"))
        assertNull(AgentStateJson.errorAction("HTTP_500"))
        assertEquals("The request failed", AgentStateJson.errorTitle("HTTP_500"))
        assertEquals("Another session is working", AgentStateJson.errorTitle(AgentStateJson.BUSY_CODE))
    }

    @Test
    fun theStateEventNamesEverythingTheContractPromises() {
        val tabs = listOf(view())
        val state = AgentStateJson.state(ui(tabs, mapOf("home" to "draft")), noThumb)
        for (key in listOf(
            "selectedId", "tabIds", "tabs", "drafts", "refused", "signedIn", "agent", "listening", "partial", "dictationError",
            "previewOpen", "previewSlug", "notificationsAllowed", "workspaces",
        )) assertTrue(key, key in state)
        assertEquals("draft", state["drafts"]!!.jsonObject["home"]!!.jsonPrimitive.content)
        val agent = state["agent"]!!.jsonObject
        assertEquals("GLM 5.3 Flash", agent["modelLabel"]!!.jsonPrimitive.content)
        assertEquals(50, agent["compactFromPercent"]!!.jsonPrimitive.int)
        assertEquals(3, (agent["models"] as JsonArray).size)
        assertEquals(true, agent["fast"]!!.jsonPrimitive.boolean)
        val event = Json.parseToJsonElement(AgentStateJson.event("state", state)).jsonObject
        assertEquals("state", event["event"]!!.jsonPrimitive.content)
        assertTrue("data" in event)
    }

    private fun sync() = AgentPageSync { "/thumb/t${it.id}" }
    private fun events(s: AgentPageSync, next: AgentUiState) = s.plan(next).map { Json.parseToJsonElement(it()).jsonObject }
    private fun List<kotlinx.serialization.json.JsonObject>.names() = map { it["event"]!!.jsonPrimitive.content }
    private fun streaming(text: String) = view("tab:1", busy = true, lines = listOf(AgentLine("u", "user", "hi"), AgentLine("a", "assistant", text)))

    @Test
    fun aNewPageGetsTheFullStateAndNothingChangedSendsNothing() {
        val s = sync()
        val now = ui(listOf(view()))
        assertEquals(listOf("state"), events(s, now).names())
        assertTrue(events(s, now).isEmpty())
        // A new page (reload, rebuilt after memory release) holds nothing again.
        s.reset()
        assertEquals(listOf("state"), events(s, now).names())
    }

    @Test
    fun aStreamedTokenIsOneLineAndNothingElse() {
        val s = sync()
        val a = view("home", lines = List(300) { AgentLine("h$it", "assistant", "old line $it") })
        s.plan(ui(listOf(a, streaming("he"))))
        val out = events(s, ui(listOf(a, streaming("hello"))))
        assertEquals(listOf("lines"), out.names())
        val d = out[0]["data"]!!.jsonObject
        assertEquals("tab:1", d["tabId"]!!.jsonPrimitive.content)
        assertEquals(1, d["upsert"]!!.jsonArray.size)
        assertEquals("hello", d["upsert"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(0, d["remove"]!!.jsonArray.size)
        assertNull(d["order"])
        assertNull(d["tab"])
        assertTrue(out[0].toString().length < 300)
    }

    @Test
    fun aNewLineIsAppendedWithoutAnOrderAndAMovedOneNeedsIt() {
        val s = sync()
        val first = view(lines = listOf(AgentLine("1", "user", "a"), AgentLine("2", "assistant", "b")))
        s.plan(ui(listOf(first)))
        val appended = first.copy(lines = first.lines + AgentLine("3", "assistant", "c"))
        val d = events(s, ui(listOf(appended)))[0]["data"]!!.jsonObject
        assertEquals(listOf("3"), d["upsert"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content })
        assertNull(d["order"])
        // The oldest line fell off the end of the window, and another was removed.
        val trimmed = appended.copy(lines = listOf(appended.lines[1], appended.lines[2]))
        val t = events(s, ui(listOf(trimmed)))[0]["data"]!!.jsonObject
        assertEquals(listOf("1"), t["remove"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(0, t["upsert"]!!.jsonArray.size)
        assertNull(t["order"])
        val swapped = trimmed.copy(lines = trimmed.lines.reversed())
        val o = events(s, ui(listOf(swapped)))[0]["data"]!!.jsonObject
        assertEquals(listOf("3", "2"), o["order"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun aTabFieldChangeSendsTheTabWithoutItsLines() {
        val s = sync()
        val a = streaming("hello")
        s.plan(ui(listOf(a)))
        val out = events(s, ui(listOf(a.copy(busy = false, state = "idle"))))
        assertEquals(listOf("lines"), out.names())
        val d = out[0]["data"]!!.jsonObject
        assertEquals("idle", d["tab"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        assertNull(d["tab"]!!.jsonObject["lines"])
        assertEquals(0, d["upsert"]!!.jsonArray.size)
    }

    @Test
    fun sequenceNumbersCountUpPerTab() {
        val s = sync()
        val first = events(s, ui(listOf(streaming("a"))))
        val seq0 = first[0]["data"]!!.jsonObject["tabs"]!!.jsonArray[0].jsonObject["seq"]!!.jsonPrimitive.int
        val d1 = events(s, ui(listOf(streaming("ab"))))[0]["data"]!!.jsonObject
        val d2 = events(s, ui(listOf(streaming("abc"))))[0]["data"]!!.jsonObject
        assertEquals(seq0 + 1, d1["seq"]!!.jsonPrimitive.int)
        assertEquals(seq0 + 2, d2["seq"]!!.jsonPrimitive.int)
    }

    @Test
    fun aMetaOnlyChangeCarriesNoLines() {
        val s = sync()
        val a = view("home", lines = listOf(AgentLine("1", "assistant", "x")))
        s.plan(ui(listOf(a)))
        val now = AgentUiState(meta(listOf(a)).copy(previewOpen = true, previewSlug = "x"), listOf(a), emptyMap())
        val out = events(s, now)
        assertEquals(listOf("meta"), out.names())
        val d = out[0]["data"]!!.jsonObject
        assertNull(d["tabs"])
        assertNull(d["listening"])
        assertEquals(true, d["previewOpen"]!!.jsonPrimitive.boolean)
        assertEquals("home", d["tabIds"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test
    fun aVoicePartialIsATinyVoiceEvent() {
        val s = sync()
        val a = view()
        s.plan(ui(listOf(a)))
        val now = AgentUiState(meta(listOf(a)).copy(listening = true, partial = "hel"), listOf(a), emptyMap())
        val out = events(s, now)
        assertEquals(listOf("voice"), out.names())
        assertEquals("hel", out[0]["data"]!!.jsonObject["partial"]!!.jsonPrimitive.content)
        assertTrue(out[0].toString().length < 120)
    }

    @Test
    fun aNewTabArrivesWholeBeforeTheMetaThatNamesIt() {
        val s = sync()
        val a = view("home")
        s.plan(ui(listOf(a)))
        val b = view("tab:1", lines = listOf(AgentLine("1", "user", "hi")))
        val out = events(s, ui(listOf(a, b)))
        assertEquals(listOf("tab", "meta"), out.names())
        assertEquals(1, out[0]["data"]!!.jsonObject["lines"]!!.jsonArray.size)
    }

    @Test
    fun aStagedFileChangesItsTabFieldsOnly() {
        val s = sync()
        val tab = view()
        s.plan(ui(listOf(tab)))
        val out = events(s, ui(listOf(tab), staged = mapOf("home" to listOf(AgentAttachment.Text(1, "a.txt", "x", false)))))
        assertEquals(listOf("lines"), out.names())
        assertEquals("a.txt", out[0]["data"]!!.jsonObject["tab"]!!.jsonObject["staged"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun aSnapshotIsTheNewBaseline() {
        val s = sync()
        val a = streaming("he")
        s.plan(ui(listOf(a)))
        val snap = s.snapshot(ui(listOf(streaming("hello"))))()
        assertEquals("hello", snap["tabs"]!!.jsonArray[0].jsonObject["lines"]!!.jsonArray[1].jsonObject["text"]!!.jsonPrimitive.content)
        assertTrue(events(s, ui(listOf(streaming("hello")))).isEmpty())
    }

    @Test
    fun thumbnailsAreUrlsNotPixels() {
        val s = sync()
        val img = AgentAttachment.Text(7, "a.txt", "x", false)
        val tab = view(lines = listOf(AgentLine("1", "user", "hi", listOf(img))))
        val state = events(s, ui(listOf(tab)))[0]["data"]!!.toString()
        assertTrue(!state.contains("base64"))
    }

    @Test
    fun theUsersOwnTypingIsNotEchoedButANativeDraftIs() {
        val s = sync()
        val a = view("home")
        s.plan(ui(listOf(a)))
        // The page typed "hi" (setDraft) and the engine's draft flow now says "hi": not news.
        s.pageDraft("home", "hi")
        assertTrue(events(s, ui(listOf(a), mapOf("home" to "hi"))).isEmpty())
        // The engine pasted a prompt the page does not have: news.
        assertEquals(listOf("meta"), events(s, ui(listOf(a), mapOf("home" to "prompt"))).names())
        // The draft was cleared natively after a send while the page still held the text.
        s.pageDraft("home", "sent text")
        assertEquals(listOf("meta"), events(s, ui(listOf(a), emptyMap())).names())
    }
}
