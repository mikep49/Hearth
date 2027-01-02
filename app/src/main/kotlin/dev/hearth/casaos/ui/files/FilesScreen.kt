package dev.hearth.casaos.ui.files

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.hearth.casaos.data.Tailnet
import dev.hearth.casaos.data.TailnetException
import dev.hearth.casaos.data.ThumbnailDownload
import dev.hearth.casaos.data.hasThumbnail
import dev.hearth.casaos.files.PhotoThumbnail
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.hearth.casaos.data.CasaClient
import dev.hearth.casaos.data.CasaException
import dev.hearth.casaos.data.FileDownloader
import dev.hearth.casaos.data.FileEntry
import dev.hearth.casaos.data.FileIndex
import dev.hearth.casaos.data.FileSort
import dev.hearth.casaos.data.FolderListing
import dev.hearth.casaos.data.GalleryLoader
import dev.hearth.casaos.data.GalleryState
import dev.hearth.casaos.data.IndexSnapshot
import dev.hearth.casaos.data.PhoneFiles
import dev.hearth.casaos.data.PickedFile
import dev.hearth.casaos.data.PrefsStore
import dev.hearth.casaos.data.SearchHits
import dev.hearth.casaos.data.SortBy
import dev.hearth.casaos.data.Transfer
import dev.hearth.casaos.data.TransferProgress
import dev.hearth.casaos.data.Transfers
import dev.hearth.casaos.data.arranged
import dev.hearth.casaos.data.isHidden
import dev.hearth.casaos.data.isHiddenPath
import dev.hearth.casaos.data.INDEX_MAX_ENTRIES
import dev.hearth.casaos.data.mimeTypeOf
import dev.hearth.casaos.data.previewKind
import dev.hearth.casaos.data.renamed
import dev.hearth.casaos.data.searchFiles
import dev.hearth.casaos.data.trashedItems
import dev.hearth.casaos.data.uniqueName
import dev.hearth.casaos.data.walkFolders
import dev.hearth.casaos.data.without
import dev.hearth.casaos.data.withoutNested
import dev.hearth.casaos.data.EDIT_MAX_BYTES
import dev.hearth.casaos.data.EditableText
import dev.hearth.casaos.data.NotEditable
import dev.hearth.casaos.data.OperationStep
import dev.hearth.casaos.data.OperationTracker
import dev.hearth.casaos.data.Places
import dev.hearth.casaos.data.ServerOperation
import dev.hearth.casaos.data.editableText
import dev.hearth.casaos.data.folderName
import dev.hearth.casaos.data.moved
import dev.hearth.casaos.data.parentOf
import dev.hearth.casaos.data.visited
import dev.hearth.casaos.data.withoutWithin
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PushPin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import dev.hearth.casaos.ui.components.ReadableGutter
import dev.hearth.casaos.ui.components.EmptyState
import dev.hearth.casaos.ui.components.GroupGap
import dev.hearth.casaos.ui.components.HearthCard
import dev.hearth.casaos.ui.components.IconTile
import dev.hearth.casaos.ui.components.ScreenHeader
import dev.hearth.casaos.ui.components.SearchField
import dev.hearth.casaos.ui.components.SectionHeader
import dev.hearth.casaos.ui.components.groupShape
import dev.hearth.casaos.ui.components.formatBytes
import dev.hearth.casaos.ui.components.tryLaunch
import dev.hearth.casaos.ui.components.tryStartActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import okhttp3.HttpUrl.Companion.toHttpUrl

private const val ROOT = "/DATA"

/** Items cut or copied, waiting for the user to pick where they go. */
data class Clipboard(val entries: List<FileEntry>, val move: Boolean)

/** Files picked for upload, some of which already exist in the target folder. */
data class PendingUpload(val dir: String, val files: List<PickedFile>, val existing: Set<String>)

enum class UploadConflict { Replace, KeepBoth, Skip }

/** A file to hand to another app. */
data class Launch(val uri: Uri, val mime: String, val name: String, val share: Boolean)

/** Items to delete for good once the user agrees; [refused] is why they couldn't go to the trash, if that was tried. */
data class DeleteConfirm(val entries: List<FileEntry>, val refused: String? = null)

/** Items just moved to the server's trash, which the message saying so offers to put back. */
data class Trashed(val message: String, val entries: List<FileEntry>)

data class FilesState(
    val path: String = ROOT,
    val listing: FolderListing? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val searchError: String? = null,
    val transfer: Transfer? = null,
    val clipboard: Clipboard? = null,
    val pendingUpload: PendingUpload? = null,
    val confirmDelete: DeleteConfirm? = null,
    /** A copy or move pasted here that the server is still working on. */
    val serverTask: Transfer? = null,
) {
    val canGoUp get() = path != ROOT && path != "/"
}

private fun join(dir: String, name: String) = dir.trimEnd('/') + "/" + name

/** Null when [name] can be used for a file or folder, else why not. */
private fun nameProblem(name: String): String? = when {
    name.isBlank() -> "Enter a name"
    '/' in name -> "A name can't contain /"
    name == "." || name == ".." -> "Pick another name"
    else -> null
}

