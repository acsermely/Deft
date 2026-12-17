package app.barebone.agent

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** What the session list shows about one saved conversation. Lives in `agent/sessions/<id>/session.json`. */
@Serializable
data class SessionMeta(
    val id: String,
    val workspace: String,
    val number: Int,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** Finished, needs approval or failed while the user was looking elsewhere: the accent dot. */
    val unread: Boolean = false,
)

@Serializable
data class SavedAttachment(
    val kind: String,
    val name: String,
    val dataUrl: String? = null,
    val text: String? = null,
    val truncated: Boolean = false,
    val bytes: Int = 0,
)

@Serializable
data class SavedLine(
    val id: String,
    val role: String,
    val text: String,
    val attachments: List<SavedAttachment> = emptyList(),
)

@Serializable
data class SavedPending(val call: ToolCall, val kind: String, val preview: String, val consentCaps: List<String> = emptyList())

@Serializable
data class SavedError(
    val code: String,
    val message: String,
    val http: Int? = null,
    val finishReason: String? = null,
    val contextBytes: Int? = null,
)

/** The conversation itself: what the user sees and what the model remembers. `state.json` next to session.json. */
@Serializable
data class SavedState(
    val lines: List<SavedLine> = emptyList(),
    /** The model history without the leading system prompt, which is rebuilt from the current SKILL.md on resume. */
    val history: List<ChatMessage> = emptyList(),
    val pending: List<SavedPending> = emptyList(),
    val error: SavedError? = null,
    /** How full the context was at the end of the last turn ([AgentHarness.contextTokens]). */
    val contextTokens: Int = 0,
    /** The provider's last prompt-token count, handed back to the harness on resume. */
    val promptTokens: Int? = null,
)

/** Open workspace tabs and which session each shows, so a restart comes back where the user was. */
@Serializable
data class SavedIndex(
    val tabs: List<String> = emptyList(),
    val selected: String? = null,
    val current: Map<String, String> = emptyMap(),
)

/** Naming and numbering of sessions. No Android. */
object SessionRules {
    private const val NAME_WORDS = 6
    private const val NAME_CHARS = 40

    /** Largest number in the workspace plus one: with 4 and 5 the next is 6; delete 5 and it is 5 again. */
    fun nextNumber(existing: Collection<Int>): Int = (existing.maxOrNull() ?: 0) + 1

    fun placeholder(number: Int): String = "Session $number"

    /** The lasting name from the first prompt: its first words, or the placeholder when it has no text. */
    fun nameFrom(prompt: String, number: Int): String {
        val words = prompt.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?.split(Regex("\\s+"))
            .orEmpty()
        if (words.isEmpty()) return placeholder(number)
        var name = words.take(NAME_WORDS).joinToString(" ")
        var cut = words.size > NAME_WORDS
        if (name.length > NAME_CHARS) {
            name = name.take(NAME_CHARS).trimEnd()
            cut = true
        }
        name = name.trimEnd('.', ',', ':', ';')
        return if (cut) "$name…" else name
    }
}

/**
 * Saved agent sessions under `filesDir/agent/sessions/<id>/`, the same folder the session's [AgentLog] writes
 * events.jsonl to. Older folders that only hold a log (no session.json) are not sessions and are skipped.
 */
class AgentSessionStore(private val root: File) {
    private val sessionsDir = File(root, "sessions")
    private val indexFile = File(root, "index.json")

    fun listMeta(): List<SessionMeta> =
        sessionsDir.listFiles().orEmpty().mapNotNull { dir ->
            val file = File(dir, META)
            if (!file.isFile) return@mapNotNull null
            runCatching { json.decodeFromString(SessionMeta.serializer(), file.readText()) }.getOrNull()
        }

    fun saveMeta(meta: SessionMeta) = write(File(dir(meta.id), META), json.encodeToString(SessionMeta.serializer(), meta))

    fun loadState(id: String): SavedState {
        val file = File(dir(id), STATE)
        if (!file.isFile) return SavedState()
        return runCatching { json.decodeFromString(SavedState.serializer(), file.readText()) }.getOrElse { SavedState() }
    }

    fun saveState(id: String, state: SavedState) =
        write(File(dir(id), STATE), json.encodeToString(SavedState.serializer(), state))

    fun delete(id: String) {
        dir(id).deleteRecursively()
    }

    fun loadIndex(): SavedIndex {
        if (!indexFile.isFile) return SavedIndex()
        return runCatching { json.decodeFromString(SavedIndex.serializer(), indexFile.readText()) }.getOrElse { SavedIndex() }
    }

    fun saveIndex(index: SavedIndex) = write(indexFile, json.encodeToString(SavedIndex.serializer(), index))

    private fun dir(id: String): File {
        require(ID.matches(id)) { "bad session id" }
        return File(sessionsDir, id)
    }

    /** Write to a temp file and rename, so a kill mid-write leaves the previous version, not half a file. */
    private fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        private const val META = "session.json"
        private const val STATE = "state.json"
        private val ID = Regex("[A-Za-z0-9-]{1,64}")
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun toSaved(line: AgentLine): SavedLine = SavedLine(
            id = line.id,
            role = line.role,
            text = line.text,
            attachments = line.attachments.map { a ->
                when (a) {
                    is AgentAttachment.Image -> SavedAttachment("image", a.name, dataUrl = a.dataUrl)
                    is AgentAttachment.Text -> SavedAttachment("text", a.name, text = a.text, truncated = a.truncated)
                    // The PDF itself is in the model history; the transcript chip only needs its name and size.
                    is AgentAttachment.Pdf -> SavedAttachment("pdf", a.name, bytes = a.bytes)
                }
            },
        )

        fun fromSaved(line: SavedLine, thumb: (String) -> ImageBitmap?): AgentLine = AgentLine(
            id = line.id,
            role = line.role,
            text = line.text,
            attachments = line.attachments.mapNotNull { a ->
                when (a.kind) {
                    "image" -> {
                        val url = a.dataUrl ?: return@mapNotNull null
                        val bitmap = thumb(url) ?: return@mapNotNull null
                        AgentAttachment.Image(AgentAttachments.nextId(), a.name, url, bitmap)
                    }
                    "text" -> AgentAttachment.Text(AgentAttachments.nextId(), a.name, a.text.orEmpty(), a.truncated)
                    "pdf" -> AgentAttachment.Pdf(AgentAttachments.nextId(), a.name, "", a.bytes)
                    else -> null
                }
            },
        )

        fun toSaved(p: PendingTool) = SavedPending(p.call, p.kind.name, p.preview, p.consentCaps)

        fun fromSaved(p: SavedPending): PendingTool? {
            val kind = runCatching { ToolKind.valueOf(p.kind) }.getOrNull() ?: return null
            return PendingTool(p.call, kind, p.preview, p.consentCaps)
        }

        fun toSaved(e: AgentError) = SavedError(e.code, e.message, e.http, e.finishReason, e.contextBytes)

        fun fromSaved(e: SavedError) = AgentError(e.code, e.message, e.http, e.finishReason, e.contextBytes)
    }
}
