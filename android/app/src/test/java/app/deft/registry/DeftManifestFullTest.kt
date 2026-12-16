package app.deft.registry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of DeftManifestTest about capabilities only the full build has. */
class DeftManifestFullTest {
    // Manifest keyboard {page}.
    @Test
    fun parsesKeyboard() {
        fun withKeyboard(keyboard: String, profile: String = "myapp") =
            """{"deft":1,"id":"kb","name":"Kb","profile":"$profile","keyboard":$keyboard}"""
        assertEquals("/keyboard/index.html", DeftManifestParser.parse(withKeyboard("""{"page":"./keyboard/index.html"}""")).keyboard?.page)
        assertEquals(null, DeftManifestParser.parse(withKeyboard("null")).keyboard)
        assertEquals(null, DeftManifestParser.parse("""{"deft":1,"id":"kb","name":"Kb"}""").keyboard)
        fun error(raw: String) = runCatching { DeftManifestParser.parse(raw) }.exceptionOrNull()?.message.orEmpty()
        assertTrue(error(withKeyboard("\"./k.html\"")).contains("keyboard must be"))
        assertTrue(error(withKeyboard("""{}""")).contains("keyboard.page"))
        assertTrue(error(withKeyboard("""{"page":"../k.html"}""")).contains("keyboard.page"))
        assertTrue(error(withKeyboard("""{"page":"/_deft/k.html"}""")).contains("keyboard.page"))
        assertTrue(error(withKeyboard("""{"page":"./k.html"}""", profile = "canvas")).contains("profile must be myapp"))
    }
}
