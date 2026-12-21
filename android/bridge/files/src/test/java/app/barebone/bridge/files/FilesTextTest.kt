package app.barebone.bridge.files

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FilesTextTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun root(): File = tmp.root.canonicalFile
    private fun node(f: File, allowedRoot: File = root()) =
        FileNode(f) { it.path == allowedRoot.path || it.path.startsWith(allowedRoot.path + "/") }

    @Test fun editNeedsUniqueMatchUnlessReplaceAll() {
        assertTrue(FilesText.edit("a b a", "b", "c", false) is FilesText.Edit.Done)
        assertTrue(FilesText.edit("a b a", "a", "x", false) is FilesText.Edit.Fail)
        assertTrue(FilesText.edit("a b a", "z", "x", false) is FilesText.Edit.Fail)
        assertTrue(FilesText.edit("a", "", "x", true) is FilesText.Edit.Fail)
        val r = FilesText.edit("a b a", "a", "x", true) as FilesText.Edit.Done
        assertEquals("x b x", r.text)
        assertEquals(2, r.replacements)
        assertEquals("a  a", (FilesText.edit("a b a", "b", "", false) as FilesText.Edit.Done).text)
    }

    @Test fun rangedRead() {
        val text = "l1\nl2\nl3\nl4\n"
        val r = FilesText.range(text, 2, 2)
        assertEquals("l2\nl3\n", r.text)
        assertEquals(4, r.totalLines)
        assertTrue(r.truncated)
        val last = FilesText.range(text, 3, null)
        assertEquals("l3\nl4\n", last.text)
        assertFalse(last.truncated)
        assertEquals("", FilesText.range(text, 9, 2).text)
        assertEquals("l1\nl2", FilesText.range("l1\nl2", 1, 5).text)
    }

    private fun ranged(text: String, offset: Int, limit: Int?) =
        FilesText.readRange(text.toByteArray().inputStream(), offset, limit)!!

    @Test fun streamedRangeMatchesStringRange() {
        val texts = listOf("", "x", "x\n", "l1\nl2\nl3\nl4\n", "l1\nl2\nl3\nl4", "\n\nz", "\u00e9a\n\u00e9b")
        for (t in texts) for (o in 1..6) for (l in listOf(null, 1, 2, 10)) {
            val a = FilesText.range(t, o, l)
            val b = ranged(t, o, l)
            assertEquals("$t/$o/$l", a.text, String(b.bytes))
            assertEquals("$t/$o/$l", a.totalLines, b.totalLines)
            assertEquals("$t/$o/$l", a.truncated, b.truncated)
        }
    }

    @Test fun streamedRangeCrossesBufferBoundariesAndRejectsBadSlice() {
        val big = (1..40_000).joinToString("\n") { "line $it" } // far past one 64 KB chunk, no trailing newline
        val r = ranged(big, 39_999, 5)
        assertEquals("line 39999\nline 40000", String(r.bytes))
        assertEquals(40_000, r.totalLines)
        assertFalse(r.truncated)
        val mid = ranged(big, 30_000, 2)
        assertEquals("line 30000\nline 30001\n", String(mid.bytes))
        assertTrue(mid.truncated)
        val bad = byteArrayOf(97, 10, -1, 10, 98)
        assertNull(FilesText.readRange(bad.inputStream(), 2, 1))
        assertEquals("a\n", String(FilesText.readRange(bad.inputStream(), 1, 1)!!.bytes))
    }

    @Test fun globAndGrepSkipHiddenFoldersUnlessAsked() {
        File(root(), ".git").mkdirs(); File(root(), ".git/c.md").writeText("foo\n")
        File(root(), "node_modules/p").mkdirs(); File(root(), "node_modules/p/i.md").writeText("foo\n")
        File(root(), "src").mkdirs(); File(root(), "src/a.md").writeText("foo\n")
        File(root(), ".env.md").writeText("foo\n")
        assertEquals(2, FilesText.glob(node(root()), "**/*.md", 10).paths.size)
        assertEquals(4, FilesText.glob(node(root()), "**/*.md", 10, hidden = true).paths.size)
        assertEquals(2, grep(root(), "foo").matches.size)
        val o = FilesText.GrepOptions("foo", hidden = true)
        assertEquals(4, FilesText.grep(node(root()), o, FilesText.compile(o).first!!).matches.size)
        // the root itself is searched even when it is a hidden folder
        assertEquals(1, grep(File(root(), ".git"), "foo").matches.size)
    }

    @Test fun grepContextRingBufferAcrossEdges() {
        File(root(), "c.txt").writeText("a\nfoo\nb\nfoo\nc\nd\ne")
        val ms = grep(root(), "foo", ctx = 2).matches
        assertEquals(listOf("a"), ms[0].before)
        assertEquals(listOf("b", "foo"), ms[0].after)
        assertEquals(listOf("foo", "b"), ms[1].before)
        assertEquals(listOf("c", "d"), ms[1].after)
        assertEquals(4, ms[1].line)
        // last line without a newline, and context after a capped result still completes
        File(root(), "c.txt").writeText("x\nfoo\ny\nfoo\nz\n")
        val capped = grep(root(), "foo", max = 1, ctx = 2)
        assertEquals(1, capped.matches.size)
        assertEquals(listOf("y", "foo"), capped.matches[0].after)
        assertTrue(capped.truncated)
        File(root(), "c.txt").writeText("bar\nfoo")
        assertEquals(2, grep(root(), "foo").matches[0].line)
    }

    @Test fun grepSkipsFileWhoseLaterBytesAreNotUtf8() {
        File(root(), "m.txt").writeBytes("foo\n".toByteArray() + byteArrayOf(-1, 10))
        assertEquals(0, grep(root(), "foo").matches.size)
    }

    @Test fun globMatches() {
        assertTrue(FilesText.globRegex("*.md").matches("a/b/c.md"))
        assertTrue(FilesText.globRegex("*.md").matches("c.md"))
        assertFalse(FilesText.globRegex("*.md").matches("c.mdx"))
        assertTrue(FilesText.globRegex("**/*.md").matches("c.md"))
        assertTrue(FilesText.globRegex("**/*.md").matches("a/b/c.md"))
        assertFalse(FilesText.globRegex("src/*.kt").matches("src/a/b.kt"))
        assertTrue(FilesText.globRegex("src/**/*.kt").matches("src/a/b.kt"))
        assertTrue(FilesText.globRegex("*.{md,txt}").matches("x.txt"))
        assertTrue(FilesText.globRegex("a?.md").matches("ab.md"))
    }

    @Test fun globIsNewestFirstAndCapped() {
        val a = File(root(), "old.md").apply { writeText("x"); setLastModified(1_000_000) }
        val b = File(root(), "sub/new.md").apply { parentFile.mkdirs(); writeText("x"); setLastModified(9_000_000) }
        File(root(), "skip.txt").writeText("x")
        val r = FilesText.glob(node(root()), "**/*.md", 10)
        assertEquals(listOf(b.path, a.path), r.paths)
        assertFalse(r.truncated)
        val capped = FilesText.glob(node(root()), "*.md", 1)
        assertEquals(listOf(b.path), capped.paths)
        assertTrue(capped.truncated)
    }

    private fun grep(dir: File, pattern: String, regex: Boolean = true, ic: Boolean = false, glob: String? = null, max: Int = 200, ctx: Int = 0, allowed: File = root()): FilesText.GrepResult {
        val o = FilesText.GrepOptions(pattern, regex, ic, glob, max, ctx)
        val (re, err) = FilesText.compile(o)
        assertNotNull(err, re)
        return FilesText.grep(node(dir, allowed), o, re!!)
    }

    @Test fun grepFindsLinesWithContextAndFilters() {
        File(root(), "a.md").writeText("one\nTwo foo\nthree\nfour\n")
        File(root(), "d").mkdirs()
        File(root(), "d/b.txt").writeText("foo bar\n")
        val r = grep(root(), "foo", ctx = 1)
        assertEquals(2, r.matches.size)
        val m = r.matches.first { it.path.endsWith("a.md") }
        assertEquals(2, m.line)
        assertEquals(listOf("one"), m.before)
        assertEquals(listOf("three"), m.after)
        assertEquals(1, grep(root(), "foo", glob = "*.md").matches.size)
        assertEquals(0, grep(root(), "FOO").matches.size)
        assertEquals(2, grep(root(), "FOO", ic = true).matches.size)
        assertEquals(0, grep(root(), "o.*o", regex = false).matches.size)
        val capped = grep(root(), "o", max = 1)
        assertEquals(1, capped.matches.size)
        assertTrue(capped.truncated)
    }

    @Test fun grepSkipsBinaryAndHugeFiles() {
        File(root(), "bin").writeBytes(byteArrayOf(102, 111, 111, 0, 1))
        File(root(), "big.txt").writeBytes(ByteArray(FilesText.GREP_FILE_MAX + 1) { 'a'.code.toByte() })
        assertEquals(0, grep(root(), "foo").matches.size)
        assertEquals(0, grep(root(), "a{3}").matches.size)
    }

    @Test fun catastrophicRegexEndsWithTruncated() {
        File(root(), "x.txt").writeText("a".repeat(60) + "!\n")
        val t0 = System.currentTimeMillis()
        grep(root(), "(a+)+$")
        assertTrue(System.currentTimeMillis() - t0 < 5_000)
        assertNull(FilesText.compile(FilesText.GrepOptions("(")).first)
        assertNull(FilesText.compile(FilesText.GrepOptions("a".repeat(2000))).first)
        assertNull(FilesText.compile(FilesText.GrepOptions("")).first)
    }

    @Test fun walkNeverLeavesRootThroughSymlinks() {
        val outside = tmp.newFolder("outside").canonicalFile
        File(outside, "secret.txt").writeText("foo secret\n")
        val inside = tmp.newFolder("granted").canonicalFile
        File(inside, "ok.txt").writeText("foo ok\n")
        java.nio.file.Files.createSymbolicLink(File(inside, "link").toPath(), outside.toPath())
        java.nio.file.Files.createSymbolicLink(File(inside, "flink.txt").toPath(), File(outside, "secret.txt").toPath())
        val r = grep(inside, "foo", allowed = inside)
        assertEquals(listOf(File(inside, "ok.txt").path), r.matches.map { it.path })
        val g = FilesText.glob(node(inside, inside), "**/*.txt", 10)
        assertEquals(listOf(File(inside, "ok.txt").path), g.paths)
    }

    @Test fun writeAtomicReplacesContent() {
        val f = File(root(), "e.txt").apply { writeText("old") }
        FilesText.writeAtomic(f, "new".toByteArray())
        assertEquals("new", f.readText())
        assertEquals(listOf("e.txt"), root().list()!!.toList())
    }
}
