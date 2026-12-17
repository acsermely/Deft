package app.barebone.workspace

import app.barebone.config.parseLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BarebonePathsTest {
    @Test
    fun acceptsNormalFiles() {
        assertEquals("main.js", BarebonePaths.parse("main.js").normalized)
        assertEquals("lib/store.js", BarebonePaths.parse("lib/store.js").normalized)
        assertEquals("license", BarebonePaths.parse("license").fileName)
    }

    @Test
    fun rejectsDotDot() {
        val err = runCatching { BarebonePaths.parse("../secret") }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException)
        assertTrue(err!!.message!!.contains("invalid path"))
    }

    @Test
    fun rejectsRuntimeDir() {
        val err = runCatching { BarebonePaths.parse("_barebone/v1/core.js") }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException)
        assertTrue(err!!.message!!.contains("runtime"))
    }

    @Test
    fun oldRuntimeDirIsAnOrdinaryFolder() {
        assertTrue(runCatching { BarebonePaths.parse("_fl/v1/core.js") }.isSuccess)
    }

    @Test
    fun rejectsUppercaseAndUnknownExt() {
        assertTrue(runCatching { BarebonePaths.parse("Main.js") }.exceptionOrNull() is IllegalArgumentException)
        val exe = runCatching { BarebonePaths.parse("payload.exe") }.exceptionOrNull()
        assertTrue(exe is IllegalArgumentException)
        assertTrue(exe!!.message!!.contains("disallowed"))
    }

    @Test
    fun wasmIsABinaryWithTheBinaryCap() {
        // A .wasm file is a binary asset and counts against the binary size cap.
        BarebonePaths.active = BarebonePaths.defaultLimits()
        val wasm = BarebonePaths.parse("lib/add.wasm")
        assertTrue(wasm.isBinary)
        assertEquals(BarebonePaths.MAX_BINARY_BYTES, wasm.maxBytes)
        BarebonePaths.requireContentSize(wasm, BarebonePaths.MAX_BINARY_BYTES)
        assertTrue(
            runCatching { BarebonePaths.requireContentSize(wasm, BarebonePaths.MAX_BINARY_BYTES + 1) }.exceptionOrNull()
                is IllegalArgumentException,
        )
    }

    @Test
    fun rejectsTooDeep() {
        val err = runCatching { BarebonePaths.parse("a/b/c/d/e/f/g.js") }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException)
        assertTrue(err!!.message!!.contains("deeper"))
    }

    @Test
    fun sizeCaps() {
        BarebonePaths.active = BarebonePaths.defaultLimits()
        val js = BarebonePaths.parse("main.js")
        BarebonePaths.requireContentSize(js, BarebonePaths.MAX_TEXT_BYTES)
        val over = runCatching { BarebonePaths.requireContentSize(js, BarebonePaths.MAX_TEXT_BYTES + 1) }.exceptionOrNull()
        assertTrue(over is IllegalArgumentException)
        val png = BarebonePaths.parse("icon.png")
        BarebonePaths.requireContentSize(png, BarebonePaths.MAX_BINARY_BYTES)
        assertTrue(
            runCatching { BarebonePaths.requireContentSize(png, BarebonePaths.MAX_BINARY_BYTES + 1) }.exceptionOrNull()
                is IllegalArgumentException,
        )
    }

    @Test
    fun clampsLimitsIntoTheShippedRange() {
        val low = BarebonePaths.clampLimits(1, 1, 1, 1)
        assertEquals(BarebonePaths.MAX_TEXT_BYTES, low.maxTextBytes)
        assertEquals(BarebonePaths.MIN_BINARY_BYTES, low.maxBinaryBytes)
        assertEquals(BarebonePaths.MAX_FILES, low.maxFiles)
        assertEquals(BarebonePaths.MIN_PACKAGE_BYTES, low.maxPackageBytes)
        val high = BarebonePaths.clampLimits(99_000_000, 300_000_000, 9_000, 2_000_000_000)
        assertEquals(BarebonePaths.TEXT_CEILING, high.maxTextBytes)
        assertEquals(BarebonePaths.BINARY_CEILING, high.maxBinaryBytes)
        assertEquals(BarebonePaths.FILES_CEILING, high.maxFiles)
        assertEquals(BarebonePaths.PACKAGE_CEILING, high.maxPackageBytes)
        // BareboneConfig reads the package cap with Toml.int, so the ceiling must fit an Int.
        assertTrue(BarebonePaths.PACKAGE_CEILING <= Int.MAX_VALUE)
    }

    @Test
    fun missingLimitKeysKeepDefaults() {
        val parsed = parseLimits(mapOf("max_text_bytes" to "1048576", "max_files" to "300"))
        assertEquals(1024L * 1024, parsed.maxTextBytes)
        assertEquals(300, parsed.maxFiles)
        assertEquals(BarebonePaths.MAX_BINARY_BYTES, parsed.maxBinaryBytes)
        assertEquals(BarebonePaths.HARD_PACKAGE_BYTES, parsed.maxPackageBytes)
    }

    @Test
    fun activeLimitIsWhatWritersEnforce() {
        val previous = BarebonePaths.active
        BarebonePaths.active = BarebonePaths.clampLimits(600 * 1024, BarebonePaths.MAX_BINARY_BYTES, 400, BarebonePaths.HARD_PACKAGE_BYTES)
        try {
            BarebonePaths.requireContentSize(BarebonePaths.parse("main.js"), 600L * 1024)
            val over = runCatching {
                BarebonePaths.requireContentSize(BarebonePaths.parse("main.js"), 600L * 1024 + 1)
            }.exceptionOrNull()
            assertTrue(over is IllegalArgumentException)
        } finally {
            BarebonePaths.active = previous
        }
    }
}
