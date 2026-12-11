package dev.hearth.casaos.share

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.hearth.casaos.AppContainer
import dev.hearth.casaos.FolderChange
import dev.hearth.casaos.HearthApp
import dev.hearth.casaos.MainActivity
import dev.hearth.casaos.data.ServerProfile
import dev.hearth.casaos.data.ShareInput
import dev.hearth.casaos.data.folderName
import dev.hearth.casaos.data.shareSummary
import dev.hearth.casaos.ui.components.Chevron
import dev.hearth.casaos.ui.components.ClearOfCutout
import dev.hearth.casaos.ui.components.EmptyState
import dev.hearth.casaos.ui.components.GroupFootnote
import dev.hearth.casaos.ui.components.GroupGap
import dev.hearth.casaos.ui.components.HearthCard
import dev.hearth.casaos.ui.components.ListGroup
import dev.hearth.casaos.ui.components.ListRow
import dev.hearth.casaos.ui.components.ReadableGutter
import dev.hearth.casaos.ui.components.SectionHeader
import dev.hearth.casaos.ui.components.formatBytes
import dev.hearth.casaos.ui.components.groupShape
import dev.hearth.casaos.ui.components.readableWidth
import dev.hearth.casaos.ui.files.NameDialog
import dev.hearth.casaos.ui.lock.LockGate
import dev.hearth.casaos.ui.servers.ServerRow
import dev.hearth.casaos.ui.theme.HearthTheme
import dev.hearth.casaos.ui.theme.isDark

/**
 * "Hearth" in other apps' share menus: photos, videos, any files, or text, uploaded to a server folder you
 * pick. The upload carries on after this screen closes, with its progress in a notification, as uploads
 * started in Files do. Behind Hearth's lock, if it's on.
 */
class ShareActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as HearthApp).container
        val input = ShareInput.of(intent, packageName)
        setContent {
            val theme by container.theme.settings.collectAsStateWithLifecycle()
            val dark = theme.isDark()
            LaunchedEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            HearthTheme(theme) { ClearOfCutout { LockGate(container.lock) { Content(container, input) } } }
        }
    }

    @Composable
    private fun Content(container: AppContainer, input: ShareInput) {
        val profiles by container.session.profiles.collectAsStateWithLifecycle()
        val servers = profiles.filter { it.signedIn }
        when {
            input.isEmpty -> EmptyPage(
                "Nothing to upload",
                "Hearth can upload files, photos, videos and text, but this app didn't share any.",
                Icons.Rounded.UploadFile,
                "Close",
                ::finish,
            )
            servers.isEmpty() -> EmptyPage(
                "Sign in first",
                "Open Hearth and sign in to your CasaOS server, then share again.",
                Icons.AutoMirrored.Rounded.Login,
                "Open Hearth",
            ) {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
            }
            else -> {
                val initial = container.session.session.value?.id?.takeIf { id -> servers.any { it.id == id } } ?: servers.first().id
                val vm: ShareViewModel = viewModel(factory = viewModelFactory {
                    initializer {
                        ShareViewModel(
                            input, container.sharedFiles, initial, container::clientFor, container.transfers,
                            sort = { container.prefs.fileSort.value },
                            lastFolder = container.prefs::shareFolder,
                            rememberFolder = container.prefs::setShareFolder,
                            onUploaded = { server, dir -> container.folderChanges.tryEmit(FolderChange(server, dir)) },
                            // Hearth not on screen gets a notification instead, from the transfer itself.
                            onMessage = { if (container.inFront()) Toast.makeText(application, it, Toast.LENGTH_LONG).show() },
                        )
                    }
                })
                val state by vm.state.collectAsStateWithLifecycle()
                // Back where the share came from, with the upload under way.
                LaunchedEffect(state.started) {
                    val started = state.started ?: return@LaunchedEffect
                    Toast.makeText(application, started, Toast.LENGTH_SHORT).show()
                    finish()
                }
                ShareScreen(vm, state, servers, onClose = ::finish)
            }
        }
    }

    @Composable
    private fun EmptyPage(title: String, message: String, icon: ImageVector, action: String, onAction: () -> Unit) {
        Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
            EmptyState(title, message, Modifier.padding(padding), icon = icon) {
                Button(onClick = onAction) { Text(action) }
            }
        }
    }
}