class FilesViewModel(
    private val client: CasaClient,
    private val downloader: FileDownloader,
    private val phoneFiles: PhoneFiles,
    private val prefs: PrefsStore,
    private val transfers: Transfers,
    /** The server's id, which its pinned and recent folders are kept under. */
    private val server: String,
    /** Whether Hearth is on screen, rather than in the background. */
    private val inFront: () -> Boolean,
    /** How much of a photo its thumbnail may download right now: less on mobile data, as chosen in Settings. */
    val thumbnailDownload: StateFlow<ThumbnailDownload>,
    /** Folders on this server that got new files from outside this screen, such as from a share. */
    folderChanges: Flow<String> = emptyFlow(),
    /** Hearth's own Tailscale, which the media player has to be pointed at. */
    private val tailnet: Tailnet? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(FilesState())
    val state: StateFlow<FilesState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _trashed = MutableSharedFlow<Trashed>(extraBufferCapacity = 4)

    /** Deletes that went to the server's trash, for a message with Undo. */
    val trashed: SharedFlow<Trashed> = _trashed.asSharedFlow()

    /**
     * A file fetched for "Open with" or "Share", waiting for the screen to hand it on. Held until then, since
     * the fetch can finish while Hearth is in the background or another tab is open, where Android won't let
     * Hearth open the app picker.
     */
    private val _launch = MutableStateFlow<Launch?>(null)
    val launch: StateFlow<Launch?> = _launch.asStateFlow()

    /** The screen handed [launch] on. */
    fun launched() {
        _launch.value = null
    }

    private var loadJob: Job? = null

    /** Everything on the server, for searching past the open folder. Built the first time the user searches. */
    private val _index = MutableStateFlow<FileIndex?>(null)
    val index: StateFlow<FileIndex?> = _index.asStateFlow()
    private var indexJob: Job? = null
    /** Set when files may have changed since the index was built; the next search rebuilds it. */
    private var indexStale = false
    /** When the walk behind the index began, once one has finished: null while there's only part of one. */
    private var indexAt: Long? = null

    val sort: StateFlow<FileSort> = prefs.fileSort

    init {
        open(ROOT)
        // Learnt now, so the first delete doesn't wait on it.
        viewModelScope.launch { client.hasTrash() }
        viewModelScope.launch { transfers.current.collect { t -> _state.update { it.copy(transfer = t) } } }
        viewModelScope.launch {
            folderChanges.collect { dir ->
                filesChanged()
                reloadIfShowing(dir)
            }
        }
    }

    fun sortBy(by: SortBy) = prefs.setFileSort(sort.value.pick(by))

    fun setShowHidden(show: Boolean) = prefs.setFileSort(sort.value.copy(showHidden = show))

    /** Whether folders show as a grid of thumbnails rather than a list. */
    val thumbnails: StateFlow<Boolean> = prefs.fileThumbnails

    fun setThumbnails(on: Boolean) = prefs.setFileThumbnails(on)

    fun open(path: String) {
        loadJob?.cancel()
        _state.update { it.copy(path = path, loading = true, error = null) }
        loadJob = viewModelScope.launch {
            try {
                val listing = client.folder(path)
                _state.update { it.copy(listing = listing, loading = false) }
                if (path != ROOT) prefs.updatePlaces(server) { it.copy(recent = it.recent.visited(path)) }
            } catch (e: CasaException) {
                _state.update { it.copy(listing = null, loading = false, error = e.message) }
            }
        }
    }

    fun up() { if (_state.value.canGoUp) open(parentOf(_state.value.path)) }

    /** Reads the open folder again, as the user asked. Files may have changed anywhere, so search and the gallery look again too. */
    fun reload() {
        filesChanged()
        open(_state.value.path)
    }

    /** Files changed in ways Hearth can't follow: the next search, and the gallery, look through the folders again. */
    private fun filesChanged() {
        indexStale = true
        galleryLoader.outdated()
    }

    // region places

    /** This server's pinned folders and the ones opened lately. */
    val places: StateFlow<Places> = prefs.places.map { it[server] ?: Places() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, prefs.places.value[server] ?: Places())

    /** Pins [path], at the end of the pinned folders, or unpins it. */
    fun setPinned(path: String, pinned: Boolean) =
        prefs.updatePlaces(server) { it.copy(pinned = if (pinned) it.pinned - path + path else it.pinned - path) }

    fun clearRecent() = prefs.updatePlaces(server) { it.copy(recent = emptyList()) }

    /** Keeps pinned and recent folders pointing at a folder that was renamed or moved from [from] to [to]. */
    private fun folderMoved(from: String, to: String) =
        prefs.updatePlaces(server) { Places(it.pinned.moved(from, to), it.recent.moved(from, to)) }

    // endregion

    // region search

    /** Builds the server-wide index if there's none yet or it may be out of date. Called when a search starts. */
    fun ensureIndex() {
        if (indexJob?.isActive == true) return
        if (_index.value != null && !indexStale) return
        indexStale = false
        _state.update { it.copy(searchError = null) }
        val previous = _index.value
        // While rebuilding, keep showing the old results instead of a partial list that grows back.
        if (previous != null) _index.value = previous.copy(done = false)
        val started = SystemClock.elapsedRealtime()
        indexJob = viewModelScope.launch {
            try {
                _index.value = walkFolders(ROOT, client::folder) { partial -> if (previous == null) _index.value = partial }
                indexAt = started
            } catch (e: CasaException) {
                _index.update { it?.copy(done = true) }
                indexStale = true
                _state.update { it.copy(searchError = "Couldn't search the whole server: ${e.message}") }
            }
        }
    }

    /** Patches the index after a change on the server, or marks it for a rebuild if a walk is running. */
    private fun patchIndex(change: (FileIndex) -> FileIndex) {
        if (indexJob?.isActive == true) indexStale = true
        _index.update { it?.let(change) }
    }

    /** Names already used in [dir], to warn before a rename or new folder would collide. */
    fun namesIn(dir: String): Set<String> {
        val listing = _state.value.listing
        if (listing != null && listing.path == dir) return listing.entries.map { it.name }.toSet()
        return _index.value?.entries.orEmpty().filter { parentOf(it.path) == dir }.map { it.name }.toSet()
    }

    /** The index, for the gallery to take photos from, once a walk has finished building it. */
    private fun indexSnapshot(): IndexSnapshot? {
        val index = _index.value ?: return null
        val at = indexAt ?: return null
        return IndexSnapshot(index, at, upToDate = !indexStale)
    }

    // endregion

    // region gallery

    /** Remembers the photos it finds, and takes them from the search index when it can, to save walking the folders. */
    private val galleryLoader = GalleryLoader(
        viewModelScope, client::folder, ROOT,
        index = ::indexSnapshot,
        clock = SystemClock::elapsedRealtime,
        onError = { _messages.tryEmit(it) },
    )

    /** The gallery, while it's open. */
    val gallery: StateFlow<GalleryState?> = galleryLoader.state

    /** Shows the photos in the open folder and the folders inside it. */
    fun openGallery() = galleryLoader.open(_state.value.path, sort.value.showHidden)

    fun reloadGallery() = galleryLoader.refresh()

    fun closeGallery() = galleryLoader.close()

    // endregion

    /** Reads [dir] again if the user is still looking at it. */
    private fun reloadIfShowing(dir: String) { if (_state.value.path == dir) open(dir) }

    // region transfers

    /**
     * Runs one transfer, which keeps going if this screen is closed or Hearth goes to the background.
     * [block] returns what to tell the user once it's done, if anything.
     */
    private fun transfer(
        label: String,
        failure: String,
        cancelled: String = "Cancelled",
        block: suspend (TransferProgress) -> String?,
    ) {
        val started = transfers.start(label, failure, cancelled, onMessage = { _messages.tryEmit(it) }, work = block)
        if (!started) _messages.tryEmit("Wait for the current transfer to finish")
    }

    /** Stops the download, upload or "open with" under way. A partly downloaded file is removed from the phone. */
    fun cancelTransfer() = transfers.cancel()

    fun download(entry: FileEntry) = transfer("Downloading ${entry.name}", "Download failed") { progress ->
        downloader.save(entry, progress::update)
        "Saved ${entry.name} to Downloads/Hearth"
    }

    /** Fetches the file and hands it to another app to open ([share] false) or to share. */
    fun openWith(entry: FileEntry, share: Boolean) =
        transfer("Getting ${entry.name}", if (share) "Couldn't share" else "Couldn't open") { progress ->
            val uri = phoneFiles.fetchForSharing(entry, progress::update)
            _launch.value = Launch(uri, mimeTypeOf(entry.name), entry.name, share)
            // On screen, the app picker opening says it all. In the background, the notification says it's
            // ready, and the picker opens when Hearth is back.
            if (inFront()) null else "${entry.name} is ready to ${if (share) "share" else "open"}"
        }

    /** Starts uploading [uris] into the open folder, first asking what to do if some names are taken. */
    fun upload(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (transfers.current.value != null) {
            _messages.tryEmit("Wait for the current transfer to finish")
            return
        }
        val dir = _state.value.path
        viewModelScope.launch {
            val files = uris.mapNotNull { phoneFiles.describe(it) }
            if (files.size < uris.size) _messages.emit("Couldn't read ${plural(uris.size - files.size, "file")}")
            if (files.isEmpty()) return@launch
            // The listing may be out of date, but it's what the user sees; the server would replace silently.
            val taken = _state.value.listing?.takeIf { it.path == dir }?.entries?.map { it.name }?.toSet().orEmpty()
            val existing = files.map { it.name }.filter { it in taken }.toSet()
            if (existing.isEmpty()) startUpload(dir, files, UploadConflict.Replace, taken)
            else _state.update { it.copy(pendingUpload = PendingUpload(dir, files, existing)) }
        }
    }

    fun resolveUpload(choice: UploadConflict?) {
        val pending = _state.value.pendingUpload ?: return
        _state.update { it.copy(pendingUpload = null) }
        if (choice == null) return
        val taken = _state.value.listing?.takeIf { it.path == pending.dir }?.entries?.map { it.name }?.toSet().orEmpty()
        startUpload(pending.dir, pending.files, choice, taken)
    }

    private fun startUpload(dir: String, picked: List<PickedFile>, conflict: UploadConflict, taken: Set<String>) {
        val used = taken.toMutableSet()
        // Decide every target name up front, so two picked files with the same name don't overwrite each other.
        val plan = picked.mapNotNull { f ->
            when {
                f.name !in used -> f to f.name
                conflict == UploadConflict.Skip -> null
                conflict == UploadConflict.Replace -> f to f.name
                else -> f to uniqueName(f.name, used)
            }?.also { used += it.second }
        }
        if (plan.isEmpty()) {
            _messages.tryEmit("Nothing to upload: those files are already there")
            return
        }
        val folder = dir.substringAfterLast('/')
        transfer(uploadLabel(plan[0].second, 0, plan.size), "Upload failed", cancelled = "Upload cancelled") { progress ->
            val failed = mutableListOf<String>()
            var lastError: String? = null
            try {
                plan.forEachIndexed { i, (file, name) ->
                    progress.label(uploadLabel(name, i, plan.size))
                    try {
                        phoneFiles.upload(file, dir, name, progress::update)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed += name
                        lastError = e.message
                    }
                }
            } finally {
                filesChanged()
                reloadIfShowing(dir)
            }
            val done = plan.size - failed.size
            when {
                failed.isEmpty() -> "Uploaded ${plural(done, "file")} to $folder"
                done == 0 -> "Upload failed: ${lastError ?: "unknown error"}"
                else -> "Uploaded $done of ${plan.size}. ${failed.first()} failed: ${lastError ?: "unknown error"}"
            }
        }
    }

    private fun uploadLabel(name: String, index: Int, count: Int) =
        if (count == 1) "Uploading $name" else "Uploading $name (${index + 1} of $count)"

    // endregion

    // region file actions

    /** Runs a quick change on the server, then reloads the folder. Returns false if it failed. */
    private suspend fun change(failure: String, block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CasaException) {
        _messages.emit("$failure: ${e.message}")
        false
    }

    fun createFolder(name: String) {
        val dir = _state.value.path
        viewModelScope.launch {
            if (change("Couldn't create the folder") { client.createFolder(join(dir, name.trim())) }) {
                // A new folder is empty, so the gallery has nothing to look for in it.
                indexStale = true
                reloadIfShowing(dir)
            }
        }
    }

    fun rename(entry: FileEntry, newName: String) {
        val name = newName.trim()
        if (name == entry.name) return
        val dir = parentOf(entry.path)
        viewModelScope.launch {
            val newPath = join(dir, name)
            if (change("Couldn't rename ${entry.name}") { client.rename(entry.path, newPath) }) {
                if (entry.isDir) folderMoved(entry.path, newPath)
                patchIndex { it.renamed(entry.path, newPath) }
                galleryLoader.renamed(entry.path, newPath)
                reloadIfShowing(dir)
            }
        }
    }

    /**
     * The user asked to delete [entries]. Where the server has a trash (ReCasaOS) they go there at once, and the
     * message saying so offers Undo; otherwise, and for any the trash won't take, [FilesState.confirmDelete] asks
     * first, since that delete is for good.
     */
    fun requestDelete(entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        viewModelScope.launch {
            if (!client.hasTrash()) {
                _state.update { it.copy(confirmDelete = DeleteConfirm(entries)) }
                return@launch
            }
            val refusals = try {
                client.moveToTrash(entries.map { it.path })
            } catch (e: CasaException) {
                _messages.emit("Couldn't delete: ${e.message}")
                return@launch
            }
            // The server answers with each path as it spells it, which is normally as sent.
            val refusedPaths = refusals.mapTo(HashSet()) { it.path }
            val refusedNames = refusals.mapTo(HashSet()) { it.path.substringAfterLast('/') }
            val refused = entries.filter { it.path in refusedPaths }.takeIf { it.size == refusals.size }
                ?: entries.filter { it.path in refusedPaths || it.name in refusedNames }
            val moved = entries - refused.toSet()
            if (moved.isNotEmpty()) {
                removed(moved)
                _trashed.emit(Trashed("Moved ${what(moved)} to the trash", moved))
            }
            if (refused.isNotEmpty()) {
                val why = refusals.map { it.reason.trim().trimEnd('.') }.filter { it.isNotEmpty() }.distinct().singleOrNull()
                _state.update { it.copy(confirmDelete = DeleteConfirm(refused, why?.replaceFirstChar(Char::uppercaseChar) ?: "The trash can't take them")) }
            }
        }
    }

    /** The user said no to [FilesState.confirmDelete]. */
    fun cancelDelete() = _state.update { it.copy(confirmDelete = null) }

    /** Deletes [FilesState.confirmDelete] for good, as the user agreed. */
    fun confirmDelete() {
        val entries = _state.value.confirmDelete?.entries ?: return
        _state.update { it.copy(confirmDelete = null) }
        viewModelScope.launch {
            if (change("Couldn't delete") { client.delete(entries.map { it.path }) }) {
                removed(entries)
                _messages.emit("Deleted ${what(entries)}")
            }
        }
    }

    /** Follows [entries] being gone from the server: from search, the gallery and the open folder. */
    private fun removed(entries: List<FileEntry>) {
        patchIndex { it.without(entries.map { e -> e.path }) }
        // Pins stay, so Undo brings a pinned folder back pinned; a pin to a folder that's gone offers to unpin it.
        val dirs = entries.filter { it.isDir }.map { it.path }
        if (dirs.isNotEmpty()) prefs.updatePlaces(server) { it.copy(recent = it.recent.withoutWithin(dirs)) }
        galleryLoader.deleted(entries.mapTo(HashSet()) { it.path })
        // Search results can come from any folder, including ones above the open folder.
        val here = _state.value.path
        val gone = entries.firstOrNull { here == it.path || here.startsWith(it.path.trimEnd('/') + "/") }
        if (gone != null) open(parentOf(gone.path))
        else if (entries.any { parentOf(it.path) == here }) open(here)
    }

    /** Puts what [trashed] moved to the trash back where it was. */
    fun undo(trashed: Trashed) {
        val entries = trashed.entries
        viewModelScope.launch {
            try {
                val items = trashedItems(client.trash(), entries.map { it.path })
                if (items.isEmpty()) {
                    _messages.emit("Couldn't put back ${what(entries)}: ${if (entries.size == 1) "it's" else "they're"} no longer in the trash")
                    return@launch
                }
                val back = client.restoreFromTrash(items)
                // Back under the same names, or new ones when those were taken meanwhile: look again for search and the gallery.
                filesChanged()
                val here = _state.value.path
                if ((back + entries.map { it.path }).any { parentOf(it) == here }) open(here)
                _messages.emit(
                    if (items.size == entries.size) "Put back ${what(entries)}"
                    else "Put back ${items.size} of ${entries.size} items. The rest are no longer in the trash.",
                )
            } catch (e: CasaException) {
                _messages.emit("Couldn't put back ${what(entries)}: ${e.message}")
            }
        }
    }

    fun cut(entries: List<FileEntry>, move: Boolean) = _state.update { it.copy(clipboard = Clipboard(entries, move)) }

    fun clearClipboard() = _state.update { it.copy(clipboard = null) }

    /** Gives [clip] back to paste somewhere else, unless the user has cut or copied something since. */
    private fun putBack(clip: Clipboard) = _state.update { if (it.clipboard == null) it.copy(clipboard = clip) else it }

    /**
     * Copies or moves the clipboard into the open folder. Items whose name is taken there are left alone, and stay
     * in the clipboard so they can go somewhere else.
     */
    fun paste() {
        val clip = _state.value.clipboard ?: return
        val dest = _state.value.path
        val problem = when {
            clip.entries.any { parentOf(it.path) == dest } -> when {
                !clip.move -> "Open a different folder to copy into"
                clip.entries.size == 1 -> "That's already in this folder"
                else -> "Those are already in this folder"
            }
            clip.entries.any { it.isDir && (dest == it.path || dest.startsWith(it.path.trimEnd('/') + "/")) } -> "A folder can't go inside itself"
            else -> null
        }
        if (problem != null) {
            _messages.tryEmit(problem)
            return
        }
        if (_state.value.serverTask != null) {
            _messages.tryEmit("Wait for the current ${if (clip.move) "move" else "copy"} to finish")
            return
        }
        fun label(entries: List<FileEntry>) = "${if (clip.move) "Moving" else "Copying"} ${what(entries)} to ${folderName(dest)}"
        _state.update { it.copy(clipboard = null, serverTask = Transfer(label(clip.entries))) }
        viewModelScope.launch {
            try {
                // Read now rather than taken from the screen, which may be out of date.
                var taken = emptySet<String>()
                if (!change(if (clip.move) "Couldn't move" else "Couldn't copy") { taken = namesNow(dest) }) {
                    putBack(clip)
                    return@launch
                }
                val plan = planPaste(clip.entries, taken)
                if (plan.send.isEmpty()) {
                    putBack(clip)
                    // Shows what has the names, in case it turned up since the folder was opened.
                    reloadIfShowing(dest)
                    _messages.emit(pasteMessage(clip.move, dest, plan, end = null))
                    return@launch
                }
                _state.update { it.copy(serverTask = Transfer(label(plan.send))) }
                pasteAndFollow(clip, plan, dest)
            } finally {
                _state.update { it.copy(serverTask = null) }
            }
        }
    }

    /**
     * Asks the server to copy or move what [plan] sends of [clip] into [dest], then follows its progress until it's
     * done. The server hides items from [dest]'s listing until their copy or move is over, so the folder is read
     * again only then.
     */
    private suspend fun pasteAndFollow(clip: Clipboard, plan: PastePlan, dest: String) = coroutineScope {
        val reports = Channel<List<ServerOperation>>(Channel.CONFLATED)
        val listening = CompletableDeferred<Unit>()
        // Listening starts first, so the server can't finish a small copy before Hearth hears about it.
        val listener = launch {
            try {
                client.fileOperations(opened = { listening.complete(Unit) }).collect { reports.send(it) }
            } catch (_: CasaException) {
                // Followed by reading the folder instead, below.
            } finally {
                listening.complete(Unit)
                reports.close()
            }
        }
        withTimeoutOrNull(LISTEN_WAIT_MS) { listening.await() }
        val ok = change(if (clip.move) "Couldn't move" else "Couldn't copy") {
            client.transfer(plan.send.map { it.path }, dest, move = clip.move)
        }
        if (!ok) {
            listener.cancel()
            putBack(clip)
            return@coroutineScope
        }
        filesChanged()
        val step = followReports(reports, OperationTracker(clip.move, dest))
        listener.cancel()
        // Lost track of it: look at the folder until everything shows up there.
        val end = step ?: if (landed(dest, plan.send.map { it.name })) OperationStep.Done else null
        filesChanged()
        if (clip.move) {
            val folders = plan.send.filter { it.isDir }
            val moved = if (end == OperationStep.Done) folders else foldersFoundMoved(folders, dest)
            moved.forEach { folderMoved(it.path, join(dest, it.name)) }
        }
        val here = _state.value.path
        if (here == dest || (clip.move && plan.send.any { parentOf(it.path) == here })) open(here)
        if (plan.left.isNotEmpty()) putBack(clip.copy(entries = plan.left))
        _messages.emit(pasteMessage(clip.move, dest, plan, end))
    }

    /** Looks for which of [folders] did get to [dest], after a move that failed or that Hearth lost track of. */
    private suspend fun foldersFoundMoved(folders: List<FileEntry>, dest: String): List<FileEntry> {
        if (folders.isEmpty()) return emptyList()
        val names = HashMap<String, Set<String>>()
        for (dir in (folders.map { parentOf(it.path) } + dest).distinct()) {
            try {
                names[dir] = namesNow(dir)
            } catch (_: CasaException) {
                // Left out: nothing is known about the folders there.
            }
        }
        return movedFolders(folders, dest, names)
    }

    /** The names in [dir] as the server has them now. */
    private suspend fun namesNow(dir: String): Set<String> = client.folder(dir).entries.mapTo(HashSet()) { it.name }

    /** Passes on the progress of the operation [tracker] picks out. Null when the reports stop before it ends. */
    private suspend fun followReports(reports: ReceiveChannel<List<ServerOperation>>, tracker: OperationTracker): OperationStep? {
        while (true) {
            // While anything is queued, the server reports every 3 seconds: a long silence means it's lost.
            val report = withTimeoutOrNull(REPORT_SILENCE_MS) { reports.receiveCatching() } ?: return null
            val operations = report.getOrNull() ?: return null
            when (val step = tracker.next(operations)) {
                is OperationStep.Running -> _state.update { it.copy(serverTask = it.serverTask?.copy(progress = step.progress)) }
                OperationStep.Waiting -> Unit
                else -> return step
            }
        }
    }

    /** Waits for every one of [names] to be listed in [dir], which happens once the server is done with them. False if that takes too long. */
    private suspend fun landed(dir: String, names: List<String>): Boolean {
        val until = SystemClock.elapsedRealtime() + LANDING_WAIT_MS
        while (SystemClock.elapsedRealtime() < until) {
            val listed = try {
                namesNow(dir)
            } catch (_: CasaException) {
                emptySet()
            }
            if (listed.containsAll(names)) return true
            delay(LANDING_POLL_MS)
        }
        return false
    }

    // endregion

    // region previews

    fun fileUrl(entry: FileEntry): String = client.fileUrl(entry.path)

    /** What Coil loads for [entry]'s thumbnail, downloading no more than [download] allows; null for one that keeps its icon. */
    fun thumbnail(entry: FileEntry, download: ThumbnailDownload): PhotoThumbnail? =
        if (hasThumbnail(entry)) PhotoThumbnail(fileUrl(entry), entry, download) else null

    /** The address and headers to play [entry] with. */
    suspend fun stream(entry: FileEntry): Result<Pair<String, Map<String, String>>> = try {
        val headers = client.authHeadersForStreaming()
        Result.success(tailnet?.forPlayer(fileUrl(entry).toHttpUrl(), headers) ?: (fileUrl(entry) to headers))
    } catch (e: CasaException) {
        Result.failure(e)
    } catch (e: TailnetException) {
        Result.failure(e)
    }

    suspend fun readText(entry: FileEntry): Result<String> = try {
        val bytes = client.readStart(entry.path, TEXT_PREVIEW_BYTES)
        Result.success(bytes.toString(Charsets.UTF_8))
    } catch (e: CasaException) {
        Result.failure(e)
    }

    private val _saves = MutableStateFlow(0)

    /** Counts edits saved, so a preview of the file reads it again. */
    val saves: StateFlow<Int> = _saves.asStateFlow()

    /** The whole of a small text file, to edit; fails with a reason to show when it can't be edited. */
    private suspend fun readForEditing(entry: FileEntry): Result<EditableText> = try {
        val bytes = client.readStart(entry.path, EDIT_MAX_BYTES + 1)
        if (bytes.size > EDIT_MAX_BYTES) throw NotEditable("This file is too big to edit in Hearth")
        Result.success(withContext(Dispatchers.Default) { editableText(bytes) })
    } catch (e: CasaException) {
        Result.failure(e)
    } catch (e: NotEditable) {
        Result.failure(e)
    }

    /** The file open in the text editor, if any. Kept here, which turning the phone doesn't rebuild, so the edits stay. */
    private var draft: TextDraft? = null

    /** The editor's draft of [entry]: the one already open, or a new one from the file as it is on the server. */
    suspend fun openDraft(entry: FileEntry): Result<TextDraft> {
        draft?.takeIf { it.path == entry.path }?.let { return Result.success(it) }
        return readForEditing(entry).map { TextDraft(entry.path, it) }.onSuccess { draft = it }
    }

    /** The editor closed: saved, discarded or left. */
    fun closeDraft() {
        draft = null
    }

    /**
     * Saves [edited] over [entry], which held [original] when it was opened. Unless [overwrite], it first checks
     * the file still holds that, so changes made meanwhile (by an app, say) aren't lost without asking.
     */
    suspend fun saveText(entry: FileEntry, original: EditableText, edited: String, overwrite: Boolean): SaveOutcome {
        try {
            if (!overwrite) {
                val now = client.readStart(entry.path, EDIT_MAX_BYTES + 1)
                val same = now.size <= EDIT_MAX_BYTES && runCatching { editableText(now) }.getOrNull() == original
                if (!same) return SaveOutcome.ChangedOnServer
            }
            client.writeText(entry.path, original.saved(edited))
        } catch (e: CasaException) {
            return SaveOutcome.Failed(e.message ?: "Network error")
        }
        _saves.update { it + 1 }
        // Its size and date changed: search and the open folder show it as it is now.
        indexStale = true
        reloadIfShowing(parentOf(entry.path))
        _messages.emit("Saved ${entry.name}")
        return SaveOutcome.Saved
    }

    /** How big a folder is and how many items are in it, which the server works out when asked. */
    suspend fun folderDetails(path: String): Result<FolderDetails> = try {
        coroutineScope {
            val size = async { client.folderSize(path) }
            val count = async { client.folderCount(path) }
            Result.success(FolderDetails(size.await(), count.await()))
        }
    } catch (e: CasaException) {
        Result.failure(e)
    }

    // endregion
}

