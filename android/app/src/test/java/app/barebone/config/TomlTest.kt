package app.barebone.config

import org.junit.Assert.assertEquals
import org.junit.Test

class TomlTest {
    @Test
    fun textComesBackAsItWasWritten() {
        for (value in listOf("plain", "a \"quoted\" word", "back\\slash", "C:\\new", "with # sign")) {
            assertEquals(value, Toml.parse(Toml.encode(listOf("k" to value)))["k"])
        }
    }
}
