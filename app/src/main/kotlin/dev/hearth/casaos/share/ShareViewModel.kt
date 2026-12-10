package dev.hearth.casaos.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.hearth.casaos.data.CasaClient
import dev.hearth.casaos.data.CasaException
import dev.hearth.casaos.data.FileEntry
import dev.hearth.casaos.data.FileSort
import dev.hearth.casaos.data.OutgoingFile
import dev.hearth.casaos.data.ShareInput
import dev.hearth.casaos.data.SharedFile
import dev.hearth.casaos.data.SharedFiles
import dev.hearth.casaos.data.Transfers
import dev.hearth.casaos.data.arranged
import dev.hearth.casaos.data.uploadNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where uploads start on a server that hasn't had one yet, and the top of what can be browsed, as in Files. */
const val SHARE_ROOT = "/DATA"

data class ShareState(
    /** What was shared, once it's been read; null until then. */
    val files: List<SharedFile>? = null,
    /** The saved server it goes to; null with no server signed in. */
    val server: String? = null,
    val path: String = SHARE_ROOT,
    /** The folders inside [path], and how many files sit beside them. */
    val folders: List<FileEntry> = emptyList(),
    val fileCount: Int = 0,
    /** Every name in [path], so uploads don't replace anything. Null until it's been read. */
    val taken: Set<String>? = null,
    val loading: Boolean = true,
    val error: String? = null,
    /** Opening the shared files, before the upload starts. */
    val preparing: Boolean = false,
    /** Set once the upload has started: what to tell the user as the screen closes. */
    val started: String? = null,
) {
    val canGoUp: Boolean get() = path != SHARE_ROOT && path != "/"
    val canUpload: Boolean get() = server != null && taken != null && !loading && !preparing && started == null && !files.isNullOrEmpty()
}

