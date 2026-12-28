package dev.hearth.casaos.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** What another app shared with Hearth: files by their content links, or text with no file behind it. */
data class ShareInput(val uris: List<Uri>, val text: String? = null, val subject: String? = null) {
    val isEmpty: Boolean get() = uris.isEmpty() && text.isNullOrBlank()

    companion object {
        /**
         * What [intent] (ACTION_SEND or ACTION_SEND_MULTIPLE) shares. Only `content:` links are taken, and none of
         * Hearth's own: a `file:` link or one of Hearth's own providers would have Hearth read its private files.
         */
        fun of(intent: Intent, ownPackage: String): ShareInput {
            val uris = buildList {
                when (intent.action) {
                    Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(::add)
                    Intent.ACTION_SEND_MULTIPLE ->
                        IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(::addAll)
                }
                // Android copies the links into the clip data, which is what the read grant covers; some apps only fill that.
                val clip = intent.clipData
                if (isEmpty() && clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(::add)
            }.filter { acceptsSharedLink(it.scheme, it.authority, ownPackage) }.distinct()
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
            // Text that comes with files is usually a caption for them, so it's only uploaded on its own.
            return ShareInput(uris, text.takeIf { uris.isEmpty() }, intent.getStringExtra(Intent.EXTRA_SUBJECT))
        }
    }
}

/** Whether a shared link may be read: a `content:` link from another app. */
internal fun acceptsSharedLink(scheme: String?, authority: String?, ownPackage: String): Boolean {
    if (!scheme.equals("content", ignoreCase = true) || authority.isNullOrBlank()) return false
    // "10@media" is another user profile's provider.
    return authority.substringAfter('@').split(';').none { it == ownPackage || it.startsWith("$ownPackage.") }
}

/** One shared item as the share screen lists it. [size] is -1 when the other app doesn't say. */
data class SharedFile(val name: String, val size: Long, val uri: Uri? = null, val text: String? = null)

/**
 * A shared item opened and ready to upload. [size] is what the phone says, which can be wrong for a file its app
 * is still writing.
 */
class OutgoingFile(val name: String, val size: Long, private val input: FileInputStream) : Closeable {
    /**
     * The contents from the first byte, however much was read before. Goes back in the file that's already open,
     * since its link may not be readable any more, so closing what this returns leaves the file open.
     */
    fun fromStart(): InputStream {
        input.channel.position(0)
        return object : FilterInputStream(input) {
            override fun close() = Unit
        }
    }

    override fun close() {
        runCatching { input.close() }
    }
}

/**
 * Reads what other apps share with Hearth. The read permission for a shared link lasts only while the share
 * screen is open, so [open] is called before it closes: an open file stays readable after that, for the upload.
 */
class SharedFiles(private val context: Context) {
    private val scratch get() = File(context.cacheDir, SCRATCH_DIR)

    /** Names and sizes of what [input] shares, for the share screen. */
    suspend fun describe(input: ShareInput, now: LocalDateTime = LocalDateTime.now()): List<SharedFile> = withContext(Dispatchers.IO) {
        val text = input.text
        if (text != null) return@withContext listOf(SharedFile(sharedTextName(input.subject, now), text.toByteArray().size.toLong(), text = text))
        input.uris.map { uri -> describePhoneFile(context, uri) ?: fallback(uri) }
    }

    /** For a provider that won't answer a query: the end of the link, with an extension for its type. */
    private fun fallback(uri: Uri): SharedFile {
        val base = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "file"
        return SharedFile(withExtension(base.replace('/', '_'), runCatching { context.contentResolver.getType(uri) }.getOrNull()), -1, uri)
    }

    /**
     * Opens [file] for its upload. A file the other app can hand over as it is (most can) is read straight from
     * there. One that only comes as a stream of unknown length, and shared text, are first copied to Hearth's
     * cache, since the upload needs the exact size. The copy is deleted at once: it stays readable while open.
     */
    suspend fun open(file: SharedFile): OutgoingFile = withContext(Dispatchers.IO) {
        val text = file.text
        if (text != null) return@withContext fromCopy(file.name, text.byteInputStream())
        val uri = file.uri ?: throw CasaException.Network("Couldn't read ${file.name}")
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null && pfd.statSize >= 0) {
            return@withContext OutgoingFile(file.name, pfd.statSize, ParcelFileDescriptor.AutoCloseInputStream(pfd))
        }
        val stream = pfd?.let { ParcelFileDescriptor.AutoCloseInputStream(it) }
            ?: runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: throw CasaException.Network("Couldn't read ${file.name}")
        fromCopy(file.name, stream)
    }

    private fun fromCopy(name: String, source: InputStream): OutgoingFile {
        val dir = scratch.apply { mkdirs() }
        val copy = File.createTempFile("share-", ".tmp", dir)
        try {
            source.use { input -> copy.outputStream().use { input.copyTo(it) } }
            val input = FileInputStream(copy)
            return OutgoingFile(name, copy.length(), input)
        } finally {
            copy.delete()
        }
    }

    companion object {
        private const val SCRATCH_DIR = "share"

        /**
         * Copies left behind if Android ended Hearth while it was making one. Called when Hearth starts, which a
         * share can do, so a copy made in the last hour is left alone: it may be that share's.
         */
        fun clearScratch(context: Context, now: Long = System.currentTimeMillis()) {
            runCatching {
                File(context.cacheDir, SCRATCH_DIR).listFiles()?.forEach { if (it.lastModified() < now - 60 * 60 * 1000L) it.delete() }
            }
        }
    }
}

/** Name and size of a file on the phone, or null if its provider won't say. */
fun describePhoneFile(context: Context, uri: Uri): SharedFile? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
        if (!c.moveToFirst()) return@use null
        val name = c.getString(0)?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "file"
        val size = if (c.isNull(1)) -1L else c.getLong(1)
        SharedFile(name.replace('/', '_'), size, uri)
    }
}.getOrNull()

/** [name] with the extension for [mime] added, if it has none. */
private fun withExtension(name: String, mime: String?): String {
    if ('.' in name.drop(1)) return name
    val ext = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) } ?: return name
    return "$name.$ext"
}

/** The file name for shared text: its subject if it has one, else when it was shared. */
internal fun sharedTextName(subject: String?, now: LocalDateTime): String {
    val cleaned = subject.orEmpty()
        .replace(Regex("[\\p{Cntrl}/\\\\:*?\"<>|]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trimStart('.')
        .take(60)
        .trim()
    val base = cleaned.ifEmpty { "Shared text " + now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm")) }
    return "$base.txt"
}

/**
 * The names [names] get in a folder that already holds [taken]: a name in use becomes "photo (1).jpg", as
 * Keep both does in Files, and two shared files with the same name don't overwrite each other.
 */
internal fun uploadNames(names: List<String>, taken: Set<String>): List<String> {
    val used = taken.toMutableSet()
    return names.map { uniqueName(it, used).also { name -> used += name } }
}

/** "3 photos · 12.4 MB", or the name of a single file and its size, for the share screen. */
internal fun shareSummary(files: List<SharedFile>, formatSize: (Long) -> String): String {
    val size = files.takeIf { list -> list.all { it.size >= 0 } }?.sumOf { it.size }?.let(formatSize)
    val what = when {
        files.size == 1 -> files[0].name
        files.all { previewKind(it.name) == PreviewKind.Image } -> "${files.size} photos"
        files.all { previewKind(it.name) == PreviewKind.Video } -> "${files.size} videos"
        else -> "${files.size} files"
    }
    return if (size != null) "$what · $size" else what
}
