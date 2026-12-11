package dev.hearth.casaos.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * A command saved for the terminal, run with one tap. [run] presses Enter after it; without, the command is
 * only typed, to be finished first (a container's name after `docker restart `, say). [name] is optional:
 * the button shows the command itself when it's blank.
 */
@Serializable
data class Snippet(
    val command: String,
    val name: String = "",
    val run: Boolean = true,
    val id: String = UUID.randomUUID().toString(),
) {
    /** What the button says. */
    val label: String get() = name.trim().ifEmpty { command.trim().lineSequence().first() }

    /** What's typed into the shell: each line break as Enter, and Enter at the end if it [run]s. */
    val keystrokes: String
        get() {
            val lines = command.replace("\r\n", "\n").replace('\r', '\n').trimEnd('\n').replace('\n', '\r')
            return if (run) "$lines\r" else lines
        }
}

/** The longest command a snippet can hold: more than enough for a one-liner or a short script. */
const val SNIPPET_MAX_CHARS = 2000

/** What the terminal offers before the user changes anything. */
val DEFAULT_SNIPPETS = listOf(
    Snippet("docker ps", id = "default-docker-ps"),
    Snippet("df -h", id = "default-df"),
    Snippet("free -h", id = "default-free"),
    Snippet("docker restart ", name = "Restart a container", run = false, id = "default-docker-restart"),
)

private val snippetJson = Json { ignoreUnknownKeys = true }
private val snippetList = ListSerializer(Snippet.serializer())

internal fun savedSnippets(snippets: List<Snippet>): String = snippetJson.encodeToString(snippetList, snippets)

/** The saved snippets, or the defaults if none were ever saved (or the saved ones can't be read). */
internal fun snippets(saved: String?): List<Snippet> =
    saved?.let { runCatching { snippetJson.decodeFromString(snippetList, it) }.getOrNull() } ?: DEFAULT_SNIPPETS

/** [snippet] put in place of the one with its id, or added at the end if it's new. */
fun List<Snippet>.saving(snippet: Snippet): List<Snippet> =
    if (any { it.id == snippet.id }) map { if (it.id == snippet.id) snippet else it } else this + snippet

/** The list with [id] moved [by] places, staying within the list. */
fun List<Snippet>.moving(id: String, by: Int): List<Snippet> {
    val from = indexOfFirst { it.id == id }
    if (from < 0) return this
    val to = (from + by).coerceIn(0, lastIndex)
    if (to == from) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}