@Composable
private fun ShareScreen(vm: ShareViewModel, state: ShareState, servers: List<ServerProfile>, onClose: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    var naming by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = state.canGoUp) { vm.up() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = { TopBar(state, onClose) },
        bottomBar = { Actions(state, onCancel = onClose, onUpload = vm::upload) },
    ) { padding ->
        ReadableGutter(min = 16.dp) { side ->
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = side, end = side, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
                verticalArrangement = Arrangement.spacedBy(GroupGap),
            ) {
                // Nothing to pick between with one server.
                if (servers.size > 1) {
                    item(key = "servers-header") { SectionHeader("Server", Modifier.padding(bottom = 6.dp)) }
                    item(key = "servers") {
                        ListGroup {
                            servers.forEach { ServerRow(it, selected = it.id == state.server, onClick = { vm.pickServer(it.id) }) }
                        }
                    }
                }
                item(key = "folder-header") { SectionHeader("Folder", Modifier.padding(top = 8.dp, bottom = 6.dp)) }
                item(key = "folder") {
                    FolderBar(state.path, state.canGoUp, newFolder = state.taken != null, onUp = vm::up, onNewFolder = { naming = true })
                }
                when {
                    state.loading -> item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                    state.error != null -> item(key = "error") {
                        EmptyState("Can't open this folder", state.error, Modifier.height(320.dp), icon = Icons.Rounded.CloudOff) {
                            Button(onClick = vm::retry) { Text("Try again") }
                        }
                    }
                    else -> {
                        item(key = "gap") { Spacer(Modifier.height(6.dp)) }
                        itemsIndexed(state.folders, key = { _, it -> it.path }) { i, folder ->
                            ListRow(
                                folder.name,
                                icon = Icons.Rounded.Folder,
                                shape = groupShape(i, state.folders.size),
                                trailing = { Chevron() },
                                onClick = { vm.open(folder.path) },
                            )
                        }
                        item(key = "count") {
                            val files = when (state.fileCount) {
                                0 -> "no files"
                                1 -> "1 file"
                                else -> "${state.fileCount} files"
                            }
                            GroupFootnote(
                                if (state.folders.isEmpty()) "No folders here, and $files." else "And $files.",
                                Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (naming) {
        NameDialog(
            title = "New folder",
            initial = "",
            confirm = "Create",
            taken = state.taken.orEmpty(),
            onDismiss = { naming = false },
            onConfirm = { naming = false; vm.createFolder(it) },
        )
    }
}

@Composable
private fun TopBar(state: ShareState, onClose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Cancel") }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text("Upload to Hearth", style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                state.files?.let { shareSummary(it, ::formatBytes) } ?: "Reading what was shared…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Where the files go: the folder's name and path, a way up, and a way to make a new folder there. */
@Composable
private fun FolderBar(path: String, canGoUp: Boolean, newFolder: Boolean, onUp: () -> Unit, onNewFolder: () -> Unit) {
    HearthCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onUp, enabled = canGoUp) { Icon(Icons.Rounded.ArrowUpward, "Up a folder") }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(folderName(path), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    path,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.StartEllipsis,
                )
            }
            IconButton(onClick = onNewFolder, enabled = newFolder) { Icon(Icons.Rounded.CreateNewFolder, "New folder") }
        }
    }
}

@Composable
private fun Actions(state: ShareState, onCancel: () -> Unit, onUpload: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .readableWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f).height(52.dp)) { Text("Cancel") }
            Button(onClick = onUpload, enabled = state.canUpload, modifier = Modifier.weight(1f).height(52.dp)) {
                if (state.preparing) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(10.dp))
                    Text("Getting ready")
                } else {
                    Text("Upload here")
                }
            }
        }
    }
}
