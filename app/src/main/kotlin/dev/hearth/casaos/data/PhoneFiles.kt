package dev.hearth.casaos.data

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.nio.file.Files

/** A file picked on the phone for upload. */
data class PickedFile(val uri: Uri, val name: String, val size: Long)

/**
 * Moves files between the phone and the server: uploads files the user picked, and keeps temporary copies of
 * server files so another app can open them or they can be shared.
 */
class PhoneFiles(private val context: Context, private val client: CasaClient) {

    private val openDir get() = File(context.cacheDir, "open")

    /** Name and size of a picked file, or null if the phone can't read it. */
    suspend fun describe(uri: Uri): PickedFile? = withContext(Dispatchers.IO) {
        describePhoneFile(context, uri)?.let { PickedFile(uri, it.name, it.size) }
    }

    /** Uploads [file] into the server folder [dir] as [name]. */
    suspend fun upload(file: PickedFile, dir: String, name: String, onProgress: (Long, Long) -> Unit) {
        client.uploadMeasured(dir, name, file.size, onProgress) {
            context.contentResolver.openInputStream(file.uri) ?: throw CasaException.Network("Couldn't read ${file.name}")
        }
    }

    /**
     * Downloads [entry] into Hearth's cache and returns a link other apps may read, for "Open with" and "Share".
     * Each download gets its own copy; only copies older than 24 hours are cleared.
     */
    suspend fun fetchForSharing(entry: FileEntry, onProgress: (Long, Long) -> Unit): Uri {
        val target = withContext(Dispatchers.IO) {
            createSharedFile(openDir, entry.name)
        }
        try {
            withContext(Dispatchers.IO) { target.outputStream() }.use { client.download(entry.path, it, onProgress) }
            // Start retention when the download finishes, including for slow downloads.
            withContext(Dispatchers.IO) { target.setLastModified(System.currentTimeMillis()) }
        } catch (t: Throwable) {
            runCatching { target.parentFile?.deleteRecursively() }
            throw t
        }
        return FileProvider.getUriForFile(context, "${context.packageName}.files", target)
    }

    companion object {
        /** Empties the cache of opened files; called when the user signs out of a server. */
        fun clearCache(context: Context) {
            runCatching { File(context.cacheDir, "open").deleteRecursively() }
        }

        /** Removes copies older than 24 hours. Called when Hearth starts, so they go even if nothing else is opened. */
        fun pruneCache(context: Context) {
            runCatching { pruneSharedFiles(File(context.cacheDir, "open")) }
        }
    }
}

/**
 * Uploads a file whose reported [size] may be wrong, as some apps' are for files kept online or still being
 * written. The server needs the exact size to split the chunks, but reading a file through just to measure it
 * takes a while, so that's only done when the size is unknown or 0, or once the upload has found it wrong.
 * It then tries once more with the measured size; a file that has changed again by then fails.
 *
 * [open] gives the file from its start each time it's called, up to three times. It may block.
 */
internal suspend fun CasaClient.uploadMeasured(
    dir: String,
    name: String,
    size: Long,
    onProgress: (Long, Long) -> Unit = { _, _ -> },
    open: () -> InputStream,
) {
    suspend fun send(exact: Long) = withContext(Dispatchers.IO) { open() }.use { upload(dir, name, exact, it, onProgress) }
    if (size > 0) {
        try {
            return send(size)
        } catch (_: CasaException.WrongSize) {
            // Back to the start, with the total unknown until it's been measured.
            onProgress(0, -1)
        }
    }
    val measured = withContext(Dispatchers.IO) {
        open().use { input ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                ensureActive() // reading blocks, so a cancelled upload has to be noticed here
                val n = input.read(buf)
                if (n < 0) break
                total += n
            }
            total
        }
    }
    send(measured)
}

private const val SHARED_FILE_RETENTION_MILLIS = 24 * 60 * 60 * 1000L

/** Deletes copies in [directory] older than 24 hours, keeping recent ones (including shared logs). */
internal fun pruneSharedFiles(directory: File, now: Long = System.currentTimeMillis()) {
    val cutoff = now - SHARED_FILE_RETENTION_MILLIS
    fun prune(file: File) {
        val expired = file.lastModified() < cutoff
        file.listFiles()?.forEach(::prune)
        // delete() only removes empty directories, so an old folder can't remove a recent copy inside it.
        if (file != directory && expired) file.delete()
    }
    prune(directory)
}

/** Keeps recent copies (including shared logs) and isolates downloads with the same name. */
internal fun createSharedFile(directory: File, name: String, now: Long = System.currentTimeMillis()): File {
    directory.mkdirs()
    pruneSharedFiles(directory, now)
    val copyDir = Files.createTempDirectory(directory.toPath(), "share-").toFile()
    return File(copyDir, name.replace('/', '_'))
}

fun mimeTypeOf(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

/** What Hearth can show for a file itself, without another app. */
enum class PreviewKind { Image, Text, Video, Audio }

fun previewKind(name: String): PreviewKind? = when (name.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif" -> PreviewKind.Image
    "mp4", "m4v", "mkv", "webm", "mov", "3gp" -> PreviewKind.Video
    "mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus" -> PreviewKind.Audio
    "txt", "md", "log", "json", "yaml", "yml", "xml", "csv", "tsv", "conf", "cfg", "ini", "toml", "env",
    "properties", "sh", "py", "js", "ts", "kt", "java", "c", "h", "cpp", "go", "rs", "html", "css", "sql", "srt", "nfo",
    -> PreviewKind.Text
    else -> if (name.equals("Dockerfile", ignoreCase = true) || name.startsWith(".") && '.' !in name.drop(1)) PreviewKind.Text else null
}

/** The biggest photo downloaded whole to make a thumbnail, when it has no preview inside that will do. */
const val THUMBNAIL_MAX_BYTES = 20L * 1024 * 1024

/** Whether Files' thumbnail view and the gallery try to show [entry] as a small picture of itself rather than an icon. */
fun hasThumbnail(entry: FileEntry): Boolean = previewKind(entry.name) == PreviewKind.Image && thumbnailPossible(entry)

/** "photo.jpg" → "photo (1).jpg", the first name not in [taken]. */
fun uniqueName(name: String, taken: Set<String>): String {
    if (name !in taken) return name
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    val base = name.substring(0, dot)
    val ext = name.substring(dot)
    var i = 1
    while ("$base ($i)$ext" in taken) i++
    return "$base ($i)$ext"
}