/** How saving an edited text file went. */
sealed interface SaveOutcome {
    data object Saved : SaveOutcome
    /** The file changed on the server since it was opened, and wasn't saved over. */
    data object ChangedOnServer : SaveOutcome
    data class Failed(val message: String) : SaveOutcome
}

data class FolderDetails(val size: Long, val items: Int)

/** A text file being edited: [original] is what it held when opened, for the check before saving, and [text] what's typed. */
class TextDraft(val path: String, val original: EditableText) {
    var text by mutableStateOf(original.text)
    val changed: Boolean get() = text != original.text
}

/** How long a paste waits for the server's progress reports to start listening before going ahead without them. */
private const val LISTEN_WAIT_MS = 5_000L
/** A copy or move that goes this long without a report is followed by reading its folder instead. */
private const val REPORT_SILENCE_MS = 15_000L
private const val LANDING_POLL_MS = 3_000L
/** How long reading the folder waits for a copy or move to show up there before saying to look later. */
private const val LANDING_WAIT_MS = 10 * 60_000L

const val TEXT_PREVIEW_BYTES = 256 * 1024

/** What a file's menu or a dialog is acting on. */
private sealed interface FileDialog {
    data object NewFolder : FileDialog
    data class Rename(val entry: FileEntry) : FileDialog
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(viewModel: FilesViewModel, snackbar: SnackbarHostState, locked: Boolean) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val index by viewModel.index.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val thumbnails by viewModel.thumbnails.collectAsStateWithLifecycle()
    val thumbnailDownload by viewModel.thumbnailDownload.collectAsStateWithLifecycle()
    val gallery by viewModel.gallery.collectAsStateWithLifecycle()
    val places by viewModel.places.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var dialog by remember { mutableStateOf<FileDialog?>(null) }
    var placesOpen by rememberSaveable { mutableStateOf(false) }
    var detailsOf by remember { mutableStateOf<FileEntry?>(null) }
    var previewPath by rememberSaveable { mutableStateOf<String?>(null) }
    var addMenu by remember { mutableStateOf(false) }
    // Searches the open folder and the whole server; opening another folder starts a fresh search.
    var query by rememberSaveable(state.path) { mutableStateOf("") }
    val q = query.trim()
    val searching = q.isNotEmpty()
    LaunchedEffect(searching) { if (searching) viewModel.ensureIndex() }
    // Items ticked for copying, moving or deleting together, by path. Opening another folder starts over.
    var selected by remember(state.path) { mutableStateOf(emptyMap<String, FileEntry>()) }
    val selecting = selected.isNotEmpty()
    val shown = remember(state.listing, q, sort) {
        val arranged = state.listing?.entries.orEmpty().arranged(sort)
        if (q.isEmpty()) arranged else arranged.filter { it.name.contains(q, true) }
    }
    // After a refresh, forget ticked items that are no longer in the folder.
    LaunchedEffect(state.listing) {
        val listing = state.listing ?: return@LaunchedEffect
        val paths = listing.entries.mapTo(HashSet()) { it.path }
        if (selected.keys.any { parentOf(it) == listing.path && it !in paths }) {
            selected = selected.filterKeys { parentOf(it) != listing.path || it in paths }
        }
    }
    // Matches outside the open folder. Filtering a big index takes a moment, so it runs off the main thread.
    val elsewhere by produceState(SearchHits(emptyList(), 0), index, q, state.path, sort.showHidden) {
        val entries = index?.entries
        if (q.isEmpty() || entries.isNullOrEmpty()) {
            value = SearchHits(emptyList(), 0)
            return@produceState
        }
        val showHidden = sort.showHidden
        value = withContext(Dispatchers.Default) {
            // Only matches are checked for hidden folders, not the whole index.
            searchFiles(entries, q, skipDir = state.path, include = if (showHidden) null else { e: FileEntry -> !isHiddenPath(e.path, ROOT) })
        }
    }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { viewModel.upload(it) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { viewModel.upload(it) }

    BackHandler(enabled = state.canGoUp) { viewModel.up() }
    // Registered later, so it wins: back clears a search before going up a folder.
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
    BackHandler(enabled = gallery != null) { viewModel.closeGallery() }
    BackHandler(enabled = selecting) { selected = emptyMap() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    // Opening another folder makes a new selection, and this outlives that, so it clears whichever is current.
    val clearSelection by rememberUpdatedState({ selected = emptyMap() })
    LaunchedEffect(viewModel) {
        viewModel.trashed.collect { t ->
            clearSelection()
            val undo = snackbar.showSnackbar(t.message, actionLabel = "Undo", withDismissAction = true, duration = SnackbarDuration.Long)
            if (undo == SnackbarResult.ActionPerformed) viewModel.undo(t)
        }
    }
    // Only while Hearth is in front and unlocked: Android ignores the picker from the background, and over the
    // lock screen it would let the file out without the fingerprint or PIN.
    val pendingLaunch by viewModel.launch.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val scope = rememberCoroutineScope()
    LaunchedEffect(pendingLaunch, locked) {
        val l = pendingLaunch ?: return@LaunchedEffect
        if (locked) return@LaunchedEffect
        val target = if (l.share) {
            Intent(Intent.ACTION_SEND).setType(l.mime).putExtra(Intent.EXTRA_STREAM, l.uri)
        } else {
            Intent(Intent.ACTION_VIEW).setDataAndType(l.uri, l.mime)
        }
        // Through the chooser, the grant only reaches the picked app if the link is in the intent's clip data.
        target.clipData = ClipData.newRawUri(l.name, l.uri)
        target.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(target, if (l.share) "Share ${l.name}" else "Open ${l.name} with")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!context.tryStartActivity(chooser)) {
            // Not in this effect, which clearing the launch below restarts.
            scope.launch { snackbar.showSnackbar("No app on this phone can open ${l.name}") }
        }
        viewModel.launched()
    }

    /** Says why nothing opened: the phone's file picker is missing or turned off. */
    fun noPicker() {
        scope.launch { snackbar.showSnackbar("No app on this phone can choose files") }
    }

    fun toggle(entry: FileEntry) {
        selected = if (entry.path in selected) selected - entry.path else selected + (entry.path to entry)
    }

    /** What a bulk action works on: a folder already covers ticked items inside it. */
    fun takeSelection(): List<FileEntry> = selected.values.toList().withoutNested().also { selected = emptyMap() }

    fun openEntry(entry: FileEntry) {
        if (selecting) return toggle(entry)
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        when {
            entry.isDir -> viewModel.open(entry.path)
            previewKind(entry.name) != null -> previewPath = entry.path
            else -> viewModel.openWith(entry, share = false)
        }
    }

    Box(Modifier.fillMaxSize()) {
        val open = gallery
        if (open != null) ReadableGutter(min = 20.dp) { side ->
            Column(Modifier.fillMaxSize()) {
                GalleryBar(
                    open, folderName(open.root), side,
                    selectedCount = selected.size,
                    onBack = { selected = emptyMap(); viewModel.closeGallery() },
                    onSelectAll = { selected = selected + open.photos.associateBy { it.path } },
                    onClearSelection = { selected = emptyMap() },
                )
                state.transfer?.let { TransferBar(it, side, onCancel = viewModel::cancelTransfer) }
                GalleryGrid(
                    open, folderName(open.root), side,
                    thumbnail = { viewModel.thumbnail(it, thumbnailDownload) },
                    selecting = selecting,
                    isSelected = { it.path in selected },
                    // Lambdas, not references to the functions: Compose takes two references to be the same
                    // callback, and would keep the one made before anything was ticked.
                    onOpen = { openEntry(it) },
                    onSelect = { toggle(it) },
                    onRefresh = viewModel::reloadGallery,
                    modifier = Modifier.weight(1f),
                )
            }
        } else ReadableGutter(min = 20.dp) { side ->
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.padding(start = side, end = side, top = 12.dp, bottom = 8.dp)) {
                    ScreenHeader(
                        if (selecting) "${selected.size} selected" else "Files",
                        subtitle = { Breadcrumbs(state.path, onNavigate = viewModel::open) },
                    ) {
                        if (selecting) {
                            IconButton(onClick = {
                                val visible = if (searching) shown + elsewhere.entries else shown
                                selected = selected + visible.associateBy { it.path }
                            }) { Icon(Icons.Rounded.SelectAll, "Select all") }
                            IconButton(onClick = { selected = emptyMap() }) { Icon(Icons.Rounded.Close, "Clear selection") }
                        } else {
                            IconButton(onClick = { placesOpen = true }) { Icon(Icons.Rounded.PushPin, "Pinned and recent folders") }
                            IconButton(onClick = viewModel::openGallery) { Icon(Icons.Rounded.PhotoLibrary, "Show photos as a gallery") }
                            // Shows the view a tap switches to, as file managers do.
                            IconButton(onClick = { viewModel.setThumbnails(!thumbnails) }) {
                                if (thumbnails) Icon(Icons.AutoMirrored.Rounded.ViewList, "Show as a list")
                                else Icon(Icons.Rounded.GridView, "Show as thumbnails")
                            }
                            SortButton(sort, onSortBy = viewModel::sortBy, onShowHidden = viewModel::setShowHidden)
                        }
                    }
                    if (state.listing != null || query.isNotEmpty()) {
                        SearchField(query, { query = it }, "Search all files on the server", Modifier.padding(top = 8.dp))
                    }
                }
                state.transfer?.let { TransferBar(it, side, onCancel = viewModel::cancelTransfer) }
                // CasaOS can't stop a copy or move once it has started, so there's nothing to cancel.
                state.serverTask?.let { TransferBar(it, side, onCancel = null) }
                state.clipboard?.let { clip ->
                    ClipboardBar(clip, side, onCancel = viewModel::clearClipboard, onPaste = viewModel::paste)
                }

                PullToRefreshBox(
                    isRefreshing = state.loading && state.listing != null,
                    onRefresh = { viewModel.reload(); if (searching) viewModel.ensureIndex() },
                    modifier = Modifier.weight(1f),
                ) {
                    val listing = state.listing
                    when {
                        listing == null && state.loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                        listing == null -> EmptyState("Couldn't open this folder", state.error.orEmpty(), icon = Icons.Rounded.CloudOff) {
                            Row {
                                // A pinned folder that was deleted or renamed elsewhere can be let go of here.
                                if (state.path in places.pinned) {
                                    TextButton(onClick = { viewModel.setPinned(state.path, false); viewModel.up() }) { Text("Unpin") }
                                }
                                TextButton(onClick = viewModel::reload) { Text("Try again") }
                            }
                        }
                        listing.entries.isEmpty() && !searching ->
                            EmptyState(
                                "Empty folder",
                                "There's nothing in ${state.path}. Tap + to upload files or make a folder.",
                                icon = Icons.Rounded.FolderOpen,
                            )
                        !sort.showHidden && !searching && listing.entries.all { isHidden(it.name) } ->
                            EmptyState("Only hidden files", "Everything in ${state.path} is hidden.", icon = Icons.Rounded.VisibilityOff) {
                                TextButton(onClick = { viewModel.setShowHidden(true) }) { Text("Show hidden files") }
                            }
                        else -> {
                            val onAction: (FileEntry, FileAction) -> Unit = { entry, action ->
                                when (action) {
                                    FileAction.Select -> toggle(entry)
                                    FileAction.Details -> detailsOf = entry
                                    FileAction.Pin -> viewModel.setPinned(entry.path, entry.path !in places.pinned)
                                    FileAction.OpenWith -> viewModel.openWith(entry, share = false)
                                    FileAction.Share -> viewModel.openWith(entry, share = true)
                                    FileAction.Download -> viewModel.download(entry)
                                    FileAction.Rename -> dialog = FileDialog.Rename(entry)
                                    FileAction.Copy -> viewModel.cut(listOf(entry), move = false)
                                    FileAction.Move -> viewModel.cut(listOf(entry), move = true)
                                    FileAction.Delete -> viewModel.requestDelete(listOf(entry))
                                }
                            }
                            // Room at the bottom so the last item isn't under the + button or the selection's actions.
                            val padding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 96.dp)
                            if (thumbnails) LazyVerticalGrid(
                                columns = GridCells.Adaptive(TileMinWidth),
                                contentPadding = padding,
                                verticalArrangement = Arrangement.spacedBy(TileGap),
                                horizontalArrangement = Arrangement.spacedBy(TileGap),
                            ) {
                                val wide: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
                                if (searching && shown.isNotEmpty()) {
                                    item(key = "here-header", span = wide) { SectionHeader("In ${folderName(state.path)}") }
                                }
                                items(shown, key = { it.path }, contentType = { "tile" }) { entry ->
                                    FileTile(
                                        entry,
                                        thumbnail = viewModel.thumbnail(entry, thumbnailDownload),
                                        onClick = { openEntry(entry) },
                                        onAction = { onAction(entry, it) },
                                        selecting = selecting,
                                        selected = entry.path in selected,
                                        onSelect = { toggle(entry) },
                                        pinned = entry.path in places.pinned,
                                    )
                                }
                                if (searching) {
                                    item(key = "elsewhere-header", span = wide) { SectionHeader("Everywhere else") }
                                    item(key = "elsewhere-status", span = wide) {
                                        SearchStatus(
                                            index, elsewhere, nothingHere = shown.isEmpty(), query = q,
                                            error = state.searchError, onRetry = viewModel::ensureIndex,
                                        )
                                    }
                                    items(elsewhere.entries, key = { "elsewhere:" + it.path }, contentType = { "tile" }) { entry ->
                                        FileTile(
                                            entry,
                                            thumbnail = viewModel.thumbnail(entry, thumbnailDownload),
                                            location = locationOf(entry),
                                            onClick = { openEntry(entry) },
                                            onAction = { onAction(entry, it) },
                                            selecting = selecting,
                                            selected = entry.path in selected,
                                            onSelect = { toggle(entry) },
                                        pinned = entry.path in places.pinned,
                                        )
                                    }
                                }
                            } else LazyColumn(
                                contentPadding = padding,
                                verticalArrangement = Arrangement.spacedBy(GroupGap),
                            ) {
                                if (searching && shown.isNotEmpty()) {
                                    item(key = "here-header") { SectionHeader("In ${folderName(state.path)}", Modifier.padding(bottom = 6.dp)) }
                                }
                                itemsIndexed(shown, key = { _, it -> it.path }) { i, entry ->
                                    FileRow(
                                        entry,
                                        groupShape(i, shown.size),
                                        onClick = { openEntry(entry) },
                                        onAction = { onAction(entry, it) },
                                        selecting = selecting,
                                        selected = entry.path in selected,
                                        onSelect = { toggle(entry) },
                                        pinned = entry.path in places.pinned,
                                    )
                                }
                                if (searching) {
                                    item(key = "elsewhere-header") { SectionHeader("Everywhere else", Modifier.padding(top = 8.dp, bottom = 6.dp)) }
                                    item(key = "elsewhere-status") {
                                        SearchStatus(
                                            index, elsewhere, nothingHere = shown.isEmpty(), query = q,
                                            error = state.searchError, onRetry = viewModel::ensureIndex,
                                        )
                                    }
                                    itemsIndexed(elsewhere.entries, key = { _, it -> "elsewhere:" + it.path }) { i, entry ->
                                        FileRow(
                                            entry,
                                            groupShape(i, elsewhere.entries.size),
                                            location = locationOf(entry),
                                            onClick = { openEntry(entry) },
                                            onAction = { onAction(entry, it) },
                                            selecting = selecting,
                                            selected = entry.path in selected,
                                            onSelect = { toggle(entry) },
                                        pinned = entry.path in places.pinned,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (selecting) {
            // Copying or moving out of the gallery goes back to the folders, to pick where the photos go.
            SelectionActions(
                onCopy = { viewModel.cut(takeSelection(), move = false); viewModel.closeGallery() },
                onMove = { viewModel.cut(takeSelection(), move = true); viewModel.closeGallery() },
                onDelete = { viewModel.requestDelete(selected.values.toList().withoutNested()) },
                modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 20.dp),
            )
        } else if (open == null) Box(Modifier.align(Alignment.BottomEnd).padding(20.dp)) {
            FloatingActionButton(onClick = { addMenu = true }) { Icon(Icons.Rounded.Add, "Upload or create a folder") }
            DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                DropdownMenuItem(
                    text = { Text("Upload photos & videos") },
                    leadingIcon = { Icon(Icons.Rounded.PhotoLibrary, null) },
                    onClick = {
                        addMenu = false
                        if (!pickMedia.tryLaunch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))) noPicker()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Upload files") },
                    leadingIcon = { Icon(Icons.Rounded.UploadFile, null) },
                    onClick = { addMenu = false; if (!pickFiles.tryLaunch(arrayOf("*/*"))) noPicker() },
                )
                DropdownMenuItem(
                    text = { Text("New folder") },
                    leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null) },
                    onClick = { addMenu = false; dialog = FileDialog.NewFolder },
                )
            }
        }
    }

    when (val d = dialog) {
        FileDialog.NewFolder -> NameDialog(
            title = "New folder",
            initial = "",
            confirm = "Create",
            taken = state.listing?.entries?.map { it.name }?.toSet().orEmpty(),
            onDismiss = { dialog = null },
            onConfirm = { viewModel.createFolder(it); dialog = null },
        )
        is FileDialog.Rename -> NameDialog(
            title = "Rename",
            initial = d.entry.name,
            confirm = "Rename",
            taken = viewModel.namesIn(parentOf(d.entry.path)) - d.entry.name,
            onDismiss = { dialog = null },
            onConfirm = { viewModel.rename(d.entry, it); dialog = null },
        )
        null -> Unit
    }

    state.confirmDelete?.let { d ->
        AlertDialog(
            onDismissRequest = viewModel::cancelDelete,
            title = {
                val what = d.entries.singleOrNull()?.name ?: plural(d.entries.size, "item")
                Text(if (d.refused != null) "Delete $what for good?" else "Delete $what?")
            },
            text = { Text(listOfNotNull(d.refused?.let { "$it." }, deleteWarning(d.entries)).joinToString("\n\n")) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.confirmDelete()
                    selected = emptyMap()
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelDelete) { Text("Cancel") } },
        )
    }

    state.pendingUpload?.let { UploadConflictDialog(it, onChoice = viewModel::resolveUpload) }

    if (placesOpen) {
        PlacesSheet(
            places = places,
            current = state.path.takeIf { state.canGoUp },
            onOpen = { placesOpen = false; query = ""; viewModel.open(it) },
            onPin = viewModel::setPinned,
            onClearRecent = viewModel::clearRecent,
            onDismiss = { placesOpen = false },
        )
    }

    detailsOf?.let { entry ->
        FileDetailsSheet(
            entry,
            location = parentOf(entry.path),
            details = viewModel::folderDetails,
            onOpenLocation = if (parentOf(entry.path) == state.path) null else {
                { detailsOf = null; query = ""; viewModel.open(parentOf(entry.path)) }
            },
            onDismiss = { detailsOf = null },
        )
    }

    // A preview can be opened from the gallery, from the folder or from search results anywhere on the server.
    val previewEntry = previewPath?.let { p ->
        gallery?.photos?.firstOrNull { it.path == p }
            ?: state.listing?.entries?.firstOrNull { it.path == p }
            ?: index?.entries?.firstOrNull { it.path == p }
    }
    if (previewEntry != null) {
        FilePreview(
            entry = previewEntry,
            viewModel = viewModel,
            transfer = state.transfer,
            onClose = { previewPath = null },
            // From the gallery, swiping goes on to the photos either side.
            album = gallery?.photos.orEmpty(),
        )
    }
}

/** What deleting [entries] does, spelled out before the user confirms. */
private fun deleteWarning(entries: List<FileEntry>): String {
    val folders = entries.count { it.isDir }
    val files = entries.size - folders
    val what = when {
        entries.size == 1 -> if (folders == 1) "The folder and everything in it are" else "The file is"
        folders == 0 -> "${plural(files, "file")} are"
        files == 0 -> "${plural(folders, "folder")} and everything in them are"
        else -> "${plural(files, "file")} and ${plural(folders, "folder")}, with everything in ${if (folders == 1) "it" else "them"}, are"
    }
    return "$what deleted from the server. This can't be undone."
}

/** Picks the folder order (tap the current one again to reverse it) and whether hidden files show. */
@Composable
private fun SortButton(sort: FileSort, onSortBy: (SortBy) -> Unit, onShowHidden: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, "Sort and view options") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                "Sort by",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            SortBy.entries.forEach { by ->
                val current = by == sort.by
                DropdownMenuItem(
                    text = { Text(by.label, color = if (current) MaterialTheme.colorScheme.primary else Color.Unspecified) },
                    leadingIcon = { RadioButton(selected = current, onClick = null) },
                    trailingIcon = if (current) {
                        { Text(directionLabel(sort), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
                    } else null,
                    onClick = { onSortBy(by) },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text("Show hidden files") },
                leadingIcon = { Checkbox(checked = sort.showHidden, onCheckedChange = null) },
                onClick = { onShowHidden(!sort.showHidden) },
            )
        }
    }
}

