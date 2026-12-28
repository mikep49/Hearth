package dev.hearth.casaos.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlinx.serialization.json.JsonArray
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Talks to a CasaOS gateway. Auth is the raw JWT in the `Authorization` header (CasaOS does not use a
 * `Bearer` prefix). On a 401 the access token is refreshed once and the request retried.
 */
class CasaClient(
    private val session: Credentials,
    baseClient: OkHttpClient = OkHttpClient(),
    /** Told an app's id just before Hearth stops, restarts or recreates it, so alerts don't report that stop. */
    private val onAppStopping: (String) -> Unit = {},
) {

    private companion object {
        /**
         * Shared by every client: the app and a widget can hold clients for the same server, and two refreshes
         * of one login at once could leave each with a token the other just replaced.
         */
        val REFRESH_LOCK = Any()

        /** How many items to ask for per page of a folder listing. */
        const val FOLDER_PAGE = 2000
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonType = "application/json".toMediaType()
    private val yamlType = "application/yaml".toMediaType()

    /** No auth, no authenticator: used for login and for the refresh call itself. */
    private val plain: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()


    /** Shared with Coil so app icons and thumbnails go through the same auth handling. */
    val http: OkHttpClient = plain.newBuilder()
        .addInterceptor { chain ->
            val req = chain.request()
            val token = session.accessToken
            // Never attach the token to third-party hosts (e.g. icon CDNs).
            chain.proceed(if (token != null && isOurServer(req.url)) req.newBuilder().header("Authorization", token).build() else req)
        }
        .authenticator { _, response -> reauthenticate(response) }
        .build()

    // region auth

    /**
     * Signs in, or returns the challenge to finish with [verifyTwoFactor] when the account has two-factor sign-in
     * on (ReCasaOS). That answer comes in an HTTP 200 whose envelope says [TWO_FA_REQUIRED] instead of success.
     */
    suspend fun login(rawServer: String, username: String, password: String): TwoFactorChallenge? {
        val base = normalizeBaseUrl(rawServer) ?: throw CasaException.Network("That doesn't look like a valid address")
        val body = buildJsonObject { put("username", username); put("password", password) }
        val req = Request.Builder()
            .url(base.toHttpUrl().newBuilder().addPathSegments("v1/users/login").build())
            .post(body.toString().toRequestBody(jsonType))
            .build()
        val text = executeText(plain, req)
        if (envelopeCode(text) == TWO_FA_REQUIRED) {
            val data = (json.parseToJsonElement(text) as JsonObject)["data"]
            return TwoFactorChallenge(base, username, decode<PreAuthDto>(data).preAuthToken)
        }
        val login = decode<LoginData>(unwrap(text))
        session.signIn(base, login.user.username.ifBlank { username }, login.token)
        return null
    }

    /**
     * Finishes a two-factor sign-in with the six digits from the authenticator app, or with one of the account's
     * recovery codes (ten letters and digits). A wrong code throws [CasaException.Server] and the same [challenge]
     * can be tried again; once it has run out (after five minutes), [CasaException.SignInExpired].
     */
    suspend fun verifyTwoFactor(challenge: TwoFactorChallenge, code: String) {
        val entered = code.filterNot(Char::isWhitespace)
        val body = buildJsonObject {
            put("pre_auth_token", challenge.preAuthToken)
            put(if (entered.all(Char::isDigit)) "code" else "recovery_code", entered)
        }
        val req = Request.Builder()
            .url(challenge.baseUrl.toHttpUrl().newBuilder().addPathSegments("v1/users/2fa/verify").build())
            .post(body.toString().toRequestBody(jsonType))
            .build()
        val (status, text) = withContext(Dispatchers.IO) { plain.newCall(req).await().use { r -> r.code to readBody(r) } }
        // Every other refusal of a well-formed request means the challenge is no good any more: it ran out, or
        // two-factor sign-in was turned off in the meantime. Either way, the password has to be entered again.
        if (status == 400) {
            if (envelopeCode(text) != TWO_FA_CODE_INVALID) throw CasaException.SignInExpired()
            throw CasaException.Server(status, "That code didn't work. Check it and try again.")
        }
        checkStatus(status, text)
        val login = decode<LoginData>(unwrap(text))
        session.signIn(challenge.baseUrl, login.user.username.ifBlank { challenge.username }, login.token)
    }

    private fun isOurServer(url: HttpUrl): Boolean =
        session.baseUrl?.toHttpUrl()?.let { it.host == url.host && it.port == url.port } == true

    private fun reauthenticate(response: Response): Request? {
        // A 401 from some other host must not trigger a refresh, and must never receive our token on retry.
        if (!isOurServer(response.request.url)) return null
        val path = response.request.url.encodedPath
        if (path.endsWith("/users/login") || path.endsWith("/users/refresh")) return null
        if (response.priorResponse != null) return null // already retried once
        synchronized(REFRESH_LOCK) {
            val sent = response.request.header("Authorization")
            val current = session.accessToken
            // Another request already refreshed while we waited on the lock: just retry with the new token.
            if (current != null && current != sent) return response.request.newBuilder().header("Authorization", current).build()

            val refresh = session.refreshToken ?: return signOutAndGiveUp()
            val base = session.baseUrl ?: return null
            val req = Request.Builder()
                .url(base.toHttpUrl().newBuilder().addPathSegments("v1/users/refresh").build())
                .post(buildJsonObject { put("refresh_token", refresh) }.toString().toRequestBody(jsonType))
                .build()
            return try {
                plain.newCall(req).execute().use { r ->
                    if (r.code == 401 || r.code == 403) return signOutAndGiveUp()
                    if (!r.isSuccessful) return null
                    val token = decode<TokenDto>(unwrap(r.body.string()))
                    session.updateTokens(token)
                    response.request.newBuilder().header("Authorization", token.accessToken).build()
                }
            } catch (_: IOException) {
                null // offline: surface the original 401 rather than signing the user out
            } catch (_: CasaException) {
                null
            }
        }
    }

    private fun signOutAndGiveUp(): Request? {
        session.signOut()
        return null
    }

    // endregion

    // region endpoints

    suspend fun utilization(): SystemStats {
        val data = get("v1", "sys", "utilization")
        val now = System.currentTimeMillis()
        return parsing { parseUtilization(data, now) }
    }

    /**
     * Every drive with its health and volumes. Slow-ish: CasaOS runs smartctl on each drive to answer.
     * USB drives come from a second call; if that one fails, the internal drives still show.
     */
    suspend fun drives(): List<Drive> {
        val disks = get("v1", "disks")
        val usb = try {
            get("v1", "disks", "usb")
        } catch (e: CasaException.Server) {
            null
        } catch (e: CasaException.Parse) {
            null
        }
        return parsing { parseDrives(disks, usb) }
    }

    suspend fun apps(): List<InstalledApp> {
        val data = get("v2", "app_management", "compose")
        return parsing { parseApps(data) }
    }

    suspend fun setAppStatus(id: String, action: AppAction) {
        if (action != AppAction.Start) appStopping(id)
        val req = request("v2", "app_management", "compose", id, "status")
            .put(JsonPrimitive(action.wire).toString().toRequestBody(jsonType))
            .build()
        execute(http, req)
    }

    suspend fun appLogs(id: String, lines: Int = 400): String {
        val url = urlOf("v2", "app_management", "compose", id, "logs") { addQueryParameter("lines", lines.toString()) }
        return (get(url) as? JsonPrimitive)?.content.orEmpty()
    }

    /**
     * The app's compose file, as the CasaOS dashboard's settings dialog loads it. CasaOS matches the
     * `Accept` header exactly, so it must be just `application/yaml`; anything else returns debug JSON.
     */
    suspend fun appComposeYaml(id: String): String =
        executeText(http, request("v2", "app_management", "compose", id).header("Accept", "application/yaml").build())

    /**
     * Saves a new compose file for the app, like the dashboard's settings "Save". CasaOS checks it (and that
     * its ports are free) before replying, then recreates the containers in the background.
     */
    suspend fun applyAppSettings(id: String, composeYaml: String) {
        val url = urlOf("v2", "app_management", "compose", id) { addQueryParameter("check_port_conflict", "true") }
        appStopping(id)
        execute(http, Request.Builder().url(url).put(composeYaml.toRequestBody(yamlType)).build())
    }

    /**
     * The version the CasaOS App Store currently ships for a store app's main container, or null for apps
     * that didn't come from the store.
     */
    suspend fun storeStableTag(storeAppId: String): String? = try {
        ((get("v2", "app_management", "apps", storeAppId, "stable") as? JsonObject)?.get("tag") as? JsonPrimitive)
            ?.content?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: CasaException.Server) {
        null
    } catch (e: CasaException.Parse) {
        null
    }

    /**
     * Updates the app to the version the App Store now ships, like the dashboard's "Update". CasaOS downloads
     * the new image and recreates the containers in the background after replying.
     */
    suspend fun updateApp(id: String) {
        appStopping(id)
        execute(http, request("v2", "app_management", "compose", id).patch(ByteArray(0).toRequestBody(null)).build())
    }

    /**
     * Everything in a folder. CasaOS hands a listing out in pages and says how many items the folder holds,
     * so this asks for the next page until that many have come.
     */
    suspend fun folder(path: String): FolderListing {
        val entries = LinkedHashMap<String, FileEntry>()
        var received = 0
        var index = 1
        while (true) {
            val url = urlOf("v1", "folder") {
                addQueryParameter("path", path)
                addQueryParameter("index", index.toString())
                addQueryParameter("size", FOLDER_PAGE.toString())
            }
            val data = get(url)
            val page = parsing { parseFolderPage(path, data) }
            received += page.received
            val before = entries.size
            // By path, so an item that moves to the next page as files come and go isn't listed twice.
            page.entries.forEach { entries.putIfAbsent(it.path, it) }
            val total = page.total ?: break
            // An empty page, or one with nothing new, means the server isn't paging the way it says it is.
            if (received >= total || page.received == 0 || entries.size == before) break
            index++
        }
        return parsing { FolderListing(path, sortFolder(entries.values)) }
    }

    /** Creates a folder (and any missing parents), like the dashboard's "New folder". */
    suspend fun createFolder(path: String) {
        val body = buildJsonObject { put("path", path) }.toString().toRequestBody(jsonType)
        execute(http, request("v1", "folder").post(body).build())
    }

    /** Renames or moves one file or folder within the same disk. */
    suspend fun rename(oldPath: String, newPath: String) {
        val body = buildJsonObject { put("old_path", oldPath); put("new_path", newPath) }.toString().toRequestBody(jsonType)
        execute(http, request("v1", "file", "name").put(body).build())
    }

    /** Deletes files and folders (folders with everything in them), for good. */
    suspend fun delete(paths: List<String>) {
        val body = JsonArray(paths.map(::JsonPrimitive)).toString().toRequestBody(jsonType)
        execute(http, request("v1", "batch").delete(body).build())
    }

    /** The server whose answer [hasTrash] remembers, and that answer. */
    @Volatile private var trashKnown: Pair<String, Boolean>? = null

    /**
     * Whether the server keeps what's deleted in a trash for a while, as ReCasaOS does. Asked once per server.
     * False when it can't be asked right now, without remembering that, so the next delete asks again. So only
     * for a delete the user is asked about when this is false; any other needs [checkTrash].
     */
    suspend fun hasTrash(): Boolean {
        val base = session.baseUrl ?: return false
        trashKnown?.let { (server, has) -> if (server == base) return has }
        return try {
            checkTrash()
        } catch (e: CasaException) {
            false
        }
    }

    /**
     * Like [hasTrash], but fails when the server can't be asked, and asks every time: an answer from before the
     * server changed between CasaOS and ReCasaOS would turn a move to the trash into a delete for good.
     */
    suspend fun checkTrash(): Boolean {
        val base = session.baseUrl ?: throw CasaException.Unauthorized()
        return isReCasaOS().also { trashKnown = base to it }
    }

    /**
     * Moves files and folders to the trash of their disk, where they can be put back from with [restoreFromTrash].
     * Only for a server that [hasTrash]: CasaOS doesn't know the flag and would delete them for good. Returns those
     * that can't go there, which stay where they are: on a read-only or network disk, or every one of them for an
     * account that isn't the server's owner, whose deletes are for good.
     */
    suspend fun moveToTrash(paths: List<String>): List<TrashRefusal> {
        val body = JsonArray(paths.map(::JsonPrimitive)).toString().toRequestBody(jsonType)
        val url = urlOf("v1", "batch") { addQueryParameter("to_trash", "true") }
        val text = withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url(url).delete(body).build()).await().use { r ->
                val text = readBody(r)
                if (r.code == 409 && envelopeCode(text) == TRASH_UNAVAILABLE) {
                    return@withContext text
                }
                checkStatus(r.code, text)
                unwrap(text)
                null
            }
        } ?: return emptyList()
        val data = (json.parseToJsonElement(text) as? JsonObject)?.get("data")
        return parsing { decode<List<TrashRefusal>>(data) }
    }

    /** What's in the trash of every disk, the newest first. */
    suspend fun trash(): List<TrashItem> = decode<TrashListing>(get("v1", "file", "trash")).items

    /** Puts [items] back where they were deleted from. Returns where they are now: renamed if their name was taken. */
    suspend fun restoreFromTrash(items: List<TrashItem>): List<String> {
        val refs = items.map { buildJsonObject { put("trash", it.trash); put("name", it.name) } }
        val body = JsonArray(refs).toString().toRequestBody(jsonType)
        val data = execute(http, request("v1", "file", "trash", "restore").post(body).build())
        return (data as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
    }

    /**
     * Copies or moves [paths] into the folder [to]. CasaOS replies at once and does the work in the background;
     * an item that already exists at the destination is skipped unless [overwrite].
     */
    suspend fun transfer(paths: List<String>, to: String, move: Boolean, overwrite: Boolean = false) {
        val body = buildJsonObject {
            put("type", if (move) "move" else "copy")
            put("to", to)
            put("style", if (overwrite) "overwrite" else "skip")
            put("item", JsonArray(paths.map { p -> buildJsonObject { put("from", p) } }))
        }
        execute(http, request("v1", "batch", "task").post(body.toString().toRequestBody(jsonType)).build())
    }

    /**
     * Reports on the server's copies and moves, as the dashboard follows them: each list is every operation
     * queued or running, sent every 3 seconds while there are any. [opened] is called once the server is
     * listening, so an operation asked for after that is sure to be reported. Ends with [CasaException.Network]
     * when the connection can't be made or drops.
     */
    fun fileOperations(opened: () -> Unit = {}): Flow<List<ServerOperation>> = callbackFlow {
        val url = urlOf("v2", "message_bus", "event", "casaos") { addQueryParameter("names", FILE_OPERATE_EVENT) }
        val socket = events.newWebSocket(
            Request.Builder().url(url).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = opened()

                override fun onMessage(webSocket: WebSocket, text: String) {
                    parseFileOperations(text)?.let { trySend(it) }
                }

                // The server is closing: answer, or OkHttp holds the socket open and onClosed never comes.
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    close(CasaException.Network("The server stopped reporting progress"))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    close(CasaException.Network("The server stopped reporting progress"))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val why = when {
                        response?.code == 401 -> "Session expired. Please sign in again."
                        response != null -> "The server can't report progress (${response.code})"
                        t is IOException -> friendly(t)
                        else -> t.message ?: "Network error"
                    }
                    close(CasaException.Network(why, t))
                }
            },
        )
        awaitClose { socket.cancel() }
    }

    /**
     * For the event socket, which can be quiet for a long time between reports. The server pings now and then
     * but never answers a ping, so the phone sends none.
     */
    private val events: OkHttpClient by lazy { http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build() }

    /**
     * Replaces the contents of an existing text file, as the dashboard's editor saves. The content goes as a JSON
     * string, so only text survives the trip. CasaOS writes over the file in place, keeping its permissions;
     * ReCasaOS writes a new file and swaps it in.
     */
    suspend fun writeText(path: String, content: String) {
        val body = buildJsonObject { put("path", path); put("content", content) }.toString().toRequestBody(jsonType)
        execute(http, request("v1", "file").put(body).build())
    }

    /** The size of everything in a folder, in bytes. The server adds it up as it's asked, which takes a while for a big folder. */
    suspend fun folderSize(path: String): Long {
        val data = get(urlOf("v1", "folder", "size") { addQueryParameter("path", path) })
        return (data as? JsonPrimitive)?.content?.toLongOrNull() ?: throw CasaException.Parse("Unexpected response from server")
    }

    /** How many items are directly in a folder, hidden ones included. */
    suspend fun folderCount(path: String): Int {
        val data = get(urlOf("v1", "folder", "count") { addQueryParameter("path", path) })
        return (data as? JsonPrimitive)?.content?.toIntOrNull() ?: throw CasaException.Parse("Unexpected response from server")
    }

    /**
     * Uploads a file into the folder [dir], the way the dashboard's uploader does: in chunks, so a large video
     * doesn't need one huge request, and the server joins them once the last one arrives. An existing file with
     * the same name is replaced. [size] must be the exact length of [input]: if it isn't, this throws
     * [CasaException.WrongSize] before the last chunk goes, so the server never joins a file with its end
     * missing, nor puts one in place of a good file. [uploadMeasured] is for a size that may be wrong.
     *
     * Up to [UPLOAD_PARALLEL] chunks are on their way at once, so a slow round trip (Tailscale, mobile data)
     * doesn't leave the connection idle between chunks. The last chunk goes alone, after all the others have
     * been answered: CasaOS joins the file when it counts every chunk in its temporary folder, and a chunk's
     * file is there before its bytes are all written, so a last chunk racing an earlier one could join a
     * file with a piece missing.
     */
    suspend fun upload(
        dir: String,
        name: String,
        size: Long,
        input: InputStream,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ) {
        // An empty file is still one chunk. Kept as a Long, since a wrong size can be any number at all.
        val totalChunks = (size / UPLOAD_CHUNK + if (size % UPLOAD_CHUNK > 0) 1 else 0).coerceAtLeast(1)
        val identifier = "$size-" + name.replace(Regex("[^0-9A-Za-z_-]"), "")
        val octets = "application/octet-stream".toMediaType()

        suspend fun send(chunk: Long, buf: ByteArray, len: Int) {
            val form = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
                .addFormDataPart("chunkNumber", chunk.toString())
                .addFormDataPart("chunkSize", UPLOAD_CHUNK.toString())
                .addFormDataPart("currentChunkSize", len.toString())
                .addFormDataPart("totalSize", size.toString())
                .addFormDataPart("identifier", identifier)
                .addFormDataPart("filename", name)
                .addFormDataPart("relativePath", name)
                .addFormDataPart("totalChunks", totalChunks.toString())
                .addFormDataPart("path", dir)
                .addFormDataPart("file", name, buf.toRequestBody(octets, 0, len))
                .build()
            execute(uploads, request("v1", "file", "upload").post(form).build())
        }

        // Each buffer goes back in the pool once the server has answered for its chunk, so at most
        // UPLOAD_PARALLEL chunks are held in memory however big the file is.
        val pool = Channel<ByteArray>(UPLOAD_PARALLEL)
        var made = 0
        val progress = Mutex()
        var sent = 0L
        coroutineScope {
            val sending = ArrayList<Job>()
            for (chunk in 1..totalChunks) {
                val buf = pool.tryReceive().getOrNull()
                    ?: if (made < UPLOAD_PARALLEL) ByteArray(UPLOAD_CHUNK).also { made++ } else pool.receive()
                val len = readChunk(input, buf)
                val expected = minOf(UPLOAD_CHUNK.toLong(), size - (chunk - 1) * UPLOAD_CHUNK)
                if (len.toLong() != expected) throw CasaException.WrongSize()
                if (chunk == totalChunks) {
                    // A chunk that isn't full already ran into the end of the stream. After a full one, look.
                    if (len == buf.size && !atEnd(input)) throw CasaException.WrongSize()
                    sending.joinAll()
                    send(chunk, buf, len)
                    sent += len
                    onProgress(sent, size)
                } else {
                    sending.removeAll { it.isCompleted }
                    sending += launch {
                        try {
                            send(chunk, buf, len)
                        } finally {
                            pool.trySend(buf)
                        }
                        progress.withLock {
                            sent += len
                            onProgress(sent, size)
                        }
                    }
                }
            }
        }
    }

    /** Fills [buf] from [input] as far as it goes, since a stream may return fewer bytes than asked. Returns how many. */
    private suspend fun readChunk(input: InputStream, buf: ByteArray): Int = withContext(Dispatchers.IO) {
        var len = 0
        while (len < buf.size) {
            val n = input.read(buf, len, buf.size - len)
            if (n < 0) break
            len += n
        }
        len
    }

    private suspend fun atEnd(input: InputStream): Boolean = withContext(Dispatchers.IO) { input.read() < 0 }

    /** Uploads wait for the server to write each chunk to disk, which can be slow on a busy USB drive. */
    private val uploads: OkHttpClient by lazy { http.newBuilder().writeTimeout(2, TimeUnit.MINUTES).readTimeout(2, TimeUnit.MINUTES).build() }

    /** Every app in the CasaOS App Store (and any third-party stores added on the server). */
    suspend fun storeApps(): List<StoreApp> {
        val data = get("v2", "app_management", "apps")
        return parsing { parseStoreApps(data) }
    }

    /**
     * Installs a store app, like its "Install" button in the dashboard: fetches the app's compose file from the
     * store and hands it back to CasaOS, which checks the ports and then downloads and starts it in the background.
     */
    suspend fun installStoreApp(storeAppId: String) {
        val yaml = executeText(http, request("v2", "app_management", "apps", storeAppId, "compose").header("Accept", "application/yaml").build())
        val url = urlOf("v2", "app_management", "compose") { addQueryParameter("check_port_conflict", "true") }
        execute(http, Request.Builder().url(url).post(yaml.toRequestBody(yamlType)).build())
    }

    /** Removes an app and its containers. With [deleteData], its config folder under /DATA/AppData goes too. */
    suspend fun uninstallApp(id: String, deleteData: Boolean) {
        val url = urlOf("v2", "app_management", "compose", id) { addQueryParameter("delete_config_folder", deleteData.toString()) }
        execute(http, Request.Builder().url(url).delete().build())
    }

    suspend fun version(): String? =
        (get("v1", "sys", "version", "current") as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * What the server runs, for Settings: "CasaOS 0.4.15" or "ReCasaOS v0.4.95". ReCasaOS's version is its
     * release, as its dashboard shows it; `/v1/sys/version/current` there is only the core service's own.
     */
    suspend fun versionLabel(): String? {
        if (!isReCasaOS()) return version()?.let { "CasaOS $it" }
        val release = try {
            ((get("v1", "sys", "version") as? JsonObject)?.get("current_version") as? JsonPrimitive)?.content?.trim()
        } catch (e: CasaException.Server) {
            null
        }
        return "ReCasaOS" + (release?.takeIf { it.isNotEmpty() } ?: version())?.let { " $it" }.orEmpty()
    }

    /**
     * ReCasaOS's sign-in status also says where the first account is made (`first_admin`); CasaOS's doesn't. An
     * answer that isn't a sign-in status, such as a proxy's own page, says nothing either way, so it's an error.
     */
    private suspend fun isReCasaOS(): Boolean {
        val status = get("v1", "users", "status") as? JsonObject
        return when {
            status == null -> throw CasaException.Parse("Unexpected response from server")
            "first_admin" in status -> true
            "initialized" in status -> false
            else -> throw CasaException.Parse("Unexpected response from server")
        }
    }

    suspend fun power(action: PowerAction) {
        execute(http, request("v1", "sys", "state", action.wire).put(ByteArray(0).toRequestBody(null)).build())
    }

    /** Streams a file into [sink]. Returns the number of bytes written. */
    suspend fun download(path: String, sink: OutputStream, onProgress: (Long, Long) -> Unit = { _, _ -> }): Long {
        val url = urlOf("v1", "file") { addQueryParameter("path", path) }
        val call = http.newCall(Request.Builder().url(url).build())
        return withContext(Dispatchers.IO) {
            call.await().use { r ->
                checkStatus(r.code, null)
                val total = r.body.contentLength()
                var written = 0L
                r.body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive() // reading blocks, so a cancelled download has to be noticed here
                        val n = reading { input.read(buf) }
                        if (n < 0) break
                        sink.write(buf, 0, n)
                        written += n
                        onProgress(written, total)
                    }
                }
                written
            }
        }
    }

    /** Address of a file's contents, for image loaders and players. Fetch through [http] so it's signed in. */
    fun fileUrl(path: String): String = urlOf("v1", "file") { addQueryParameter("path", path) }.toString()

    /**
     * Headers a player that can't use [http] needs to stream [fileUrl]. Makes a cheap signed-in call first, so
     * an expired token is refreshed before it's handed over. (The version call answers without signing in, so it
     * would never notice an expired token.)
     */
    suspend fun authHeadersForStreaming(): Map<String, String> {
        get("v1", "users", "current")
        return session.accessToken?.let { mapOf("Authorization" to it) }.orEmpty()
    }

    /**
     * Up to [maxBytes] from the start of a file, for previews. Asks for just that range; if the server sends the
     * whole file instead, reading stops at [maxBytes]. Stops when the caller is cancelled, so a preview that's
     * closed stops downloading.
     */
    suspend fun readStart(path: String, maxBytes: Int): ByteArray {
        val req = Request.Builder().url(fileUrl(path)).apply { if (maxBytes > 0) header("Range", "bytes=0-${maxBytes - 1}") }.build()
        val call = http.newCall(req)
        return withContext(Dispatchers.IO) {
            call.await().use { r ->
                if (r.code == 416) return@withContext ByteArray(0) // an empty file has no first byte to ask for
                checkStatus(r.code, null)
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                r.body.byteStream().use { input ->
                    while (out.size() < maxBytes) {
                        ensureActive() // reading blocks, so a closed preview has to be noticed here
                        val n = reading { input.read(buf, 0, minOf(buf.size, maxBytes - out.size())) }
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.toByteArray()
            }
        }
    }

    /**
     * A file's contents from byte [offset] on, for other apps reading it through Android's Files app. Asks for
     * just that range; if the server sends the whole file instead, the start is skipped. Blocks the calling
     * thread, and the caller closes the stream.
     */
    fun openFrom(path: String, offset: Long): InputStream {
        val req = Request.Builder().url(fileUrl(path)).apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
        val r = try {
            http.newCall(req).execute()
        } catch (e: IOException) {
            throw CasaException.Network(friendly(e), e)
        }
        try {
            if (r.code == 416) { // asked from the end of the file
                r.close()
                return java.io.ByteArrayInputStream(ByteArray(0))
            }
            checkStatus(r.code, null)
            val stream = r.body.byteStream()
            if (offset > 0 && r.code != 206 && skipFully(stream, offset) < offset) throw IOException("The file is shorter than expected")
            return stream
        } catch (t: Throwable) {
            r.close()
            throw if (t is IOException) CasaException.Network(friendly(t), t) else t
        }
    }

    // endregion

    // region plumbing

    /** Off the main thread: the listener saves to disk. */
    private suspend fun appStopping(id: String) = withContext(Dispatchers.IO) { onAppStopping(id) }

    private fun baseUrl(): HttpUrl = session.baseUrl?.toHttpUrl() ?: throw CasaException.Unauthorized()

    private fun urlOf(vararg segments: String, extra: HttpUrl.Builder.() -> Unit = {}): HttpUrl {
        val b = baseUrl().newBuilder()
        segments.forEach { b.addPathSegment(it) } // encodes app ids that contain odd characters
        b.extra()
        return b.build()
    }

    private fun request(vararg segments: String): Request.Builder = Request.Builder().url(urlOf(*segments))

    private suspend fun get(vararg segments: String): JsonElement? = get(urlOf(*segments))

    private suspend fun get(url: HttpUrl): JsonElement? = execute(http, Request.Builder().url(url).build())

    /**
     * Callers resume on the main thread, and a folder can hold thousands of entries:
     * mapping and sorting them there stalls scrolling and screen transitions.
     */
    private suspend fun <T> parsing(block: () -> T): T = withContext(Dispatchers.Default) { block() }

    /** Runs the call and returns the envelope's `data`. */
    private suspend fun execute(client: OkHttpClient, req: Request): JsonElement? = withContext(Dispatchers.IO) {
        client.newCall(req).await().use { r ->
            val text = readBody(r)
            checkStatus(r.code, text)
            unwrap(text)
        }
    }

    /** Runs the call and returns the body as it came, for YAML and for answers that need a look before [unwrap]. */
    private suspend fun executeText(client: OkHttpClient, req: Request): String = withContext(Dispatchers.IO) {
        client.newCall(req).await().use { r ->
            val text = readBody(r)
            checkStatus(r.code, text)
            text
        }
    }

    /**
     * The connection can still drop after the headers arrive. Callers only expect a [CasaException], so
     * anything else from reading the body would end the app instead of showing a message.
     */
    private inline fun <T> reading(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw CasaException.Network(friendly(e), e)
    }

    private fun readBody(r: Response): String = reading { r.body.string() }

    private fun checkStatus(code: Int, body: String?) {
        if (code in 200..299) return
        if (code == 401) throw CasaException.Unauthorized()
        if (code == 403 && envelopeCode(body) == INSUFFICIENT_PERMISSIONS) {
            throw CasaException.Server(code, "Your account on this server can't do this. Sign in with an administrator account.")
        }
        throw CasaException.Server(code, messageFrom(body) ?: "Server returned $code")
    }

    /** The `success` code of a JSON envelope, which tells apart answers that share an HTTP status. */
    private fun envelopeCode(body: String?): Int? = runCatching {
        ((json.parseToJsonElement(body ?: return null) as? JsonObject)?.get("success") as? JsonPrimitive)?.content?.toIntOrNull()
    }.getOrNull()

    private fun messageFrom(body: String?): String? = runCatching {
        val root = json.parseToJsonElement(body ?: return null) as? JsonObject ?: return null
        // A rejected app config says which ports clash in `data`; that's more useful than the bare message.
        validationMessage(root["data"]) ?: (root["message"] as? JsonPrimitive)?.content
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Extracts `data`, raising if a v1-style envelope reports failure inside an HTTP 200. */
    internal fun unwrap(text: String): JsonElement? {
        if (text.isBlank()) return null
        val root = try {
            json.parseToJsonElement(text)
        } catch (e: Exception) {
            return JsonPrimitive(text) // plain-text endpoints, e.g. /v1/sys/version/current
        }
        if (root !is JsonObject) return root
        val success = (root["success"] as? JsonPrimitive)?.content?.toIntOrNull()
        if (success != null && success != 200) {
            throw CasaException.Server(success, (root["message"] as? JsonPrimitive)?.content ?: "Request failed")
        }
        return if ("data" in root || success != null) root["data"] else root
    }

    private inline fun <reified T> decode(el: JsonElement?): T = try {
        json.decodeFromJsonElement(kotlinx.serialization.serializer<T>(), el ?: throw CasaException.Parse("Empty response"))
    } catch (e: CasaException) {
        throw e
    } catch (e: Exception) {
        throw CasaException.Parse("Unexpected response from server", e)
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(CasaException.Network(friendly(e), e))
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response)
            }
        })
    }

    private fun friendly(e: IOException): String = when (e) {
        is java.net.SocketTimeoutException -> "The server took too long to respond"
        is java.net.UnknownHostException -> "Couldn't find that server on the network"
        is java.net.ConnectException -> "Couldn't connect. Is the server on and reachable?"
        // ReCasaOS serves HTTPS with a certificate it made itself, which Android doesn't trust.
        is javax.net.ssl.SSLHandshakeException, is javax.net.ssl.SSLPeerUnverifiedException ->
            "This phone doesn't trust the server's HTTPS certificate. Use its http:// address, or give the server a certificate from a trusted authority."
        else -> e.message ?: "Network error"
    }

    // endregion
}

/** Matches the dashboard uploader's chunk size. */
private const val UPLOAD_CHUNK = 1024 * 1024

/** Chunks in flight at once, as many as the dashboard's uploader sends. */
private const val UPLOAD_PARALLEL = 3

// Envelope codes from ReCasaOS, which CasaOS never sends.
/** The password was right, and the account wants a second code: see [CasaClient.verifyTwoFactor]. */
private const val TWO_FA_REQUIRED = 10014
private const val TWO_FA_CODE_INVALID = 10015
/** The account isn't an administrator, and this call is one only they may make. */
private const val INSUFFICIENT_PERMISSIONS = 10011
/** Some of what was to go to the trash can't: the answer's `data` lists them, and the rest went. */
private const val TRASH_UNAVAILABLE = 60007
