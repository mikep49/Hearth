package dev.hearth.casaos

import dev.hearth.casaos.data.appendLogTail
import dev.hearth.casaos.data.filterLogLines
import dev.hearth.casaos.data.logLines
import dev.hearth.casaos.data.matchRanges
import dev.hearth.casaos.data.newestLinesWithin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AppLogsTest {
    @Test fun `splits lines and drops the empty one after the last newline`() {
        assertEquals(listOf("one", "two", "", "three"), logLines("one\r\ntwo\n\nthree\n"))
        assertEquals(emptyList<String>(), logLines(""))
        assertEquals(listOf("no newline"), logLines("no newline"))
    }

    @Test fun `strips terminal color and title codes`() {
        val text = "\u001B[0;32mINFO\u001B[0m ready\n\u001B]0;title\u0007\u001B[2Kdone\n"
        assertEquals(listOf("INFO ready", "done"), logLines(text))
    }

    @Test fun `filter ignores case and a blank query keeps everything`() {
        val lines = listOf("Starting server", "ERROR: disk full", "error again", "ok")
        assertEquals(listOf("ERROR: disk full", "error again"), filterLogLines(lines, " Error "))
        assertEquals(lines, filterLogLines(lines, "  "))
    }

    @Test fun `finds every match without overlapping`() {
        assertEquals(listOf(0..1, 4..5), matchRanges("abxxAB", "ab"))
        assertEquals(listOf(0..1, 2..3), matchRanges("aaaa", "aa"))
        assertEquals(emptyList<IntRange>(), matchRanges("abc", ""))
    }

    @Test fun `keeps the newest lines that fit`() {
        val lines = listOf("aaaa", "bbbb", "cccc")
        assertEquals("aaaa\nbbbb\ncccc" to 3, newestLinesWithin(lines, 100))
        // Each line costs its length plus a newline.
        assertEquals("bbbb\ncccc" to 2, newestLinesWithin(lines, 10))
        assertEquals("" to 0, newestLinesWithin(lines, 3))
    }

    @Test fun `a live tail adds only the lines that are new`() {
        val shown = (1..10).map { "line $it" }
        val tail = (7..13).map { "line $it" }
        assertEquals((1..13).map { "line $it" }, appendLogTail(shown, tail, requested = 7, max = 100))
    }

    @Test fun `a live tail with nothing new keeps the same list`() {
        val shown = (1..10).map { "line $it" }
        assertSame(shown, appendLogTail(shown, shown.takeLast(4), requested = 4, max = 100))
    }

    @Test fun `a live tail drops the oldest lines past the limit`() {
        val shown = (1..10).map { "line $it" }
        val tail = (9..12).map { "line $it" }
        assertEquals((3..12).map { "line $it" }, appendLogTail(shown, tail, requested = 4, max = 10))
    }

    @Test fun `a short tail is the whole log`() {
        val shown = listOf("old a", "old b", "old c")
        assertEquals(listOf("new"), appendLogTail(shown, listOf("new"), requested = 4, max = 100))
    }

    @Test fun `a tail that barely lines up asks for a whole load`() {
        val shown = (1..10).map { "line $it" }
        // Only one of four overlaps: more came in than the tail could show reliably.
        assertNull(appendLogTail(shown, listOf("line 10", "x", "y", "z"), requested = 4, max = 100))
        assertNull(appendLogTail(shown, listOf("a", "b", "c", "d"), requested = 4, max = 100))
    }

    @Test fun `repeated lines take the longest overlap rather than adding copies`() {
        val shown = listOf("start", "ping", "ping", "ping")
        assertSame(shown, appendLogTail(shown, listOf("ping", "ping", "ping"), requested = 3, max = 100))
        assertEquals(shown + "pong", appendLogTail(shown, listOf("ping", "ping", "pong"), requested = 3, max = 100))
    }
}