/** The current direction in words, e.g. "A–Z" or "Newest first". */
private fun directionLabel(sort: FileSort): String = when (sort.by) {
    SortBy.Name -> if (sort.descending) "Z–A" else "A–Z"
    SortBy.Size -> if (sort.descending) "Largest" else "Smallest"
    SortBy.Date -> if (sort.descending) "Newest" else "Oldest"
}

/** How far the server-wide search has got, or why there's nothing (more) to show. */
@Composable
private fun SearchStatus(
    index: FileIndex?,
    hits: SearchHits,
    nothingHere: Boolean,
    query: String,
    error: String?,
    onRetry: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.bodyMedium
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (error != null) {
            Text(error, style = style, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetry) { Text("Retry") }
        } else if (index == null || !index.done) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                val scanned = index?.foldersScanned ?: 0
                Text(
                    if (scanned == 0) "Searching the server…" else "Searching the server… ${plural(scanned, "folder")} checked",
                    Modifier.padding(start = 10.dp),
                    style = style,
                    color = muted,
                )
            }
        } else if (hits.total == 0) {
            Text(
                if (nothingHere) "Nothing on the server matches \"$query\"." else "No other matches on the server.",
                style = style,
                color = muted,
            )
        }
        if (hits.total > hits.entries.size) {
            Text("Showing the best ${hits.entries.size} of ${hits.total} matches. Type more to narrow it down.", style = style, color = muted)
        }
        if (index?.truncated == true) {
            Text("The server has a lot of files: only the first ${"%,d".format(INDEX_MAX_ENTRIES)} were searched.", style = style, color = muted)
        }
    }
}

