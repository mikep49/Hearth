package dev.hearth.casaos.data

/** How far back the logs page reaches. Bigger means more to download on every refresh. */
enum class LogHistory(val lines: Int, val label: String) {
    Short(500, "Last 500 lines"),
    Medium(2_000, "Last 2,000 lines"),
    Long(10_000, "Last 10,000 lines"),
}

// Terminal color and cursor codes, which many containers print. They show up as junk like "[0;32m" otherwise.
private val ansi = Regex("""\u001B(?:\[[0-?]*[ -/]*[@-~]|][^\u0007\u001B]*(?:\u0007|\u001B\\)|[@-Z\\-_])""")

/** Splits a log into lines without terminal codes, carriage returns or the empty line after the last newline. */
fun logLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val lines = text.replace(ansi, "").split('\n').map { it.removeSuffix("\r") }
    return if (lines.last().isEmpty()) lines.dropLast(1) else lines
}

/** How a log line stands out: [Error] lines are drawn red, [Warn] amber. */
enum class LogLevel { Error, Warn }

private const val LEVELS = "emerg(?:ency)?|alert|crit(?:ical)?|fatal|panic|severe|error|err|warn(?:ing)?|wrn|" +
    "info|inf|notice|debug|dbg|trace|trc|verbose"

/**
 * The ways a level shows up in common log formats. Lower case "error" alone is too often part of the message
 * ("0 errors", "GET /error"), so it only counts in brackets, as a field or before a colon.
 */
private val levelPattern = Regex(
    // Upper case on its own: "2024-12-10 09:00:00 ERROR …", "WARNING:root:…".
    """\b(${LEVELS.uppercase()})\b""" +
        // Any case in brackets: "[error]", "[Warning]".
        """|\[\s*((?i:$LEVELS))\s*]""" +
        // Any case as a field: "level=error", "level":"warn", "severity: Error".
        """|(?i:\b(?:level|lvl|severity))"?\s*[=:]\s*"?((?i:$LEVELS))\b""" +
        // Pino and Bunyan's numbers: 40 is warn, 50 error, 60 fatal.
        """|"level"\s*:\s*([1-6]0)\b""" +
        // Any case before a colon: "Error: …", "main.c:3: warning: …".
        """|\b((?i:$LEVELS)):""",
)

/** Levels further along a long line are usually part of the message, and aren't worth the search. */
private const val LEVEL_SEARCH_CHARS = 300

/**
 * The level of [line], from the first level it names: null for info, debug and lines that name none, so a
 * line like "INFO retrying after error" isn't taken for an error.
 */
fun logLevel(line: String): LogLevel? {
    val match = levelPattern.find(line.subSequence(0, minOf(line.length, LEVEL_SEARCH_CHARS))) ?: return null
    val word = match.groupValues.drop(1).first { it.isNotEmpty() }.lowercase()
    return when {
        word == "40" || word == "wrn" || word.startsWith("warn") -> LogLevel.Warn
        word == "50" || word == "60" -> LogLevel.Error
        word.first().isDigit() || word in quietLevels -> null
        else -> LogLevel.Error
    }
}

private val quietLevels = setOf("info", "inf", "notice", "debug", "dbg", "trace", "trc", "verbose")

/**
 * A timestamp at the start of a line, in brackets or not: "2024-12-10T09:00:00.123Z", "2024/12/10 09:00:00",
 * "Dec 10 09:00:00" (syslog) or a bare "09:00:00.123".
 */
private val leadingTimestamp = Regex(
    """^\[?(?:""" +
        """\d{4}[-/.]\d{2}[-/.]\d{2}(?:[T ]\d{1,2}:\d{2}(?::\d{2})?(?:[.,]\d+)?(?:Z| ?[+-]\d{2}:?\d{2}| UTC)?)?""" +
        """|[A-Z][a-z]{2} +\d{1,2} \d{2}:\d{2}:\d{2}""" +
        """|\d{1,2}:\d{2}:\d{2}(?:[.,]\d+)?""" +
        """)]?(?=$|\W)""",
)

/** How many characters of [line] its leading timestamp takes up, or 0 when it doesn't start with one. */
fun timestampLength(line: String): Int = leadingTimestamp.find(line)?.value?.length ?: 0

/** The lines containing [query], ignoring case; all of them when it's blank. */
fun filterLogLines(lines: List<String>, query: String): List<String> {
    val q = query.trim()
    return if (q.isEmpty()) lines else lines.filter { it.contains(q, ignoreCase = true) }
}

/** Where [query] appears in [line], ignoring case, as start..end-exclusive pairs. */
fun matchRanges(line: String, query: String): List<IntRange> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    val out = ArrayList<IntRange>()
    var from = 0
    while (true) {
        val i = line.indexOf(q, from, ignoreCase = true)
        if (i < 0) break
        out += i until i + q.length
        from = i + q.length
    }
    return out
}

/**
 * The newest lines that fit in [maxChars], joined with newlines, and how many made it. The clipboard goes
 * through a size-limited channel, so a very long log is cut from the top rather than failing to copy.
 */
fun newestLinesWithin(lines: List<String>, maxChars: Int): Pair<String, Int> {
    var total = 0
    var start = lines.size
    while (start > 0) {
        val next = total + lines[start - 1].length + 1
        if (next > maxChars) break
        total = next
        start--
    }
    val kept = lines.subList(start, lines.size)
    return kept.joinToString("\n") to kept.size
}

/**
 * [shown] with the new lines from [tail] added at the end, for live updates that fetch only the last
 * [requested] lines. The start of [tail] has to line up with the end of [shown]; the longest such overlap is
 * taken, so a log that repeats itself exactly can lose a repeat, but never gains a copy. Keeps at most [max]
 * lines, dropping the oldest. Returns [shown] itself when nothing is new, so the page doesn't redraw.
 *
 * Null when [tail] doesn't overlap at least half of itself with [shown]: more came in than it holds, the
 * container was recreated, or (for an app with several containers) their lines came back interleaved
 * differently. The caller then loads the whole log again.
 */
fun appendLogTail(shown: List<String>, tail: List<String>, requested: Int, max: Int): List<String>? {
    // Fewer lines than asked for: that's the whole log.
    if (tail.size < requested) return if (tail == shown) shown else tail
    val most = minOf(shown.size, tail.size)
    val least = (tail.size + 1) / 2
    for (k in most downTo least) {
        if (shown.subList(shown.size - k, shown.size) != tail.subList(0, k)) continue
        if (k == tail.size) return shown
        val merged = ArrayList<String>(shown.size + tail.size - k).apply {
            addAll(shown)
            addAll(tail.subList(k, tail.size))
        }
        return if (merged.size > max) merged.takeLast(max) else merged
    }
    return null
}
