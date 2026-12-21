package app.barebone.bridge.develop

/** A small line diff (unified format) for the staged-changes list and the Apply screen. Pure. */
object DevelopDiff {
    const val MAX_LINES = 2000
    const val MAX_CHARS = 20_000

    class Result(val text: String, val added: Int, val removed: Int)

    /** Diff of [before] to [after] (null: the file is absent), with [context] lines around each change, cut at [MAX_CHARS]. */
    fun unified(path: String, before: String?, after: String?, context: Int = 3): Result {
        val a = lines(before)
        val b = lines(after)
        val ops = if (a.size > MAX_LINES || b.size > MAX_LINES) replaceAll(a, b) else lcsOps(a, b)
        val added = ops.count { it.kind == '+' }
        val removed = ops.count { it.kind == '-' }
        val header = buildString {
            append("--- ").append(if (before == null) "/dev/null" else "a/$path").append('\n')
            append("+++ ").append(if (after == null) "/dev/null" else "b/$path").append('\n')
        }
        val body = hunks(ops, context)
        val text = header + body
        return Result(if (text.length > MAX_CHARS) text.take(MAX_CHARS) + "\n... diff cut" else text, added, removed)
    }

    private class Op(val kind: Char, val text: String)

    private fun lines(s: String?): List<String> {
        if (s == null || s.isEmpty()) return emptyList()
        val parts = s.split('\n')
        return if (s.endsWith('\n')) parts.dropLast(1) else parts
    }

    private fun replaceAll(a: List<String>, b: List<String>): List<Op> = a.map { Op('-', it) } + b.map { Op('+', it) }

    private fun lcsOps(a: List<String>, b: List<String>): List<Op> {
        var head = 0
        while (head < a.size && head < b.size && a[head] == b[head]) head++
        var tail = 0
        while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
        val am = a.subList(head, a.size - tail)
        val bm = b.subList(head, b.size - tail)
        val n = am.size
        val m = bm.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            dp[i][j] = if (am[i] == bm[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        val out = ArrayList<Op>()
        for (k in 0 until head) out += Op(' ', a[k])
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                am[i] == bm[j] -> { out += Op(' ', am[i]); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { out += Op('-', am[i]); i++ }
                else -> { out += Op('+', bm[j]); j++ }
            }
        }
        while (i < n) out += Op('-', am[i++])
        while (j < m) out += Op('+', bm[j++])
        for (k in a.size - tail until a.size) out += Op(' ', a[k])
        return out
    }

    private fun hunks(ops: List<Op>, context: Int): String {
        val changed = ops.indices.filter { ops[it].kind != ' ' }
        if (changed.isEmpty()) return ""
        val sb = StringBuilder()
        var idx = 0
        while (idx < changed.size) {
            var start = maxOf(0, changed[idx] - context)
            var end = minOf(ops.size - 1, changed[idx] + context)
            var next = idx + 1
            while (next < changed.size && changed[next] - context <= end + 1) {
                end = minOf(ops.size - 1, changed[next] + context)
                next++
            }
            // Line numbers of the hunk's first lines in each file.
            var aLine = 1
            var bLine = 1
            for (k in 0 until start) {
                if (ops[k].kind != '+') aLine++
                if (ops[k].kind != '-') bLine++
            }
            val slice = ops.subList(start, end + 1)
            sb.append("@@ -").append(aLine).append(',').append(slice.count { it.kind != '+' })
                .append(" +").append(bLine).append(',').append(slice.count { it.kind != '-' }).append(" @@\n")
            for (op in slice) sb.append(op.kind).append(op.text).append('\n')
            idx = next
        }
        return sb.toString()
    }
}
