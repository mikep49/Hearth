package dev.hearth.casaos

import dev.hearth.casaos.data.SharedFile
import dev.hearth.casaos.data.acceptsSharedLink
import dev.hearth.casaos.data.shareSummary
import dev.hearth.casaos.data.sharedTextName
import dev.hearth.casaos.data.uploadNames
import dev.hearth.casaos.shortcuts.LauncherShortcuts
import dev.hearth.casaos.shortcuts.tileLook
import dev.hearth.casaos.widget.StatsSnapshot
import dev.hearth.casaos.widget.WidgetStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ShareAndShortcutsTest {
    private val pkg = "dev.hearth.casaos"

    @Test
    fun `only other apps' content links are read`() {
        assertTrue(acceptsSharedLink("content", "media", pkg))
        assertTrue(acceptsSharedLink("CONTENT", "com.android.providers.downloads.documents", pkg))
        assertTrue(acceptsSharedLink("content", "10@media", pkg))
        // A file: link would have Hearth read whatever path it names, its own private files included.
        assertFalse(acceptsSharedLink("file", null, pkg))
        assertFalse(acceptsSharedLink("file", "", pkg))
        assertFalse(acceptsSharedLink("https", "example.com", pkg))
        assertFalse(acceptsSharedLink("content", null, pkg))
        // Hearth's own providers, in any user profile.
        assertFalse(acceptsSharedLink("content", "$pkg.files", pkg))
        assertFalse(acceptsSharedLink("content", "$pkg.documents", pkg))
        assertFalse(acceptsSharedLink("content", "0@$pkg.files", pkg))
        assertFalse(acceptsSharedLink("content", pkg, pkg))
        // A provider whose name only starts the same way isn't Hearth's.
        assertTrue(acceptsSharedLink("content", "${pkg}extra.files", pkg))
    }

    @Test
    fun `shared text is named after its subject, or when it was shared`() {
        val now = LocalDateTime.of(2026, 12, 10, 9, 5)
        assertEquals("Shared text 2026-12-10 09.05.txt", sharedTextName(null, now))
        assertEquals("Shared text 2026-12-10 09.05.txt", sharedTextName("  ", now))
        assertEquals("Shopping list.txt", sharedTextName("Shopping list", now))
        assertEquals("a b c.txt", sharedTextName("a/b\\c", now))
        assertEquals("Line one line two.txt", sharedTextName("Line one\nline two", now))
        // No hidden files, and nothing too long for a file name.
        assertEquals("env.txt", sharedTextName("..env", now))
        assertEquals("x".repeat(60) + ".txt", sharedTextName("x".repeat(200), now))
    }

    @Test
    fun `uploads keep both rather than replacing, among themselves too`() {
        assertEquals(
            listOf("a.jpg", "b (1).jpg", "a (1).jpg", "a (2).jpg"),
            uploadNames(listOf("a.jpg", "b.jpg", "a.jpg", "a.jpg"), taken = setOf("b.jpg")),
        )
        assertEquals(listOf("c.txt"), uploadNames(listOf("c.txt"), emptySet()))
    }

    @Test
    fun `the share screen sums up what was shared`() {
        val size: (Long) -> String = { "$it B" }
        assertEquals("IMG_1.jpg · 10 B", shareSummary(listOf(SharedFile("IMG_1.jpg", 10)), size))
        assertEquals("2 photos · 30 B", shareSummary(listOf(SharedFile("a.jpg", 10), SharedFile("b.HEIC", 20)), size))
        assertEquals("2 videos · 3 B", shareSummary(listOf(SharedFile("a.mp4", 1), SharedFile("b.mov", 2)), size))
        assertEquals("2 files · 3 B", shareSummary(listOf(SharedFile("a.jpg", 1), SharedFile("b.pdf", 2)), size))
        // An app that doesn't say how big a file is leaves the total out.
        assertEquals("2 photos", shareSummary(listOf(SharedFile("a.jpg", 1), SharedFile("b.jpg", -1)), size))
    }

    @Test
    fun `shortcut actions name their page`() {
        assertEquals(OpenPage.Terminal, LauncherShortcuts.pageOfAction("dev.hearth.casaos.action.OPEN_Terminal"))
        assertEquals(OpenPage.TaskManager, LauncherShortcuts.pageOfAction("dev.hearth.casaos.action.OPEN_TaskManager"))
        assertEquals(OpenPage.Home, LauncherShortcuts.pageOfAction("dev.hearth.casaos.action.OPEN_Home"))
        assertNull(LauncherShortcuts.pageOfAction("dev.hearth.casaos.action.OPEN_Nowhere"))
        assertNull(LauncherShortcuts.pageOfAction("android.intent.action.MAIN"))
        assertNull(LauncherShortcuts.pageOfAction(null))
    }

    private fun reading(cpu: Double, at: Long) = StatsSnapshot(
        baseUrl = "http://casa", cpuPercent = cpu, cpuCores = 4, memUsed = 1, memTotal = 2, memPercent = 50.0, sampledAtMs = at,
    )

    @Test
    fun `the tile shows online with the CPU load, or offline`() {
        val now = 1_000_000L
        val online = tileLook("casa", WidgetStats(reading(23.4, now - 2_000)), checked = true, now = now)
        assertEquals("casa", online.label)
        assertEquals("CPU 23%", online.subtitle)
        assertTrue(online.active)
        assertEquals("Online, CPU 23%", online.description)

        val offline = tileLook("casa", WidgetStats(reading(23.4, now - 600_000), error = "Can't reach"), checked = true, now = now)
        assertEquals("Offline", offline.subtitle)
        assertFalse(offline.active)

        val signedOut = tileLook(null, null, checked = false, now = now)
        assertEquals("Not signed in", signedOut.subtitle)
        assertFalse(signedOut.active)
    }

    @Test
    fun `until the server is read again, only a recent reading shows`() {
        val now = 1_000_000L
        // A reading from seconds ago, such as from the widget or Home, shows straight away.
        assertEquals("CPU 5%", tileLook("casa", WidgetStats(reading(5.0, now - 10_000)), checked = false, now = now).subtitle)
        // An old reading, or an old "offline", waits for the server.
        assertEquals("Checking…", tileLook("casa", WidgetStats(reading(5.0, now - 600_000)), checked = false, now = now).subtitle)
        assertEquals("Checking…", tileLook("casa", WidgetStats(error = "Can't reach"), checked = false, now = now).subtitle)
        assertEquals("Checking…", tileLook("casa", null, checked = false, now = now).subtitle)
        // Odd readings stay on the scale.
        assertEquals("CPU 100%", tileLook("casa", WidgetStats(reading(140.0, now)), checked = true, now = now).subtitle)
    }
}
