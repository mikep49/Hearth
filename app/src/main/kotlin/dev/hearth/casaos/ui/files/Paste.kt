package dev.hearth.casaos.ui.files

import dev.hearth.casaos.data.FileEntry
import dev.hearth.casaos.data.OperationStep
import dev.hearth.casaos.data.folderName
import dev.hearth.casaos.data.parentOf

internal fun plural(n: Int, one: String, many: String = one + "s") = if (n == 1) "1 $one" else "$n $many"

/** How messages name [entries]: the name of a single one, else how many there are. */
internal fun what(entries: List<FileEntry>): String = if (entries.size == 1) entries[0].name else plural(entries.size, "item")

/** What a paste asks the server to copy or move, and what it leaves where it is because the name is taken. */
internal data class PastePlan(val send: List<FileEntry>, val left: List<FileEntry>)

/**
 * Sorts out which of [entries] can go into a folder that already holds the names in [taken]. The server leaves
 * out an item whose name is taken without saying so, so Hearth has to know beforehand. Items picked from
 * different folders can share a name: the first one goes, and takes the name.
 */
internal fun planPaste(entries: List<FileEntry>, taken: Set<String>): PastePlan {
    val used = taken.toHashSet()
    val (send, left) = entries.partition { used.add(it.name) }
    return PastePlan(send, left)
}

/**
 * What to tell the user about a paste into [dest]. [end] is how the server's part ended, or null when it may still
 * be going; it doesn't matter when [plan] had nothing to send.
 */
internal fun pasteMessage(move: Boolean, dest: String, plan: PastePlan, end: OperationStep?): String {
    val done = if (move) "moved" else "copied"
    if (plan.send.isEmpty()) {
        val taken = if (plan.left.size == 1) plan.left[0].name else "items with those names"
        return "Nothing $done: ${folderName(dest)} already has $taken"
    }
    val sent = what(plan.send)
    val message = when (end) {
        OperationStep.Done -> "${if (move) "Moved" else "Copied"} $sent to ${folderName(dest)}"
        is OperationStep.Failed -> "Couldn't ${if (move) "move" else "copy"} all of $sent" + (end.reason?.let { " ($it)" } ?: "")
        else -> "Still ${if (move) "moving" else "copying"} $sent on the server. Pull down to refresh later."
    }
    if (plan.left.isEmpty()) return message
    val why = if (plan.left.size == 1) "wasn't $done: that name is taken" else "weren't $done: their names are taken"
    return "${message.removeSuffix(".")}. ${what(plan.left)} $why"
}

/**
 * The folders among [sent] known to have moved to [dest], going by [names]: what each folder that could be read holds
 * now. A folder has moved once it's in [dest] and gone from where it was. In both places it was only partly
 * moved, and one that can't be looked up counts as not moved.
 */
internal fun movedFolders(sent: List<FileEntry>, dest: String, names: Map<String, Set<String>>): List<FileEntry> {
    val arrived = names[dest].orEmpty()
    return sent.filter { it.isDir && it.name in arrived && names[parentOf(it.path)]?.contains(it.name) == false }
}
