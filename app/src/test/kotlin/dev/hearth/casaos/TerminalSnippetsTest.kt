package dev.hearth.casaos

import dev.hearth.casaos.data.DEFAULT_SNIPPETS
import dev.hearth.casaos.data.Snippet
import dev.hearth.casaos.data.moving
import dev.hearth.casaos.data.savedSnippets
import dev.hearth.casaos.data.saving
import dev.hearth.casaos.data.snippets
import dev.hearth.casaos.ui.terminal.ShellSession
import dev.hearth.casaos.ui.terminal.SshForm
import dev.hearth.casaos.ui.terminal.TerminalUiState
import dev.hearth.casaos.ui.terminal.nextSessionNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalSnippetsTest {

    // region snippets

    @Test fun `a snippet that runs presses Enter, one that doesn't leaves the line open`() {
        assertEquals("docker ps\r", Snippet("docker ps").keystrokes)
        assertEquals("docker restart ", Snippet("docker restart ", run = false).keystrokes)
    }

    @Test fun `each line of a longer snippet is entered, whatever line breaks it was written with`() {
        assertEquals("cd /DATA\rls -la\r", Snippet("cd /DATA\nls -la").keystrokes)
        assertEquals("cd /DATA\rls -la\r", Snippet("cd /DATA\r\nls -la\r\n\n").keystrokes)
        assertEquals("cd /DATA\rls ", Snippet("cd /DATA\rls ", run = false).keystrokes)
    }

    @Test fun `the button shows the name, or the command's first line without one`() {
        assertEquals("Restart a container", Snippet("docker restart ", name = " Restart a container ").label)
        assertEquals("df -h", Snippet("  df -h  ").label)
        assertEquals("cd /DATA", Snippet("cd /DATA\nls").label)
    }

    @Test fun `snippets are saved whatever characters they hold, and the defaults stand in until then`() {
        val odd = listOf(
            Snippet("echo \"quoted\" 'single' \\back ü ✓", name = "Odd, \"one\""),
            Snippet("docker restart ", run = false),
            Snippet("for i in 1 2; do\n  echo \$i\ndone"),
        )
        assertEquals(odd, snippets(savedSnippets(odd)))
        assertEquals(DEFAULT_SNIPPETS, snippets(null))
        assertEquals(DEFAULT_SNIPPETS, snippets("not json"))
        // Deleting them all is a choice too: nothing saved isn't the same as an empty list.
        assertEquals(emptyList<Snippet>(), snippets(savedSnippets(emptyList())))
    }

    @Test fun `the defaults include a container restart that waits for the container's name`() {
        val restart = DEFAULT_SNIPPETS.single { it.command.startsWith("docker restart") }
        assertFalse(restart.run)
        assertTrue(DEFAULT_SNIPPETS.map { it.command }.containsAll(listOf("docker ps", "df -h")))
        assertEquals("ids must be unique", DEFAULT_SNIPPETS.size, DEFAULT_SNIPPETS.map { it.id }.toSet().size)
    }

    @Test fun `saving changes the snippet with that id in place, or adds a new one at the end`() {
        val a = Snippet("a", id = "a")
        val b = Snippet("b", id = "b")
        assertEquals(listOf(a, b.copy(command = "b2")), listOf(a, b).saving(b.copy(command = "b2")))
        val c = Snippet("c", id = "c")
        assertEquals(listOf(a, b, c), listOf(a, b).saving(c))
    }

    @Test fun `moving a snippet stays within the row`() {
        val list = listOf("a", "b", "c").map { Snippet(it, id = it) }
        assertEquals(listOf("b", "a", "c"), list.moving("b", -1).map { it.id })
        assertEquals(listOf("a", "c", "b"), list.moving("b", 1).map { it.id })
        assertSame(list, list.moving("a", -1))
        assertSame(list, list.moving("c", 1))
        assertSame(list, list.moving("nope", 1))
    }

    // endregion

    // region sessions

    @Test fun `a new session takes the lowest number free, so a closed tab's number comes back`() {
        assertEquals(1, nextSessionNumber(emptyList()))
        assertEquals(3, nextSessionNumber(listOf(1, 2)))
        assertEquals(2, nextSessionNumber(listOf(1, 3)))
        assertEquals(1, nextSessionNumber(listOf(2, 3)))
    }

    @Test fun `the terminal shows what ended in the session on screen, not in the others`() {
        val form = SshForm(host = "casaos.local", username = "casa", password = "secret")
        val state = TerminalUiState(
            form = form,
            sessions = listOf(ShellSession(1), ShellSession(2, ended = "Connection lost")),
            current = 1,
        )
        assertTrue(state.open)
        assertNull(state.ended)
        assertEquals("Connection lost", state.copy(current = 2).ended)
        assertTrue(state.canAddSession)
        assertFalse(TerminalUiState(form = form).open)
        assertFalse("nothing to sign in with", state.copy(form = form.copy(password = "")).canAddSession)
        assertFalse(state.copy(sessions = (1..5).map(::ShellSession)).canAddSession)
    }

    // endregion
}
