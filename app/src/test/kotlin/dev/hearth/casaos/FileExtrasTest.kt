package dev.hearth.casaos

import dev.hearth.casaos.data.EDIT_MAX_BYTES
import dev.hearth.casaos.data.FileEntry
import dev.hearth.casaos.data.NotEditable
import dev.hearth.casaos.data.OperationStep
import dev.hearth.casaos.data.OperationTracker
import dev.hearth.casaos.data.ServerOperation
import dev.hearth.casaos.data.canEdit
import dev.hearth.casaos.data.editableText
import dev.hearth.casaos.data.moved
import dev.hearth.casaos.data.parseFileOperations
import dev.hearth.casaos.data.paths
import dev.hearth.casaos.data.savedPaths
import dev.hearth.casaos.data.visited
import dev.hearth.casaos.data.withoutWithin
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FileExtrasTest {

    // region pinned and recent folders

    @Test fun `a folder opened goes first, once, and the oldest drop off`() {
        val recent = (1..8).map { "/DATA/$it" }
        assertEquals(listOf("/DATA/5") + recent.filter { it != "/DATA/5" }, recent.visited("/DATA/5"))
        val next = recent.visited("/DATA/new")
        assertEquals(8, next.size)
        assertEquals("/DATA/new", next.first())
        assertFalse("/DATA/8" in next)
    }

    @Test fun `renaming or moving a folder carries the folders inside it along, and no others`() {
        val places = listOf("/DATA/Media", "/DATA/Media/Movies", "/DATA/Media2", "/DATA/Other")
        assertEquals(
            listOf("/DATA/Films", "/DATA/Films/Movies", "/DATA/Media2", "/DATA/Other"),
            places.moved("/DATA/Media", "/DATA/Films"),
        )
        // Landing on a folder already listed keeps one of them.
        assertEquals(listOf("/DATA/Other", "/DATA/Media2"), listOf("/DATA/Media", "/DATA/Media2", "/DATA/Other").moved("/DATA/Media", "/DATA/Other"))
    }

    @Test fun `deleting a folder forgets it and what was inside it`() {
        val places = listOf("/DATA/Media", "/DATA/Media/Movies", "/DATA/Media2")
        assertEquals(listOf("/DATA/Media2"), places.withoutWithin(listOf("/DATA/Media/")))
    }

    @Test fun `paths are saved whatever characters they hold`() {
        val odd = listOf("/DATA/a,b", "/DATA/\"quoted\"", "/DATA/ünïcode ✓", "/DATA/back\\slash")
        assertEquals(odd, paths(savedPaths(odd)))
        assertEquals(emptyList<String>(), paths(null))
        assertEquals(emptyList<String>(), paths("not json"))
    }

    // endregion

    // region copy and move progress

    private fun frame(vararg ops: String): String {
        val report = """{"data":[${ops.joinToString(",")}],"state":"NORMAL"}"""
        return """{"sourceID":"casaos","name":"casaos:file:operate","properties":{"file_operate":${JsonPrimitive(report)}}}"""
    }

    private fun op(id: String, type: String, to: String, done: Long, total: Long, status: String, finished: Boolean = false, error: String? = null) =
        """{"id":"$id","type":"$type","to":"$to","processed_size":$done,"total_size":$total,"finished":$finished,"status":"$status"""" +
            (error?.let { ""","error":"$it"""" } ?: "") + "}"

    @Test fun `reports are read from the message bus's events`() {
        assertEquals(
            listOf(
                ServerOperation("a", "copy", "/DATA/X", 0, 100, false, "STARTING"),
                ServerOperation("b", "move", "/DATA/Y", 50, 50, true, "FAILED", error = "no_space"),
            ),
            parseFileOperations(frame(op("a", "copy", "/DATA/X", 0, 100, "STARTING"), op("b", "move", "/DATA/Y", 50, 50, "FAILED", finished = true, error = "no_space"))),
        )
        // Nothing queued: CasaOS sends an empty list.
        assertEquals(emptyList<ServerOperation>(), parseFileOperations(frame()))
        assertNull(parseFileOperations("""{"name":"casaos:system:utilization","properties":{}}"""))
        assertNull(parseFileOperations("garbage"))
    }

    private fun operation(id: String, type: String, to: String, done: Long, total: Long, status: String = "PROCESSING", finished: Boolean = false) =
        ServerOperation(id, type, to, done, total, finished, status)

    @Test fun `a paste is followed from queued to done`() {
        val t = OperationTracker(move = false, to = "/DATA/Media/")
        // Someone else's move into the same folder, and a copy elsewhere, aren't it.
        val others = listOf(operation("m", "move", "/DATA/Media", 1, 2), operation("o", "copy", "/DATA/Other", 1, 2))
        assertEquals(OperationStep.Waiting, t.next(others))
        assertEquals(OperationStep.Running(null), t.next(others + operation("c", "copy", "/DATA/Media", 0, 0, "STARTING")))
        assertEquals(OperationStep.Running(0.25f), t.next(listOf(operation("c", "copy", "/DATA/Media", 25, 100))))
        assertEquals(OperationStep.Done, t.next(listOf(operation("c", "copy", "/DATA/Media", 100, 100, "FINISHED", finished = true))))
    }

    @Test fun `a paste that drops out of the reports after being seen has ended`() {
        val t = OperationTracker(move = true, to = "/DATA/Media")
        assertEquals(OperationStep.Running(0.5f), t.next(listOf(operation("c", "move", "/DATA/Media", 1, 2))))
        // Another one into the same folder doesn't stand in for it.
        assertEquals(OperationStep.Done, t.next(listOf(operation("d", "move", "/DATA/Media", 0, 2))))
    }

    @Test fun `a paste that fails on ReCasaOS says so`() {
        val t = OperationTracker(move = false, to = "/DATA/Media")
        val failed = ServerOperation("c", "copy", "/DATA/Media", 1, 2, finished = true, status = "FAILED", error = "no_space")
        assertEquals(OperationStep.Failed("no_space"), t.next(listOf(failed)))
    }

    // endregion

    // region editing text

    @Test fun `windows line endings are edited as plain ones and put back on saving`() {
        val text = editableText("one\r\ntwo\r\n".toByteArray())
        assertEquals("one\ntwo\n", text.text)
        assertEquals("one\r\ntwo\r\nthree", text.saved("one\ntwo\nthree"))
        val unix = editableText("one\ntwo".toByteArray())
        assertEquals("one\ntwo\nthree", unix.saved("one\ntwo\nthree"))
        // A byte order mark and any other text survive as they are.
        assertEquals("﻿key = ü", editableText("﻿key = ü".toByteArray()).saved("﻿key = ü"))
    }

    @Test fun `only UTF-8 text can be edited`() {
        assertThrows(NotEditable::class.java) { editableText(byteArrayOf(0x66, 0xE9.toByte(), 0x65)) } // Latin-1 "fée"
        assertThrows(NotEditable::class.java) { editableText(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00)) }
        assertEquals("", editableText(ByteArray(0)).text)
    }

    @Test fun `small text files can be edited, and nothing else`() {
        fun file(name: String, size: Long, dir: Boolean = false) = FileEntry(name, "/DATA/$name", dir, size, null)
        assertTrue(canEdit(file("docker-compose.yml", 2_000)))
        assertTrue(canEdit(file(".env", 10)))
        assertTrue(canEdit(file("notes.txt", EDIT_MAX_BYTES.toLong())))
        assertFalse(canEdit(file("notes.txt", EDIT_MAX_BYTES + 1L)))
        assertFalse(canEdit(file("photo.jpg", 2_000)))
        assertFalse(canEdit(file("configs.txt", 0, dir = true)))
    }

    // endregion
}
