package dev.hearth.casaos.ui.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.hearth.casaos.data.SNIPPET_MAX_CHARS
import dev.hearth.casaos.data.Snippet
import dev.hearth.casaos.ui.components.StatusDot
import dev.hearth.casaos.ui.theme.hearth

// region sessions

/**
 * A tab for each open shell, and one to open another. A session that printed something while another was shown
 * has a pulsing dot until it's looked at; one whose shell ended has a red dot.
 */
@Composable
fun SessionTabs(
    sessions: List<ShellSession>,
    current: Int?,
    /** A new session is being opened. */
    adding: Boolean,
    canAdd: Boolean,
    onSelect: (Int) -> Unit,
    onClose: (Int) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        sessions.forEach { session ->
            val selected = session.number == current
            Surface(
                onClick = { onSelect(session.number) },
                shape = CircleShape,
                color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.height(36.dp).semantics { this.selected = selected },
            ) {
                Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(
                        if (session.ended != null) MaterialTheme.hearth.bad else MaterialTheme.hearth.good,
                        pulse = session.activity,
                    )
                    Text(
                        "Session ${session.number}",
                        Modifier.padding(start = 8.dp),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected || session.activity) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                    Box(
                        Modifier
                            .padding(start = 2.dp, end = 4.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { onClose(session.number) }
                            .semantics { contentDescription = "Close session ${session.number}" },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Close, null, Modifier.size(16.dp)) }
                }
            }
        }
        Surface(
            onClick = onAdd,
            enabled = canAdd && !adding,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(36.dp),
        ) {
            Box(Modifier.semantics { contentDescription = "New session" }, contentAlignment = Alignment.Center) {
                if (adding) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Add, null, Modifier.size(20.dp).alpha(if (canAdd) 1f else 0.38f))
                }
            }
        }
    }
}

// endregion

// region snippets

/**
 * The saved commands as a row of buttons: tap one to run it (or, for one that doesn't run straight away, to type
 * it), touch and hold to change it. [enabled] is false while there's no live shell to send to.
 */
@Composable
fun SnippetBar(
    snippets: List<Snippet>,
    enabled: Boolean,
    onRun: (Snippet) -> Unit,
    onEdit: (Snippet) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        snippets.forEach { snippet ->
            val named = snippet.name.isNotBlank()
            Row(
                Modifier
                    .height(34.dp)
                    .widthIn(max = 220.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .combinedClickable(
                        enabled = true,
                        onClickLabel = if (snippet.run) "Run" else "Type",
                        onLongClickLabel = "Edit",
                        onLongClick = { onEdit(snippet) },
                        onClick = { if (enabled) onRun(snippet) },
                    )
                    .alpha(if (enabled) 1f else 0.5f)
                    .padding(start = 8.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val tint = MaterialTheme.colorScheme.onSecondaryContainer
                Icon(
                    if (snippet.run) Icons.Rounded.PlayArrow else Icons.Rounded.Keyboard,
                    null,
                    Modifier.size(16.dp),
                    tint = tint,
                )
                Text(
                    snippet.label,
                    Modifier.padding(start = 6.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = if (named) null else FontFamily.Monospace,
                    color = tint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(role = Role.Button, onClick = onAdd)
                .semantics { contentDescription = "Add a snippet" },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)) }
    }
}

/**
 * Makes a new snippet, or changes [editing]. [onMove] moves it along the row (-1 left, 1 right) and is null for a
 * new one, like [onDelete]. [canMove] says which way it can still go.
 */
@Composable
fun SnippetDialog(
    editing: Snippet?,
    onSave: (Snippet) -> Unit,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onMove: ((by: Int) -> Unit)? = null,
    canMove: Pair<Boolean, Boolean> = false to false,
) {
    var command by rememberSaveable { mutableStateOf(editing?.command.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(editing?.name.orEmpty()) }
    var run by rememberSaveable { mutableStateOf(editing?.run ?: true) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing == null) "New snippet" else "Edit snippet") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it.take(SNIPPET_MAX_CHARS) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Command") },
                    placeholder = { Text("docker ps", fontFamily = FontFamily.Monospace) },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    minLines = 1,
                    maxLines = 5,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Name (optional)") },
                    supportingText = { Text("Shown on the button in place of the command") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                )
                Row(Modifier.fillMaxWidth().clickable { run = !run }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = run, onCheckedChange = { run = it })
                    Column(Modifier.weight(1f)) {
                        Text("Run straight away", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (run) "Tapping it runs the command." else "Tapping it types the command, for you to finish, like a container's name.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (onMove != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Position", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        IconButton(onClick = { onMove(-1) }, enabled = canMove.first) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Move left")
                        }
                        IconButton(onClick = { onMove(1) }, enabled = canMove.second) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Move right")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val saved = editing?.copy(command = command, name = name.trim(), run = run)
                        ?: Snippet(command = command, name = name.trim(), run = run)
                    onSave(saved)
                },
                enabled = command.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )

    if (confirmDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this snippet?") },
            text = { Text(editing?.label.orEmpty(), fontFamily = FontFamily.Monospace) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

// endregion
