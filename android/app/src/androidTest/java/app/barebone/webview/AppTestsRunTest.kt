package app.barebone.webview

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.barebone.agent.AgentTools
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** apps.test in a real WebView: *.test.js modules import the app's code and /_barebone/v1/test.js, the runner reports. */
@RunWith(AndroidJUnit4::class)
class AppTestsRunTest {
    private val slug = "bb-app-tests"
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir: File

    @Before
    fun setup() {
        dir = File(context.cacheDir, slug).apply {
            deleteRecursively()
            mkdirs()
        }
        File(dir, "lib").mkdirs()
        File(dir, "lib/codec.js").writeText(
            """
            import { call } from '/_barebone/v1/bridge.js';
            export const encode = (type, ttl) => new Uint8Array([1, type, ttl]);
            export const nick = async () => (await call('contacts.get', { id: 'ada' })).name;
            export function broken() { throw new Error('boom inside codec'); }
            """.trimIndent(),
        )
        File(dir, "lib/codec.test.js").writeText(
            """
            import { test, assert } from '/_barebone/v1/test.js';
            import { encode, nick, broken } from './codec.js';
            test('header ok', () => assert.bytes(encode(2, 7), '01 02 07'));
            test('header wrong', () => assert.bytes(encode(2, 7), '01 02 06'));
            test('deep equal', () => assert.equal({ a: [1, 2] }, { a: [1, 2] }));
            test('bridge mock', async () => assert.equal(await nick(), 'ada'));
            test('throws in app code', () => broken());
            test('hangs', () => new Promise(() => {}));
            """.trimIndent(),
        )
        File(dir, "bad.test.js").writeText("import { test } from '/_barebone/v1/test.js';\ntest('x', () => {\n")
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    @Test
    fun runsTestsAndReportsEachOutcome() {
        val out = run(listOf("bad.test.js", "lib/codec.test.js"), null)
        assertTrue(out, out.startsWith("apps.test $slug: FAIL, 3 passed, 3 failed (2 files)"))
        assertTrue(out, out.contains("ERROR bad.test.js did not load"))
        assertTrue(out, out.contains("FAIL lib/codec.test.js › header wrong: bytes differ at offset 2"))
        assertTrue(out, Regex("FAIL lib/codec\\.test\\.js › throws in app code: boom inside codec \\(.*lib/codec\\.js:4").containsMatchIn(out))
        assertTrue(out, out.contains("FAIL lib/codec.test.js › hangs: timed out after 3 s"))
        assertTrue(out, out.contains("PASS: header ok; deep equal; bridge mock"))
    }

    @Test
    fun nameFilterPicksTests() {
        val out = run(listOf("lib/codec.test.js"), "header ok")
        assertTrue(out, out.startsWith("apps.test $slug: PASS, 1 passed, 0 failed (1 file)"))
        assertFalse(out, out.contains("hangs"))
    }

    private fun run(files: List<String>, filter: String?): String {
        val mocks = VerifyScript.parseBridge(Json.parseToJsonElement("""{"contacts.get":{"name":"ada"}}"""))
        val out = runBlocking {
            AppVerifier.test(
                context,
                slug,
                dir,
                files,
                filter,
                bridgeConfig = VerifyScript.bridgeConfigJs(AgentTools.grantedMethods(emptyList()), mocks),
            )
        }
        Log.i("AppTestsRunTest", out)
        return out
    }
}
