package dev.hearth.casaos

import dev.hearth.casaos.data.CasaException
import dev.hearth.casaos.data.FileEntry
import dev.hearth.casaos.data.FileIndex
import dev.hearth.casaos.data.FolderListing
import dev.hearth.casaos.data.SearchHits
import dev.hearth.casaos.data.renamed
import dev.hearth.casaos.data.searchFiles
import dev.hearth.casaos.data.walkFolders
import dev.hearth.casaos.data.without
import dev.hearth.casaos.data.withoutNested
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSearchTest {
    private fun dir(path: String) = FileEntry(path.substringAfterLast('/'), path, isDir = true, size = 0, modified = null)
    private fun file(path: String) = FileEntry(path.substringAfterLast('/'), path, isDir = false, size = 1, modified = null)

    private val tree = mapOf(
        "/DATA" to listOf(dir("/DATA/Media"), dir("/DATA/Locked"), file("/DATA/notes.txt")),
        "/DATA/Media" to listOf(dir("/DATA/Media/Movies"), file("/DATA/Media/cover.jpg")),
        "/DATA/Media/Movies" to listOf(file("/DATA/Media/Movies/Notes on Film.mkv")),
    )

    private suspend fun list(path: String): FolderListing =
        tree[path]?.let { FolderListing(path, it) } ?: throw CasaException.Server(403, "Permission denied")

    @Test fun `the walk finds everything below the root and skips folders it can't read`() = runTest {
        val index = walkFolders("/DATA", ::list)
        assertTrue(index.done)
        assertFalse(index.truncated)
        assertEquals(4, index.foldersScanned)
        assertEquals(
            setOf("/DATA/Media", "/DATA/Locked", "/DATA/notes.txt", "/DATA/Media/Movies", "/DATA/Media/cover.jpg", "/DATA/Media/Movies/Notes on Film.mkv"),
            index.entries.map { it.path }.toSet(),
        )
    }

    @Test fun `a lost session ends the walk`() = runTest {
        val result = runCatching { walkFolders("/DATA", { throw CasaException.Unauthorized() }) }
        assertTrue(result.exceptionOrNull() is CasaException.Unauthorized)
    }

    @Test fun `search ignores case, ranks by how well the name matches, and can skip the open folder`() = runTest {
        val index = walkFolders("/DATA", ::list)
        assertEquals(listOf("/DATA/notes.txt", "/DATA/Media/Movies/Notes on Film.mkv"), searchFiles(index.entries, "NOTES").entries.map { it.path })
        assertEquals(listOf("/DATA/Media/Movies/Notes on Film.mkv"), searchFiles(index.entries, "notes", skipDir = "/DATA").entries.map { it.path })
        assertEquals(0, searchFiles(index.entries, "  ").total)
        val limited = searchFiles(index.entries, "e", limit = 2)
        assertEquals(2, limited.entries.size)
        assertEquals(6, limited.total)
    }

    @Test fun `deletes and renames carry into the index, including folder contents`() = runTest {
        val index = walkFolders("/DATA", ::list)
        val renamed = index.renamed("/DATA/Media", "/DATA/Videos")
        assertTrue(renamed.entries.any { it.path == "/DATA/Videos/Movies/Notes on Film.mkv" })
        assertTrue(renamed.entries.any { it.path == "/DATA/Videos" && it.name == "Videos" })
        assertFalse(renamed.entries.any { it.path.startsWith("/DATA/Media") })

        val deleted = renamed.without(listOf("/DATA/Videos"))
        assertEquals(setOf("/DATA/Locked", "/DATA/notes.txt"), deleted.entries.map { it.path }.toSet())
    }

    @Test fun `a sibling with a similar name survives a delete`() {
        val index = FileIndex("/DATA", listOf(dir("/DATA/Media"), dir("/DATA/Media2"), file("/DATA/Media/a")), 1, done = true)
        assertEquals(listOf("/DATA/Media2"), index.without(listOf("/DATA/Media")).entries.map { it.path })
    }

    @Test fun `a selection drops items inside a folder that is selected too`() {
        val picked = listOf(dir("/DATA/Media"), file("/DATA/Media/cover.jpg"), dir("/DATA/Media/Movies"), file("/DATA/Media.txt"), file("/DATA/notes.txt"))
        assertEquals(listOf("/DATA/Media", "/DATA/Media.txt", "/DATA/notes.txt"), picked.withoutNested().map { it.path })
    }

    // The pre-optimisation versions, kept to check the faster ones give exactly the same answers.
    private fun oldWithout(entries: List<FileEntry>, paths: Collection<String>): List<FileEntry> {
        val prefixes = paths.map { it.trimEnd('/') + "/" }
        return entries.filter { e -> e.path !in paths && prefixes.none { e.path.startsWith(it) } }
    }

    private fun oldWithoutNested(entries: List<FileEntry>): List<FileEntry> {
        val folders = entries.filter { it.isDir }.map { it.path.trimEnd('/') + "/" }
        return entries.filter { e -> folders.none { e.path.startsWith(it) } }
    }

    private fun oldSearch(entries: List<FileEntry>, query: String, skipDir: String? = null, limit: Int = 300): SearchHits {
        val q = query.trim()
        if (q.isEmpty()) return SearchHits(emptyList(), 0)
        val skipPrefix = skipDir?.trimEnd('/')?.plus("/")
        val matches = entries.filter { e ->
            e.name.contains(q, ignoreCase = true) &&
                (skipPrefix == null || !(e.path.startsWith(skipPrefix) && '/' !in e.path.substring(skipPrefix.length)))
        }
        val ranked = matches.sortedWith(
            compareBy<FileEntry> {
                when {
                    it.name.equals(q, ignoreCase = true) -> 0
                    it.name.startsWith(q, ignoreCase = true) -> 1
                    else -> 2
                }
            }
                .thenByDescending { it.isDir }
                .thenBy { e -> e.path.count { it == '/' } }
                .thenBy { it.path.lowercase() },
        )
        return SearchHits(ranked.take(limit), matches.size)
    }

    private val odd = listOf(
        "/", "", "/DATA", "/DATA/", "/DATA//x", "/DATA/Media", "/DATA/Media/", "/DATA/Media2", "/DATA/Media/a",
        "/DATA/Media/a/b", "/DATA/Media.txt", "DATA/Media", "/data/media", "/DATA/Media//a", "/a", "/a/", "a",
    )
    private val oddEntries = odd.flatMap { listOf(dir(it), file(it)) }

    @Test fun `deleting from the index matches the old way for odd paths`() {
        val index = FileIndex("/", oddEntries, 1, done = true)
        for (a in odd) {
            assertEquals(a, oldWithout(oddEntries, listOf(a)), index.without(listOf(a)).entries)
            for (b in odd) assertEquals("$a, $b", oldWithout(oddEntries, listOf(a, b)), index.without(listOf(a, b)).entries)
        }
        assertEquals(index, index.without(emptyList()))
    }

    @Test fun `dropping nested items matches the old way for odd paths`() {
        assertEquals(oldWithoutNested(oddEntries), oddEntries.withoutNested())
        for (a in odd) for (b in odd) {
            val picked = listOf(dir(a), file(b), dir(b), file(a))
            assertEquals("$a, $b", oldWithoutNested(picked), picked.withoutNested())
        }
        val files = odd.map(::file)
        assertEquals(files, files.withoutNested())
        assertEquals(emptyList<FileEntry>(), emptyList<FileEntry>().withoutNested())
    }

    @Test fun `ranking matches the old full sort, including ties and limits`() {
        // Names repeat across folders and case, so every tie-break gets used, and equal keys keep their order.
        val names = listOf("Notes", "notes", "NOTES.txt", "my notes", "notes", "Notebook", "anotes", "x")
        val folders = listOf("/DATA", "/DATA/A", "/DATA/a", "/DATA/A/B", "/DATA/b", "/DATA/A/B/C")
        val entries = folders.flatMap { f -> names.flatMap { n -> listOf(file("$f/$n"), dir("$f/$n")) } } +
            listOf(file("/DATA/A/notes"), file("/DATA/A/notes"), dir("/DATA/a/Notes"))
        for (q in listOf("notes", "NOTE", "o", " not ", "x", "zzz", "")) for (skip in listOf(null, "/DATA", "/DATA/A/", "/")) {
            for (limit in listOf(0, 1, 2, 5, 17, 300, 1000)) {
                val old = oldSearch(entries, q, skip, limit)
                val new = searchFiles(entries, q, skip, limit)
                assertEquals("$q $skip $limit", old.total, new.total)
                // Compared by identity: the same entries, not just equal ones, in the same order.
                assertEquals("$q $skip $limit", old.entries.map { h -> entries.indexOfFirst { it === h } }, new.entries.map { h -> entries.indexOfFirst { it === h } })
            }
        }
    }

    @Test fun `search can leave out entries, counting only what's left`() {
        val entries = listOf(file("/DATA/.cache/notes"), file("/DATA/notes"), dir("/DATA/.notes"))
        val hits = searchFiles(entries, "notes", include = { !it.path.contains("/.") })
        assertEquals(listOf("/DATA/notes"), hits.entries.map { it.path })
        assertEquals(1, hits.total)
        assertEquals(searchFiles(entries.take(2), "notes"), searchFiles(entries, "notes", include = { it.isDir.not() }))
    }
}
