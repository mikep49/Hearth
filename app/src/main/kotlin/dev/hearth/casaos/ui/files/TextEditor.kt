package dev.hearth.casaos.ui.files

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.hearth.casaos.data.FileEntry
import kotlinx.coroutines.launch

/**
 * Edits a small text file on the server, full screen. Save writes it back, after checking nothing else changed
 * it meanwhile; leaving with changes unsaved asks first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TextEditor(entry: FileEntry, viewModel: FilesViewModel, onClose: () -> Unit) {
    val loaded by produceState<Result<TextDraft>?>(null, entry.path) { value = viewModel.openDraft(entry) }
    val draft = loaded?.getOrNull()
    val changed = draft?.changed == true
    var saving by remember { mutableStateOf(false) }
    var askDiscard by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Left for good, the draft goes. Turning the phone only builds the screen again, and the draft stays for it.
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.closeDraft() }
    }

    fun close() {
        viewModel.closeDraft()
        onClose()
    }

    fun save(overwrite: Boolean) {
        val d = draft ?: return
        saving = true
        error = null
        scope.launch {
            when (val outcome = viewModel.saveText(entry, d.original, d.text, overwrite)) {
                SaveOutcome.Saved -> close()
                SaveOutcome.ChangedOnServer -> conflict = true
                is SaveOutcome.Failed -> error = "Couldn't save: ${outcome.message}"
            }
            saving = false
        }
    }

    fun leave() = if (changed) askDiscard = true else close()

    Dialog(
        onDismissRequest = ::leave,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler(enabled = !saving) { leave() }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = ::leave, enabled = !saving) { Icon(Icons.Rounded.Close, "Close") } },
                    title = {
                        Column {
                            Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                error ?: if (changed) "Edited" else "Editing",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        if (saving) {
                            CircularProgressIndicator(Modifier.padding(horizontal = 16.dp).size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Button(onClick = { save(overwrite = false) }, enabled = changed, modifier = Modifier.padding(end = 8.dp)) { Text("Save") }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), Alignment.Center) {
                val l = loaded
                when {
                    l == null -> CircularProgressIndicator()
                    l.isFailure -> Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Can't edit this file", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Text(
                            l.exceptionOrNull()?.message.orEmpty(),
                            Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    draft != null -> {
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                        // Monospace and unwrapped lines would need sideways scrolling; wrapped lines keep every
                        // character in reach of the cursor on a phone.
                        BasicTextField(
                            value = draft.text,
                            onValueChange = { draft.text = it },
                            enabled = !saving,
                            textStyle = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            // Config files and code: no capitals or corrections slipped in.
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                            modifier = Modifier.fillMaxSize().padding(16.dp).focusRequester(focus),
                        )
                    }
                }
            }
        }
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text("Discard your changes?") },
            text = { Text("${entry.name} on the server stays as it was.") },
            confirmButton = { TextButton(onClick = { askDiscard = false; close() }) { Text("Discard", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Keep editing") } },
        )
    }

    if (conflict) {
        AlertDialog(
            onDismissRequest = { conflict = false },
            title = { Text("${entry.name} changed on the server") },
            text = { Text("Something else changed it since you opened it. Saving replaces those changes with yours.") },
            confirmButton = {
                TextButton(onClick = { conflict = false; save(overwrite = true) }) { Text("Save anyway", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { conflict = false }) { Text("Cancel") } },
        )
    }
}
