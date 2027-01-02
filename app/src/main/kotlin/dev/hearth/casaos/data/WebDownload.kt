package dev.hearth.casaos.data

import android.content.Context
import android.net.Uri
import android.webkit.URLUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A file that a page in the in-app browser offers to download, with the [cookies] that page has for it. */
data class WebDownload(
    val url: String,
    val userAgent: String?,
    val contentDisposition: String?,
    val mimeType: String?,
    val cookies: String?,
) {
    val name: String get() = URLUtil.guessFileName(url, contentDisposition, mimeType)

    override fun toString() = "WebDownload($url)" // never the cookies, if this is ever logged
}

/** Saves [WebDownload]s to Downloads/Hearth, for pages that the phone's browser can't reach. */
class WebDownloader(private val context: Context, private val http: OkHttpClient) {
    suspend fun save(file: WebDownload, onProgress: (Long, Long) -> Unit): Uri {
        val name = file.name
        return saveToDownloads(context, name, file.mimeType?.substringBefore(';')?.trim()?.ifEmpty { null } ?: mimeTypeOf(name)) { out ->
            val url = file.url.toHttpUrl()
            val client = http.newBuilder().cookieJar(PageCookies(url, file.cookies)).readTimeout(1, TimeUnit.MINUTES).build()
            val request = Request.Builder().url(url).apply { file.userAgent?.let { header("User-Agent", it) } }.build()
            withContext(Dispatchers.IO) {
                client.newCall(request).await().use { r ->
                    if (!r.isSuccessful) throw IOException("the server answered ${r.code}")
                    val total = r.body.contentLength()
                    var written = 0L
                    val buf = ByteArray(64 * 1024)
                    r.body.byteStream().use { input ->
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            written += n
                            onProgress(written, total)
                        }
                    }
                }
            }
        }
    }
}

/** The page's cookies for [from], sent only to the server they're for and not to one it redirects to. */
internal class PageCookies(private val from: HttpUrl, private val header: String?) : CookieJar {
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (url.host != from.host || url.port != from.port || url.scheme != from.scheme) return emptyList()
        return header.orEmpty().split(';').mapNotNull { pair ->
            val name = pair.substringBefore('=', "").trim()
            if (name.isEmpty()) null else Cookie.Builder().name(name).value(pair.substringAfter('=').trim()).domain(url.host).build()
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
}
