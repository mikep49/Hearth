package dev.hearth.casaos.data

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The biggest text file Hearth edits: bigger ones are rarely edited by hand, and typing in them gets slow. */
const val EDIT_MAX_BYTES = 256 * 1024

/** Whether [entry] is a file Hearth offers to edit: text it can preview, small enough to load whole. */
fun canEdit(entry: FileEntry): Boolean = !entry.isDir && previewKind(entry.name) == PreviewKind.Text && entry.size <= EDIT_MAX_BYTES

/**
 * A text file as it's edited. Windows line endings are edited as plain ones and put back on saving, since a
 * text field would otherwise keep a stray character at the end of each line.
 */
data class EditableText(val text: String, val windowsLines: Boolean) {
    /** What to save for [edited], this text after editing. */
    fun saved(edited: String): String = if (windowsLines) edited.replace("\r\n", "\n").replace("\n", "\r\n") else edited
}

/** Why a file can't be edited in Hearth, as [editableText] says. */
class NotEditable(message: String) : Exception(message)

/** [bytes] as text to edit, or [NotEditable] if they aren't UTF-8 text (the server's save sends text only). */
fun editableText(bytes: ByteArray): EditableText {
    val text = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        throw NotEditable("This file isn't UTF-8 text, so Hearth can't edit it without changing it")
    }
    if ('\u0000' in text) throw NotEditable("This looks like a binary file, so Hearth can't edit it")
    val windows = "\r\n" in text
    return EditableText(if (windows) text.replace("\r\n", "\n") else text, windows)
}