private fun join(dir: String, name: String) = dir.trimEnd('/') + "/" + name
private fun parentOf(path: String) = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }
internal fun folderName(path: String) = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
private fun plural(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"

/**
 * Picks the server folder that files shared from another app go to, then starts their upload. The upload
 * runs in [transfers], like one started in Files, so it carries on after the share screen closes.
 */
class ShareViewModel(
    input: ShareInput,
    private val shared: SharedFiles,
    initialServer: String?,
    private val clientFor: (String) -> CasaClient,
    private val transfers: Transfers,
    private val sort: () -> FileSort,
    private val lastFolder: (server: String) -> String?,
    private val rememberFolder: (server: String, path: String) -> Unit,
    /** Told about each finished upload's folder, so Files shows the new files. */
    private val onUploaded: (server: String, dir: String) -> Unit,
    /** What a finished upload has to say. The share screen is gone by then. */
    private val onMessage: (String) -> Unit,
) : ViewModel() {
    private val _state = MutableStateFlow(ShareState(server = initialServer))
    val state: StateFlow<ShareState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            val files = shared.describe(input)
            _state.update { it.copy(files = files) }
        }
        if (initialServer != null) open(lastFolder(initialServer) ?: SHARE_ROOT, fallBack = true)
    }

    /** Sends the files to [server] instead, starting in the folder last used there. */
    fun pickServer(server: String) {
        if (server == _state.value.server) return
        _state.update { it.copy(server = server) }
        open(lastFolder(server) ?: SHARE_ROOT, fallBack = true)
    }

    /**
     * Shows [path]. With [fallBack], a folder that's gone (the one last used, say) opens [SHARE_ROOT] instead;
     * a server that can't be reached says so where it is.
     */
    fun open(path: String, fallBack: Boolean = false) {
        val server = _state.value.server ?: return
        loadJob?.cancel()
        _state.update { it.copy(path = path, loading = true, error = null, taken = null) }
        loadJob = viewModelScope.launch {
            try {
                val listing = clientFor(server).folder(path)
                val folders = listing.entries.filter { it.isDir }.arranged(sort())
                _state.update {
                    it.copy(
                        folders = folders,
                        fileCount = listing.entries.count { e -> !e.isDir },
                        taken = listing.entries.mapTo(HashSet()) { e -> e.name },
                        loading = false,
                    )
                }
            } catch (e: CasaException) {
                if (fallBack && path != SHARE_ROOT && e !is CasaException.Network) return@launch open(SHARE_ROOT)
                _state.update { it.copy(folders = emptyList(), fileCount = 0, loading = false, error = e.message) }
            }
        }
    }

    fun up() {
        val s = _state.value
        if (s.canGoUp) open(parentOf(s.path))
    }

    fun retry() = open(_state.value.path)

    fun createFolder(name: String) {
        val server = _state.value.server ?: return
        val path = join(_state.value.path, name.trim())
        viewModelScope.launch {
            try {
                clientFor(server).createFolder(path)
                open(path)
            } catch (e: CasaException) {
                _messages.emit("Couldn't create the folder: ${e.message}")
            }
        }
    }

    /** Opens the shared files and starts uploading them into the folder showing. */
    fun upload() {
        val s = _state.value
        val server = s.server ?: return
        val files = s.files ?: return
        val taken = s.taken ?: return
        if (!s.canUpload) return
        if (transfers.current.value != null) {
            _messages.tryEmit("Wait for the current upload or download to finish")
            return
        }
        val dir = s.path
        _state.update { it.copy(preparing = true) }
        viewModelScope.launch {
            val opened = mutableListOf<OutgoingFile>()
            var unreadable = 0
            var handedOver = false
            try {
                for (file in files) {
                    try {
                        opened += shared.open(file)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        unreadable++
                    }
                }
                if (opened.isEmpty()) {
                    _messages.emit(if (files.size == 1) "Couldn't read ${files[0].name}" else "Couldn't read any of those files")
                    return@launch
                }
                val plan = opened.zip(uploadNames(opened.map { it.name }, taken))
                handedOver = start(server, dir, plan, unreadable)
                if (!handedOver) {
                    _messages.emit("Wait for the current upload or download to finish")
                    return@launch
                }
                rememberFolder(server, dir)
                val what = if (plan.size == 1) plan[0].second else plural(plan.size, "file")
                _state.update { it.copy(started = "Uploading $what to ${folderName(dir)}") }
            } finally {
                if (!handedOver) opened.forEach { it.close() }
                _state.update { it.copy(preparing = false) }
            }
        }
    }

    /** Starts the upload in [transfers]. False if another transfer got there first. */
    private fun start(server: String, dir: String, plan: List<Pair<OutgoingFile, String>>, unreadable: Int): Boolean {
        val client = clientFor(server)
        val folder = folderName(dir)
        fun label(name: String, i: Int) = if (plan.size == 1) "Uploading $name" else "Uploading $name (${i + 1} of ${plan.size})"
        val started = transfers.start(label(plan[0].second, 0), "Upload failed", "Upload cancelled", onMessage) { progress ->
            val failed = mutableListOf<String>()
            var lastError: String? = null
            try {
                plan.forEachIndexed { i, (file, name) ->
                    progress.label(label(name, i))
                    try {
                        file.input.use { client.upload(dir, name, file.size, it, progress::update) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed += name
                        lastError = e.message
                    }
                }
            } finally {
                plan.forEach { it.first.close() }
                onUploaded(server, dir)
            }
            val done = plan.size - failed.size
            val skipped = if (unreadable > 0) ". ${plural(unreadable, "other file")} couldn't be read" else ""
            when {
                failed.isEmpty() -> "Uploaded ${plural(done, "file")} to $folder$skipped"
                done == 0 -> "Upload failed: ${lastError ?: "unknown error"}"
                else -> "Uploaded $done of ${plan.size} to $folder. ${failed.first()} failed: ${lastError ?: "unknown error"}"
            }
        }
        return started
    }
}
