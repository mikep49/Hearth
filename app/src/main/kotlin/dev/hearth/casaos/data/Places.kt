package dev.hearth.casaos.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Folders kept at hand in Files for one server: the ones pinned, in the order pinned, and the ones opened lately, newest first. */
data class Places(val pinned: List<String> = emptyList(), val recent: List<String> = emptyList())

/** How many recently opened folders Files remembers for each server. */
const val RECENT_FOLDERS_MAX = 8

/** [path] put first, as the folder opened last, keeping at most [max]. */
fun List<String>.visited(path: String, max: Int = RECENT_FOLDERS_MAX): List<String> =
    (listOf(path) + filterNot { it == path }).take(max)

/** The folder [path] is in; "/" for one at the top. */
fun parentOf(path: String): String = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }

/** The last part of [path], as Files names a folder; "/" for the top. */
fun folderName(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

/** Whether [path] is [folder] or inside it. */
fun isWithin(path: String, folder: String): Boolean {
    val f = folder.trimEnd('/')
    return path.trimEnd('/') == f || path.startsWith("$f/")
}

/** The paths after [from] was renamed or moved to [to], for folders inside it too. A path that lands on one already here is dropped. */
fun List<String>.moved(from: String, to: String): List<String> =
    map { if (isWithin(it, from)) to.trimEnd('/') + it.removePrefix(from.trimEnd('/')) else it }.distinct()

/** The paths without [gone] and anything inside them. */
fun List<String>.withoutWithin(gone: Collection<String>): List<String> = filterNot { p -> gone.any { isWithin(p, it) } }

/** As kept in preferences: a JSON list, since a path can hold any character but `/` and NUL. */
internal fun savedPaths(paths: List<String>): String = JsonArray(paths.map(::JsonPrimitive)).toString()

internal fun paths(saved: String?): List<String> = runCatching {
    (Json.parseToJsonElement(saved ?: return emptyList()) as JsonArray).mapNotNull { (it as? JsonPrimitive)?.content }
}.getOrDefault(emptyList())
