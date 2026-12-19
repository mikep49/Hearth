package dev.hearth.casaos.data

import java.util.PriorityQueue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Every file and folder found under [root], built by walking the server's folders one by one:
 * CasaOS has no search API, so this is the only way to search beyond the open folder.
 */
data class FileIndex(
    val root: String,
    val entries: List<FileEntry>,
    val foldersScanned: Int,
    /** False while the walk is still going. */
    val done: Boolean,
    /** True when the walk stopped early because it reached [INDEX_MAX_ENTRIES]. */
    val truncated: Boolean = false,
)

/** Keeps memory and time bounded on servers with huge trees (container data, photo libraries). */
const val INDEX_MAX_ENTRIES = 100_000

/** Guards against symlink loops, which the folder API follows. */
private const val INDEX_MAX_DEPTH = 40

/** Folders listed at the same time: fast enough, without flooding a small home server. */
private const val INDEX_PARALLEL = 6

private const val PROGRESS_EVERY_MS = 300L

/**
 * Lists every folder under [root], breadth first so the top of the tree is covered first if the walk is cut short.
 * Folders that can't be read (no permission, vanished) are skipped; a lost connection or session ends the walk.
 * A folder [descend] turns down is still listed in the result, but nothing inside it is.
 */
suspend fun walkFolders(
    root: String,
    list: suspend (String) -> FolderListing,
    descend: (FileEntry) -> Boolean = { true },
    onProgress: (FileIndex) -> Unit = {},
): FileIndex = coroutineScope {
    val found = ArrayList<FileEntry>()
    var scanned = 0
    var truncated = false
    var lastReport = System.currentTimeMillis()
    var level = listOf(root)
    var depth = 0
    while (level.isNotEmpty() && !truncated && depth <= INDEX_MAX_DEPTH) {
        val next = ArrayList<String>()
        for (chunk in level.chunked(INDEX_PARALLEL)) {
            val listings = chunk.map { path ->
                async {
                    try {
                        list(path)
                    } catch (e: CasaException.Server) {
                        null
                    } catch (e: CasaException.Parse) {
                        null
                    }
                }
            }.awaitAll()
            for (listing in listings) {
                scanned++
                for (entry in listing?.entries.orEmpty()) {
                    if (found.size >= INDEX_MAX_ENTRIES) {
                        truncated = true
                        break
                    }
                    found += entry
                    if (entry.isDir && descend(entry)) next += entry.path
                }
            }
            if (truncated) break
            val now = System.currentTimeMillis()
            if (now - lastReport >= PROGRESS_EVERY_MS) {
                lastReport = now
                onProgress(FileIndex(root, found.toList(), scanned, done = false))
            }
        }
        level = next
        depth++
    }
    FileIndex(root, found.toList(), scanned, done = true, truncated = truncated)
}

/** Drops [paths] and everything inside them, after they're deleted on the server. */
fun FileIndex.without(paths: Collection<String>): FileIndex {
    if (paths.isEmpty()) return this
    val exact = paths.toHashSet()
    val folders = paths.mapTo(HashSet()) { it.trimEnd('/') }
    return copy(entries = entries.filter { e -> e.path !in exact && !insideAny(e.path, folders) })
}

/** Leaves out entries inside a folder that's also in the list: copying, moving or deleting the folder covers them. */
fun List<FileEntry>.withoutNested(): List<FileEntry> {
    val folders = filter { it.isDir }.mapTo(HashSet()) { it.path.trimEnd('/') }
    if (folders.isEmpty()) return toList()
    return filter { e -> !insideAny(e.path, folders) }
}

/**
 * Whether [path] starts with one of [folders] followed by '/', so it's inside it; one of [folders] itself
 * isn't. [folders] don't end in '/', so "/" is "". Checks each folder above [path] rather than each of [folders].
 */
private fun insideAny(path: String, folders: Set<String>): Boolean {
    val slash = path.lastIndexOf('/')
    return slash >= 0 && atOrUnder(path.substring(0, slash), folders)
}

/** Follows a rename of [oldPath] to [newPath], including everything inside a renamed folder. */
fun FileIndex.renamed(oldPath: String, newPath: String): FileIndex = copy(entries = entries.renamed(oldPath, newPath))

/** Follows a rename of [oldPath] to [newPath], including everything inside a renamed folder. */
fun List<FileEntry>.renamed(oldPath: String, newPath: String): List<FileEntry> {
    val oldPrefix = oldPath.trimEnd('/') + "/"
    val newName = newPath.trimEnd('/').substringAfterLast('/')
    return map { e ->
        when {
            e.path == oldPath -> e.copy(name = newName, path = newPath)
            e.path.startsWith(oldPrefix) -> e.copy(path = newPath.trimEnd('/') + "/" + e.path.removePrefix(oldPrefix))
            else -> e
        }
    }
}

data class SearchHits(val entries: List<FileEntry>, /** All matches, of which [entries] are the best. */ val total: Int)

/**
 * Entries whose name contains [query], ignoring case: exact names first, then names that start with it,
 * folders before files, then shallower paths. Entries directly in [skipDir] are left out (they're shown already),
 * and so are those [include] turns down.
 */
fun searchFiles(
    entries: List<FileEntry>,
    query: String,
    skipDir: String? = null,
    limit: Int = 300,
    include: ((FileEntry) -> Boolean)? = null,
): SearchHits {
    val q = query.trim()
    if (q.isEmpty()) return SearchHits(emptyList(), 0)
    require(limit >= 0) { "Requested element count $limit is less than zero." }
    val skipPrefix = skipDir?.trimEnd('/')?.plus("/")
    // Only the best [limit] are kept while counting the rest, so a common query over a big index isn't a full sort.
    val best = PriorityQueue(maxOf(limit, 1), BY_RANK.reversed())
    var total = 0
    for (e in entries) {
        if (!e.name.contains(q, ignoreCase = true)) continue
        if (skipPrefix != null && e.path.startsWith(skipPrefix) && e.path.indexOf('/', skipPrefix.length) < 0) continue
        if (include != null && !include(e)) continue
        val hit = Hit(e, rank(e.name, q), total++)
        if (best.size < limit) {
            best.add(hit)
        } else if (limit > 0 && BY_RANK.compare(hit, best.peek()) < 0) {
            best.poll()
            best.add(hit)
        }
    }
    return SearchHits(best.sortedWith(BY_RANK).map { it.entry }, total)
}

private fun rank(name: String, q: String) = when {
    name.equals(q, ignoreCase = true) -> 0
    name.startsWith(q, ignoreCase = true) -> 1
    else -> 2
}

/** A match with its sort keys worked out once, rather than on every comparison. */
private class Hit(val entry: FileEntry, val rank: Int, /** Position among the matches: equal keys keep it. */ val order: Int) {
    val depth = entry.path.count { it == '/' }
    private var lower: String? = null
    val lowerPath: String get() = lower ?: entry.path.lowercase().also { lower = it }
}

private val BY_RANK = Comparator<Hit> { a, b ->
    when {
        a.rank != b.rank -> a.rank.compareTo(b.rank)
        a.entry.isDir != b.entry.isDir -> if (a.entry.isDir) -1 else 1
        a.depth != b.depth -> a.depth.compareTo(b.depth)
        else -> {
            val byPath = a.lowerPath.compareTo(b.lowerPath)
            if (byPath != 0) byPath else a.order.compareTo(b.order)
        }
    }
}
