package dev.hearth.casaos.ui.files

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.hearth.casaos.data.FileEntry
import dev.hearth.casaos.data.mimeTypeOf
import dev.hearth.casaos.ui.components.IconTile
import dev.hearth.casaos.ui.components.formatBytes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * What there is to know about a file or folder: its size (for a folder, the server adds up everything in it),
 * where it is, and when it last changed. [location] is the folder it's in, which [onOpenLocation] opens; null when
 * that folder is the one already open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileDetailsSheet(
    entry: FileEntry,
    location: String,
    details: suspend (String) -> Result<FolderDetails>,
    onOpenLocation: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(if (entry.isDir) Icons.Rounded.Folder else Icons.AutoMirrored.Rounded.InsertDriveFile, size = 48.dp)
                Text(entry.name, Modifier.padding(start = 16.dp), style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }

            if (entry.isDir) {
                val folder by produceState<Result<FolderDetails>?>(null, entry.path) { value = details(entry.path) }
                val f = folder
                when {
                    f == null -> Detail("Size") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                            DetailText("Adding it up…", Modifier.padding(start = 10.dp), muted = true)
                        }
                    }
                    f.isFailure -> Detail("Size") { DetailText("Couldn't work it out: ${f.exceptionOrNull()?.message.orEmpty()}", muted = true) }
                    else -> {
                        val d = f.getOrThrow()
                        Detail("Size") { DetailText(exactSize(d.size)) }
                        Detail("Contains") { DetailText(if (d.items == 1) "1 item" else "%,d items".format(d.items)) }
                    }
                }
            } else {
                Detail("Size") { DetailText(exactSize(entry.size)) }
                Detail("Type") { DetailText(mimeTypeOf(entry.name)) }
            }

            Detail("Modified") { DetailText(formatFull(entry.modified) ?: "Not known") }

            Detail("Location") {
                SelectionContainer { DetailText(entry.path) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(
                    onClick = { context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(entry.name, entry.path)) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
                    Text("Copy path", Modifier.padding(start = 8.dp), maxLines = 1)
                }
                if (onOpenLocation != null) FilledTonalButton(onClick = onOpenLocation, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
                    Text("Open ${location.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }}", Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun Detail(label: String, value: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        value()
    }
}

@Composable
private fun DetailText(text: String, modifier: Modifier = Modifier, muted: Boolean = false) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.bodyLarge,
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    )
}

/** "4.2 MB (4,404,019 bytes)", or just the bytes when that's all there is. */
internal fun exactSize(bytes: Long): String {
    val exact = if (bytes == 1L) "1 byte" else "%,d bytes".format(bytes)
    return if (bytes < 1024) exact else "${formatBytes(bytes)} ($exact)"
}

private val fullDate: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG, FormatStyle.SHORT).withZone(ZoneId.systemDefault())

private fun formatFull(iso: String?): String? = iso?.let { runCatching { fullDate.format(Instant.parse(it)) }.getOrNull() }
