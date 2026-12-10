package dev.hearth.casaos

import dev.hearth.casaos.data.TrashItem
import dev.hearth.casaos.data.trashedItems
import org.junit.Assert.assertEquals
import org.junit.Test

class TrashTest {
    private fun item(name: String, path: String, at: String, trash: String = "/DATA") = TrashItem(trash, name, path, at)

    @Test fun `a path is found as the newest item deleted from it`() {
        val trash = listOf(
            item("a.jpg.2", "/DATA/Photos/a.jpg", "2026-12-10T10:05:00"),
            item("b", "/DATA/b", "2026-12-10T10:05:00"),
            item("a.jpg", "/DATA/Photos/a.jpg", "2026-12-10T09:00:00"), // deleted from there before
        )
        assertEquals(listOf(trash[0], trash[1]), trashedItems(trash, listOf("/DATA/Photos/a.jpg", "/DATA/b")))
    }

    @Test fun `a path the server spelled another way is found by name among what went with it`() {
        // /DATA/Media is a link to /mnt/disk2/Media, and the trash names the real path.
        val trash = listOf(
            item("x.mkv", "/mnt/disk2/Media/x.mkv", "2026-12-10T10:05:00", trash = "/mnt/disk2"),
            item("notes.txt", "/DATA/notes.txt", "2026-12-10T10:05:00"),
            item("y.mkv", "/mnt/disk2/Old/y.mkv", "2026-12-10T08:00:00", trash = "/mnt/disk2"),
        )
        assertEquals(listOf(trash[1], trash[0]), trashedItems(trash, listOf("/DATA/notes.txt", "/DATA/Media/x.mkv")))
        // Not something else of that name deleted at another time.
        assertEquals(listOf(trash[1]), trashedItems(trash, listOf("/DATA/notes.txt", "/DATA/Media/y.mkv")))
    }

    @Test fun `with no exact match, only the newest delete is looked at`() {
        val trash = listOf(
            item("x.mkv", "/mnt/disk2/Media/x.mkv", "2026-12-10T10:05:00", trash = "/mnt/disk2"),
            item("y.mkv", "/mnt/disk2/Media/y.mkv", "2026-12-10T09:00:00", trash = "/mnt/disk2"),
        )
        assertEquals(listOf(trash[0]), trashedItems(trash, listOf("/DATA/Media/x.mkv", "/DATA/Media/y.mkv")))
    }

    @Test fun `two items of one name are each found once`() {
        val trash = listOf(
            item("a.txt.2", "/mnt/disk2/b/a.txt", "2026-12-10T10:05:00", trash = "/mnt/disk2"),
            item("a.txt", "/mnt/disk2/a/a.txt", "2026-12-10T10:05:00", trash = "/mnt/disk2"),
        )
        assertEquals(2, trashedItems(trash, listOf("/DATA/x/a/a.txt", "/DATA/x/b/a.txt")).toSet().size)
    }

    @Test fun `an empty trash finds nothing`() {
        assertEquals(emptyList<TrashItem>(), trashedItems(emptyList(), listOf("/DATA/a")))
    }
}
