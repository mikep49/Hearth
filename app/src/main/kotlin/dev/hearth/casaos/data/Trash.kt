package dev.hearth.casaos.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Something in ReCasaOS's trash, as `GET /v1/file/trash` lists it. Each disk has its own trash: [trash] is the
 * disk's mount point, [name] the item's name in that trash, and [path] where it was deleted from.
 */
@Serializable
data class TrashItem(
    val trash: String,
    val name: String,
    val path: String,
    /** When it was deleted, to the second: everything one delete moved has the same time. */
    @SerialName("deleted_at") val deletedAt: String = "",
    @SerialName("is_dir") val isDir: Boolean = false,
)

/** A path ReCasaOS wouldn't move to its trash, and why: a read-only or network disk, or an account that isn't the owner. */
@Serializable
data class TrashRefusal(val path: String, val reason: String = "")

@Serializable
internal data class TrashListing(val items: List<TrashItem> = emptyList())

/**
 * Finds what one move to the trash did with [paths] in [trash], the newest first as ReCasaOS lists it, so it can
 * be put back. A path is matched exactly, the newest first; failing that (the server names an item by its real
 * path, past any links), by its name among what was deleted at the same moment as the rest, or as the newest
 * item. Anything else of that name is left alone: putting back the wrong file would be worse than none.
 */
fun trashedItems(trash: List<TrashItem>, paths: List<String>): List<TrashItem> {
    val exact = paths.associateWith { p -> trash.firstOrNull { it.path == p } }
    val at = exact.values.firstNotNullOfOrNull { it }?.deletedAt ?: trash.firstOrNull()?.deletedAt ?: return emptyList()
    val taken = exact.values.filterNotNullTo(HashSet())
    return paths.mapNotNull { p ->
        exact[p] ?: trash.firstOrNull { it !in taken && it.deletedAt == at && it.path.substringAfterLast('/') == p.substringAfterLast('/') }
            ?.also { taken += it }
    }
}
