package dev.hearth.casaos

import dev.hearth.casaos.data.LogLevel
import dev.hearth.casaos.data.appendLogTail
import dev.hearth.casaos.data.filterLogLines
import dev.hearth.casaos.data.logLevel
import dev.hearth.casaos.data.logLines
import dev.hearth.casaos.data.matchRanges
import dev.hearth.casaos.data.newestLinesWithin
import dev.hearth.casaos.data.timestampLength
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

    @Test fun `reads the level from common log formats`() {
        val error = LogLevel.Error
        val warn = LogLevel.Warn
        mapOf(
            "2024-12-10 09:00:00 ERROR Disk full" to error,
            "2024-12-10T09:00:00.123Z  WARN 1 --- [main] o.s.Boot : Slow start" to warn,
            "WARNING:root:Low memory" to warn,
            "2024/12/10 09:00:00 [error] 29#29: *1 connect() failed" to error,
            "[Warning] Aborted connection" to warn,
            "time=\"2024-12-10T09:00:00Z\" level=error msg=\"boom\"" to error,
            "{\"level\":\"warn\",\"msg\":\"slow\"}" to warn,
            "{\"level\":50,\"time\":1733821200000,\"msg\":\"boom\"}" to error,
            "{\"level\":40,\"msg\":\"slow\"}" to warn,
            "Error: ENOENT: no such file or directory" to error,
            "main.c:3:9: warning: unused variable" to warn,
            "FATAL: password authentication failed" to error,
            "[CRIT] out of space" to error,
            "panic: runtime error: index out of range" to error,
        ).forEach { (line, level) -> assertEquals(line, level, logLevel(line)) }
    }

    @Test fun `quiet levels and passing mentions of errors stay plain`() {
        listOf(
            "2024-12-10 09:00:00 INFO Retrying after ERROR from upstream",
            "{\"level\":30,\"msg\":\"error count reset\"}",
            "level=debug msg=\"warning suppressed\"",
            "Finished with 0 errors",
            "GET /error 200",
            "ERRORS is not a level",
            "Listening on port 8080",
            "",
        ).forEach { assertNull(it, logLevel(it)) }
    }

    @Test fun `only looks for a level near the start of a long line`() {
        assertNull(logLevel("x".repeat(400) + " ERROR"))
    }

    @Test fun `finds the timestamp at the start of a line`() {
        mapOf(
            "2024-12-10T09:00:00.123Z ERROR x" to "2024-12-10T09:00:00.123Z",
            "2024-12-10 09:00:00,123 - app - INFO - x" to "2024-12-10 09:00:00,123",
            "2024/12/10 09:00:00 [error] x" to "2024/12/10 09:00:00",
            "[2024-12-10 09:00:00 +0000] [1] [INFO] x" to "[2024-12-10 09:00:00 +0000]",
            "Dec 10 09:00:00 host sshd[1]: x" to "Dec 10 09:00:00",
            "09:00:00.123 x" to "09:00:00.123",
            "2024-12-10 x" to "2024-12-10",
        ).forEach { (line, stamp) -> assertEquals(line, stamp.length, timestampLength(line)) }
    }

    @Test fun `no timestamp unless the line starts with one`() {
        listOf("ERROR 2024-12-10 09:00:00 x", "12345678 x", "2024-12-10Tx", "1:2:3", "Listening on 0.0.0.0:80", "")
            .forEach { assertEquals(it, 0, timestampLength(it)) }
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