/** The folder an entry is in, relative to the top of Files, e.g. "Media/Movies". */
private fun locationOf(entry: FileEntry): String =
    parentOf(entry.path).removePrefix(ROOT).trim('/').ifEmpty { folderName(ROOT) }

/** A transfer's progress, with ✕ to cancel it unless [onCancel] is null. */
@Composable
private fun TransferBar(t: Transfer, side: Dp, onCancel: (() -> Unit)?) {
    // The button's own padding stands in for most of the gutter on its side.
    val end = if (onCancel != null) (side - 12.dp).coerceAtLeast(0.dp) else side
    Row(Modifier.padding(start = side, end = end), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(t.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val p = t.progress
            if (p != null) LinearProgressIndicator(progress = { p }, Modifier.fillMaxWidth().padding(top = 6.dp))
            else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
        }
        if (onCancel != null) IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel") }
    }
}

/** Shown while items are cut or copied: browse to the destination, then paste. */
@Composable
private fun ClipboardBar(clip: Clipboard, side: Dp, onCancel: () -> Unit, onPaste: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.padding(horizontal = side, vertical = 6.dp).fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val what = if (clip.entries.size == 1) clip.entries[0].name else plural(clip.entries.size, "item")
            Column(Modifier.weight(1f)) {
                Text(if (clip.move) "Moving" else "Copying", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(what, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            TextButton(onClick = onCancel) { Text("Cancel") }
            Button(onClick = onPaste) { Text(if (clip.move) "Move here" else "Paste here") }
        }
    }
}

/** What can be done with the ticked items, floating over the bottom of the list where the + button usually is. */
@Composable
private fun SelectionActions(onCopy: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(28.dp),
        shadowElevation = 6.dp,
        modifier = modifier,
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SelectionAction("Copy", Icons.Rounded.ContentCopy, onCopy)
            SelectionAction("Move", Icons.AutoMirrored.Rounded.DriveFileMove, onMove)
            SelectionAction("Delete", Icons.Rounded.Delete, onDelete, tint = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun SelectionAction(label: String, icon: ImageVector, onClick: () -> Unit, tint: Color = MaterialTheme.colorScheme.onSurface) {
    TextButton(onClick = onClick) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Spacer(Modifier.width(8.dp))
        Text(label, color = tint)
    }
}

@Composable
private fun Breadcrumbs(path: String, onNavigate: (String) -> Unit) {
    val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
    Row(Modifier.horizontalScroll(rememberScrollState(Int.MAX_VALUE)), verticalAlignment = Alignment.CenterVertically) {
        segments.forEachIndexed { i, name ->
            val target = "/" + segments.take(i + 1).joinToString("/")
            val last = i == segments.lastIndex
            Text(
                name,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !last, onClickLabel = "Open $name") { onNavigate(target) }
                    .padding(vertical = 2.dp),
                color = if (last) LocalContentColor.current else MaterialTheme.colorScheme.primary,
            )
            if (!last) Icon(Icons.Rounded.ChevronRight, null, Modifier.padding(horizontal = 2.dp).size(16.dp), tint = MaterialTheme.colorScheme.outline)
        }
    }
}

private enum class FileAction(
    val label: String,
    val icon: ImageVector,
    val filesOnly: Boolean = false,
    val foldersOnly: Boolean = false,
) {
    Select("Select", Icons.Rounded.CheckCircle),
    Details("Details", Icons.Rounded.Info),
    Pin("Pin", Icons.Rounded.PushPin, foldersOnly = true),
    OpenWith("Open with…", Icons.AutoMirrored.Rounded.OpenInNew, filesOnly = true),
    Share("Share", Icons.Rounded.Share, filesOnly = true),
    Download("Download", Icons.Rounded.Download, filesOnly = true),
    Rename("Rename", Icons.Rounded.DriveFileRenameOutline),
    Copy("Copy to…", Icons.Rounded.ContentCopy),
    Move("Move to…", Icons.AutoMirrored.Rounded.DriveFileMove),
    Delete("Delete", Icons.Rounded.Delete),
}

/**
 * Tap opens and the ⋮ button shows the item's actions; long-press ticks it, to act on several items together.
 * While [selecting], a checkbox stands in for ⋮ and [onClick] is expected to tick the row instead of opening it.
 */
@Composable
private fun FileRow(
    entry: FileEntry,
    shape: Shape,
    onClick: () -> Unit,
    onAction: (FileAction) -> Unit,
    selecting: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    location: String? = null,
    pinned: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    Box {
        HearthCard(
            Modifier.fillMaxWidth().then(if (selecting) Modifier.semantics { this.selected = selected } else Modifier),
            shape = shape,
            onClick = onClick,
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onSelect()
            },
        ) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                // Folders carry the accent; files get a neutral tile so folders are easy to pick out.
                if (selected) {
                    IconTile(Icons.Rounded.Check, tint = MaterialTheme.colorScheme.onPrimary, container = MaterialTheme.colorScheme.primary)
                } else if (entry.isDir) {
                    IconTile(iconFor(entry))
                } else {
                    IconTile(
                        iconFor(entry),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        container = MaterialTheme.colorScheme.surfaceContainerHighest,
                    )
                }
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val meta = remember(entry) {
                        listOfNotNull(if (entry.isDir) null else formatBytes(entry.size), formatModified(entry.modified)).joinToString(" · ")
                    }
                    if (location != null) {
                        Text(
                            "in $location",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (meta.isNotEmpty()) {
                        Text(meta, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (selecting) {
                    // The same size as the ⋮ button, so rows don't shift when selecting starts.
                    Box(Modifier.size(48.dp), Alignment.Center) { Checkbox(checked = selected, onCheckedChange = null) }
                } else {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Actions for ${entry.name}") }
                }
            }
        }
        FileMenu(entry, pinned, expanded = menu, onDismiss = { menu = false }, onAction = onAction)
    }
}

/** An item's ⋮ menu, the same in the list and in the thumbnail view. [pinned] is whether the folder is pinned. */
@Composable
private fun FileMenu(entry: FileEntry, pinned: Boolean, expanded: Boolean, onDismiss: () -> Unit, onAction: (FileAction) -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, offset = DpOffset(14.dp, 0.dp)) {
        FileAction.entries.filter { if (entry.isDir) !it.filesOnly else !it.foldersOnly }.forEach { action ->
            if (action == FileAction.Rename && !entry.isDir) HorizontalDivider()
            if (action == FileAction.Delete) HorizontalDivider()
            val danger = action == FileAction.Delete
            val label = if (action == FileAction.Pin && pinned) "Unpin" else action.label
            DropdownMenuItem(
                text = { Text(label, color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified) },
                leadingIcon = { Icon(action.icon, null, tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                onClick = { onDismiss(); onAction(action) },
            )
        }
    }
}

/** The narrowest a tile in the thumbnail view gets before the grid drops a column: three across on most phones. */
private val TileMinWidth = 112.dp
private val TileGap = 8.dp
private val TileShape = RoundedCornerShape(20.dp)

/**
 * An item in the thumbnail view: a photo shows itself, anything else its icon. Tap, long-press and ⋮ do what
 * they do on a [FileRow]. ⋮ sits in the corner of the picture so the name gets the tile's whole width, and
 * while [selecting] a tick mark takes its place.
 */
@Composable
private fun FileTile(
    entry: FileEntry,
    thumbnail: PhotoThumbnail?,
    onClick: () -> Unit,
    onAction: (FileAction) -> Unit,
    selecting: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    location: String? = null,
    pinned: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    // Whether the photo is showing, rather than the icon that stands in for it.
    var pictured by remember(thumbnail?.url) { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    Box {
        HearthCard(
            Modifier.fillMaxWidth().then(if (selecting) Modifier.semantics { this.selected = selected } else Modifier),
            shape = TileShape,
            onClick = onClick,
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onSelect()
            },
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                Thumbnail(entry, thumbnail, pictured, onPictured = { pictured = it }, Modifier.matchParentSize())
                if (selected) Box(Modifier.matchParentSize().background(scheme.primary.copy(alpha = 0.35f)))
                // Over a photo, the corner controls are white on a dark spot so they show on any picture.
                val spot = if (pictured) Color.Black.copy(alpha = 0.4f) else Color.Transparent
                if (selecting) {
                    Box(Modifier.align(Alignment.TopEnd).size(TileCorner), Alignment.Center) { TickMark(selected, pictured) }
                } else {
                    Box(
                        Modifier.align(Alignment.TopEnd).size(TileCorner).clip(CircleShape).clickable(role = Role.Button) { menu = true },
                        Alignment.Center,
                    ) {
                        Box(Modifier.size(28.dp).background(spot, CircleShape), Alignment.Center) {
                            Icon(
                                Icons.Rounded.MoreVert, "Actions for ${entry.name}", Modifier.size(20.dp),
                                tint = if (pictured) Color.White else scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            // Room for a name of two lines, so the tiles in a row end level whatever the length of their names.
            val nameStyle = MaterialTheme.typography.titleSmall
            val detailStyle = MaterialTheme.typography.labelMedium
            val textHeight = with(LocalDensity.current) { nameStyle.lineHeight.toDp() * 2 + detailStyle.lineHeight.toDp() }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).heightIn(min = textHeight)) {
                Text(entry.name, style = nameStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val detail = remember(entry, location) {
                    when {
                        location != null -> "in $location"
                        entry.isDir -> formatModified(entry.modified) ?: "Folder"
                        else -> formatBytes(entry.size)
                    }
                }
                Text(
                    detail,
                    style = detailStyle,
                    color = if (location != null) scheme.primary else scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        FileMenu(entry, pinned, expanded = menu, onDismiss = { menu = false }, onAction = onAction)
    }
}

/** The size of the touch target in the corner of a tile's picture. */
private val TileCorner = 44.dp

/**
 * The circle in the corner of a tile or gallery photo while items are being ticked: filled once [selected].
 * Over a photo ([pictured]) the empty circle is white on a dark spot, so it shows on any picture.
 */
@Composable
internal fun TickMark(selected: Boolean, pictured: Boolean) {
    val scheme = MaterialTheme.colorScheme
    if (selected) {
        Box(Modifier.size(24.dp).background(scheme.primary, CircleShape), Alignment.Center) {
            Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = scheme.onPrimary)
        }
    } else {
        val spot = if (pictured) Color.Black.copy(alpha = 0.4f) else Color.Transparent
        Box(Modifier.size(24.dp).background(spot, CircleShape).border(2.dp, if (pictured) Color.White else scheme.outline, CircleShape))
    }
}

/**
 * The top of a [FileTile], and a photo in the gallery: the photo's [thumbnail], cropped to fill, or the item's
 * icon if it has no picture to show. [onPictured] says whether the photo is on screen, rather than the icon.
 */
@Composable
internal fun Thumbnail(
    entry: FileEntry,
    thumbnail: PhotoThumbnail?,
    pictured: Boolean,
    onPictured: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    // Folders carry the accent, as in the list.
    val tint = if (entry.isDir) scheme.primary else scheme.onSurfaceVariant
    val container = if (entry.isDir) scheme.primary.copy(alpha = 0.14f) else scheme.surfaceContainerHighest
    Box(modifier.background(container), Alignment.Center) {
        // The icon stands in until the photo arrives, and stays if the photo can't be shown.
        if (!pictured) Icon(iconFor(entry), null, Modifier.size(40.dp), tint = tint)
        if (thumbnail != null) {
            val context = LocalContext.current
            val request = remember(thumbnail) {
                ImageRequest.Builder(context)
                    .data(thumbnail)
                    .memoryCacheKey(thumbnail.memoryKey)
                    // Coming onto or off Wi-Fi asks again, which shouldn't blank the photo meanwhile.
                    .placeholderMemoryCacheKey(thumbnail.otherMemoryKey)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onSuccess = { onPictured(true) },
                onError = { onPictured(false) },
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

/** Asks for a file or folder name, refusing ones that can't be used or are already taken. */
@Composable
internal fun NameDialog(
    title: String,
    initial: String,
    confirm: String,
    taken: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    // Select the name without its extension, so typing replaces just that, as file managers do.
    val stem = initial.lastIndexOf('.').takeIf { it > 0 } ?: initial.length
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, stem))) }
    val focus = remember { FocusRequester() }
    val name = value.text.trim()
    val problem = nameProblem(name) ?: if (name in taken) "Something with that name is already here" else null
    val changed = name != initial
    LaunchedEffect(Unit) { focus.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                isError = problem != null && value.text.isNotEmpty() && changed,
                supportingText = { if (problem != null && value.text.isNotEmpty() && changed) Text(problem) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (problem == null && changed) onConfirm(name) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = problem == null && changed) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun UploadConflictDialog(pending: PendingUpload, onChoice: (UploadConflict?) -> Unit) {
    val n = pending.existing.size
    val folder = pending.dir.substringAfterLast('/')
    AlertDialog(
        onDismissRequest = { onChoice(null) },
        title = { Text(if (n == 1) "${pending.existing.first()} is already in $folder" else "$n files are already in $folder") },
        text = {
            Column {
                Text("What should happen to ${if (n == 1) "it" else "them"}?", Modifier.padding(bottom = 8.dp))
                ConflictOption("Skip", "Upload only the new files", onClick = { onChoice(UploadConflict.Skip) })
                ConflictOption("Keep both", "Upload with a new name, like photo (1).jpg", onClick = { onChoice(UploadConflict.KeepBoth) })
                ConflictOption("Replace", "Overwrite the files on the server", onClick = { onChoice(UploadConflict.Replace) })
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { onChoice(null) }) { Text("Cancel") } },
    )
}

@Composable
private fun ConflictOption(title: String, detail: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

private fun iconFor(e: FileEntry): ImageVector {
    if (e.isDir) return Icons.Rounded.Folder
    return when (e.name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "svg" -> Icons.Rounded.Image
        "mp4", "mkv", "mov", "avi", "webm" -> Icons.Rounded.Movie
        "mp3", "flac", "wav", "m4a", "ogg", "opus" -> Icons.Rounded.Audiotrack
        "zip", "rar", "7z", "tar", "gz", "xz", "bz2" -> Icons.Rounded.FolderZip
        "pdf", "txt", "md", "doc", "docx", "odt", "csv", "xls", "xlsx" -> Icons.Rounded.Description
        "apk" -> Icons.Rounded.Android
        else -> Icons.AutoMirrored.Rounded.InsertDriveFile
    }
}

private val dateFormat: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())

private fun formatModified(iso: String?): String? =
    iso?.let { runCatching { dateFormat.format(Instant.parse(it)) }.getOrNull() }
