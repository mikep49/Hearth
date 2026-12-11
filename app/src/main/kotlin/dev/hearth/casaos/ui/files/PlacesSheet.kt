package dev.hearth.casaos.ui.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.hearth.casaos.data.Places
import dev.hearth.casaos.ui.components.GroupFootnote
import dev.hearth.casaos.ui.components.ListRow
import dev.hearth.casaos.ui.components.SectionHeader
import dev.hearth.casaos.ui.components.groupShape

/**
 * Pinned and recently opened folders, to jump to. [current] is the folder open in Files, which can be pinned
 * from here; null at the top of Files.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlacesSheet(
    places: Places,
    current: String?,
    onOpen: (String) -> Unit,
    onPin: (String, Boolean) -> Unit,
    onClearRecent: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (current != null) {
                val pinned = current in places.pinned
                FilledTonalButton(
                    onClick = { onPin(current, !pinned) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                ) {
                    Icon(if (pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin, null, Modifier.padding(end = 8.dp))
                    Text(if (pinned) "Unpin ${displayName(current)}" else "Pin ${displayName(current)}", maxLines = 1)
                }
            }

            SectionHeader("Pinned", Modifier.padding(bottom = 6.dp))
            if (places.pinned.isEmpty()) {
                GroupFootnote("Pin folders you use often, here or from a folder's ⋮ menu, to get back to them in two taps.")
            }
            places.pinned.forEachIndexed { i, path ->
                PlaceRow(path, groupShape(i, places.pinned.size), onClick = { onOpen(path) }) {
                    IconButton(onClick = { onPin(path, false) }) { Icon(Icons.Rounded.PushPin, "Unpin ${displayName(path)}", tint = MaterialTheme.colorScheme.primary) }
                }
            }

            // Pinned folders are already listed above.
            val recent = places.recent.filter { it !in places.pinned && it != current }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionHeader("Recent", Modifier.weight(1f))
                if (recent.isNotEmpty()) TextButton(onClick = onClearRecent) { Text("Clear") }
            }
            if (recent.isEmpty()) GroupFootnote("Folders you open show up here.")
            recent.forEachIndexed { i, path ->
                PlaceRow(path, groupShape(i, recent.size), icon = true, onClick = { onOpen(path) })
            }
        }
    }
}

@Composable
private fun PlaceRow(
    path: String,
    shape: androidx.compose.ui.graphics.Shape,
    icon: Boolean = false,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    ListRow(
        displayName(path),
        subtitle = placeLocation(path),
        icon = if (icon) Icons.Rounded.History else Icons.Rounded.Folder,
        shape = shape,
        onClick = onClick,
        trailing = trailing,
    )
}

private fun displayName(path: String) = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

/** Where a folder is, from the top of Files: "in Media/Movies", or the whole path when it's outside /DATA. */
private fun placeLocation(path: String): String {
    val parent = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }
    return when {
        parent == "/DATA" -> "in DATA"
        parent.startsWith("/DATA/") -> "in " + parent.removePrefix("/DATA/")
        else -> "in $parent"
    }
}
