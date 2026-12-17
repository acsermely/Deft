package app.barebone.registry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of BareboneManifestTest about capabilities only the full build has. */
class BareboneManifestFullTest {
    // Manifest keyboard {page}.
    @Test
    fun parsesKeyboard() {
        fun withKeyboard(keyboard: String, profile: String = "myapp") =
            """{"barebone":1,"id":"kb","name":"Kb","profile":"$profile","keyboard":$keyboard}"""
        assertEquals("/keyboard/index.html", BareboneManifestParser.parse(withKeyboard("""{"page":"./keyboard/index.html"}""")).keyboard?.page)
        assertEquals(null, BareboneManifestParser.parse(withKeyboard("null")).keyboard)
        assertEquals(null, BareboneManifestParser.parse("""{"barebone":1,"id":"kb","name":"Kb"}""").keyboard)
        fun error(raw: String) = runCatching { BareboneManifestParser.parse(raw) }.exceptionOrNull()?.message.orEmpty()
        assertTrue(error(withKeyboard("\"./k.html\"")).contains("keyboard must be"))
        assertTrue(error(withKeyboard("""{}""")).contains("keyboard.page"))
        assertTrue(error(withKeyboard("""{"page":"../k.html"}""")).contains("keyboard.page"))
        assertTrue(error(withKeyboard("""{"page":"/_barebone/k.html"}""")).contains("keyboard.page"))
        assertTrue(error(withKeyboard("""{"page":"./k.html"}""", profile = "canvas")).contains("profile must be myapp"))
    }
}
