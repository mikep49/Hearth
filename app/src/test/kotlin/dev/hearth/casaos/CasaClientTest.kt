package dev.hearth.casaos

import dev.hearth.casaos.data.AppAction
import dev.hearth.casaos.data.CasaClient
import dev.hearth.casaos.data.CasaException
import dev.hearth.casaos.data.Credentials
import dev.hearth.casaos.data.TokenDto
import dev.hearth.casaos.data.TrashItem
import dev.hearth.casaos.data.TrashRefusal
import dev.hearth.casaos.data.ServerOperation
import dev.hearth.casaos.data.uploadMeasured
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakeCredentials(override var baseUrl: String? = null) : Credentials {
    override var accessToken: String? = null
    override var refreshToken: String? = null
    var signedOut = false
    override fun signIn(baseUrl: String, username: String, token: TokenDto) {
        this.baseUrl = baseUrl; accessToken = token.accessToken; refreshToken = token.refreshToken
    }
    override fun updateTokens(token: TokenDto) { accessToken = token.accessToken; refreshToken = token.refreshToken }
    override fun signOut() { signedOut = true; baseUrl = null; accessToken = null; refreshToken = null }
}

class CasaClientTest {
    private lateinit var server: MockWebServer
    private lateinit var creds: FakeCredentials
    private lateinit var client: CasaClient

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        creds = FakeCredentials()
        client = CasaClient(creds)
    }

    @After fun tearDown() = server.shutdown()

    private fun hostPort() = "${server.hostName}:${server.port}"
    private fun json(body: String, code: Int = 200) = MockResponse().setResponseCode(code).setBody(body)
    private val loginOk = """{"success":200,"message":"ok","data":{"token":{"access_token":"A1","refresh_token":"R1","expires_at":1},"user":{"username":"klaus"}}}"""
    private val utilOk = """{"success":200,"data":{"cpu":{"percent":10,"num":2},"mem":{"total":10,"used":5}}}"""

    @Test fun `login stores tokens and sends credentials as json`() = runTest {
        server.enqueue(json(loginOk))
        client.login(hostPort(), "klaus", "pw")

        assertEquals("A1", creds.accessToken)
        assertEquals("R1", creds.refreshToken)
        assertEquals("http://${hostPort()}", creds.baseUrl)
        val req = server.takeRequest()
        assertEquals("/v1/users/login", req.path)
        assertEquals("""{"username":"klaus","password":"pw"}""", req.body.readUtf8())
    }

    @Test fun `login surfaces the server's message on bad credentials`() = runTest {
        server.enqueue(json("""{"success":10006,"message":"Wrong username or password"}""", 400))
        val e = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.login(hostPort(), "klaus", "bad") } }
        assertEquals("Wrong username or password", e.message)
        assertNull(creds.accessToken)
    }

    @Test fun `login fails when a v1 envelope reports an error inside HTTP 200`() = runTest {
        server.enqueue(json("""{"success":500,"message":"db locked"}"""))
        val e = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.login(hostPort(), "a", "b") } }
        assertEquals("db locked", e.message)
    }

    @Test fun `requests carry the raw token with no Bearer prefix`() = runTest {
        server.enqueue(json(loginOk)); server.enqueue(json(utilOk))
        client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        client.utilization()
        assertEquals("A1", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun `expired access token is refreshed once and the request retried`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()

        server.enqueue(json("""{"message":"expired"}""", 401))
        server.enqueue(json("""{"success":200,"data":{"access_token":"A2","refresh_token":"R2","expires_at":2}}"""))
        server.enqueue(json(utilOk))

        assertEquals(10.0, client.utilization().cpuPercent, 0.0)

        assertEquals("A1", server.takeRequest().getHeader("Authorization"))
        val refresh = server.takeRequest()
        assertEquals("/v1/users/refresh", refresh.path)
        assertEquals("""{"refresh_token":"R1"}""", refresh.body.readUtf8())
        assertEquals("A2", server.takeRequest().getHeader("Authorization"))
        assertEquals("A2", creds.accessToken)
        assertEquals("R2", creds.refreshToken)
    }

    @Test fun `rejected refresh token signs the user out`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("{}", 401))                       // original request
        server.enqueue(json("""{"message":"nope"}""", 401))   // refresh rejected

        assertThrows(CasaException.Unauthorized::class.java) { runTestBlocking { client.utilization() } }
        assertTrue(creds.signedOut)
    }

    @Test fun `network failure during refresh does not sign the user out`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("{}", 401))
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START))

        assertThrows(CasaException.Unauthorized::class.java) { runTestBlocking { client.utilization() } }
        assertTrue("an offline blip must keep the session", !creds.signedOut)
    }

    @Test fun `the token is never sent to or refreshed for another host`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()

        // A second server stands in for a third-party icon CDN, reached through the shared client.
        MockWebServer().use { cdn ->
            cdn.start()
            cdn.enqueue(MockResponse().setResponseCode(401))
            cdn.enqueue(MockResponse().setResponseCode(200).setBody("png"))
            val resp = client.http.newCall(Request.Builder().url(cdn.url("/icon.png")).build()).execute()
            resp.close()

            assertEquals(401, resp.code) // no retry
            assertEquals(1, cdn.requestCount)
            assertNull("token leaked to a third-party host", cdn.takeRequest().getHeader("Authorization"))
        }
        assertEquals(0, server.requestCount - 1) // no refresh call was made to our server either
    }

    @Test fun `set app status sends a bare json string`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("""{"message":"ok"}"""))
        client.setAppStatus("my app", AppAction.Restart)
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/v2/app_management/compose/my%20app/status", req.path)
        assertEquals("\"restart\"", req.body.readUtf8())
    }

    @Test fun `app logs come back as plain text`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("""{"message":"ok","data":"line1\nline2"}"""))
        assertEquals("line1\nline2", client.appLogs("x", 50))
        assertEquals("/v2/app_management/compose/x/logs?lines=50", server.takeRequest().path)
    }

    @Test fun `app settings are fetched as raw YAML with an exact Accept header`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        val yaml = "name: jellyfin\nservices:\n  jellyfin:\n    image: linuxserver/jellyfin\n"
        server.enqueue(MockResponse().setBody(yaml).setHeader("Content-Type", "text/plain; charset=UTF-8"))
        assertEquals(yaml, client.appComposeYaml("my app"))
        val req = server.takeRequest()
        assertEquals("/v2/app_management/compose/my%20app", req.path)
        // CasaOS compares the header as a plain string; anything extra gets its debug JSON instead.
        assertEquals("application/yaml", req.getHeader("Accept"))
    }

    @Test fun `saving app settings puts the YAML and checks ports`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("""{"message":"compose app is being applied with changes asynchroniously"}"""))
        client.applyAppSettings("jellyfin", "services: {}\n")
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertEquals("/v2/app_management/compose/jellyfin?check_port_conflict=true", req.path)
        assertTrue(req.getHeader("Content-Type")!!.startsWith("application/yaml"))
        assertEquals("services: {}\n", req.body.readUtf8())
    }

    @Test fun `a port clash says which port`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("""{"message":"there are ports in use","data":{"ports_in_use":{"TCP":["8080"],"UDP":["1900"]}}}""", 400))
        val e = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.applyAppSettings("x", "services: {}") } }
        assertEquals("Ports 8080, 1900/udp are already used by something else on the server.", e.message)

        server.enqueue(json("""{"message":"yaml: line 3: mapping values are not allowed"}""", 400))
        val e2 = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.applyAppSettings("x", "services: {}") } }
        assertEquals("yaml: line 3: mapping values are not allowed", e2.message)
    }

    @Test fun `updating an app patches its compose app`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("""{"message":"compose app is being updated asynchronously"}"""))
        client.updateApp("jellyfin")
        val req = server.takeRequest()
        assertEquals("PATCH", req.method)
        assertEquals("/v2/app_management/compose/jellyfin", req.path)
        assertEquals("A1", req.getHeader("Authorization"))
    }

    @Test fun `the store's version comes from the stable endpoint, and is null for non-store apps`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("""{"message":"ok","data":{"tag":"10.9.1"}}"""))
        assertEquals("10.9.1", client.storeStableTag("jellyfin"))
        assertEquals("/v2/app_management/apps/jellyfin/stable", server.takeRequest().path)

        server.enqueue(json("""{"message":"Not Found"}""", 404))
        assertNull(client.storeStableTag("my-custom-app"))
    }

    @Test fun `folder listing encodes the path and parses entries`() = runTest {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
        server.enqueue(json("""{"success":200,"data":{"content":[{"name":"x y.txt","is_dir":false,"size":3,"path":"/DATA/a b/x y.txt"}]}}"""))
        val listing = client.folder("/DATA/a b")
        assertEquals("/DATA/a b/x y.txt", listing.entries.single().path)
        assertTrue(server.takeRequest().path!!.startsWith("/v1/folder?path=%2FDATA%2Fa%20b"))
    }

    private fun folderPage(total: Int, vararg names: String) = json(
        """{"success":200,"data":{"content":[${names.joinToString(",") { """{"name":"$it","path":"/DATA/$it"}""" }}],"total":$total}}""",
    )

    @Test fun `a folder bigger than one page is fetched page by page`() = runTest {
        signedIn()
        server.enqueue(folderPage(5, "e", "d"))
        server.enqueue(folderPage(5, "d", "c")) // "d" moved down a page as a file was added before it
        server.enqueue(folderPage(5, "b", "a"))

        assertEquals(listOf("a", "b", "c", "d", "e"), client.folder("/DATA").entries.map { it.name })
        (1..3).forEach { index ->
            val url = server.takeRequest().requestUrl!!
            assertEquals(index.toString(), url.queryParameter("index"))
            assertEquals("2000", url.queryParameter("size"))
        }
        assertEquals(4, server.requestCount) // login plus three pages, no more
    }

    @Test fun `folder paging stops when a page brings nothing new`() = runTest {
        signedIn()
        // A server that ignores the page number and keeps sending the first one.
        server.enqueue(folderPage(9, "a", "b"))
        server.enqueue(folderPage(9, "a", "b"))
        server.enqueue(folderPage(9, "a", "b"))

        assertEquals(listOf("a", "b"), client.folder("/DATA").entries.map { it.name })
        assertEquals(3, server.requestCount) // login plus two pages
    }

    @Test fun `folder paging stops on an empty page`() = runTest {
        signedIn()
        server.enqueue(folderPage(9, "a"))
        server.enqueue(folderPage(9))

        assertEquals(listOf("a"), client.folder("/DATA").entries.map { it.name })
        assertEquals(3, server.requestCount)
    }

    @Test fun `unreachable server maps to a network error`() = runTest {
        server.shutdown()
        assertThrows(CasaException.Network::class.java) { runTestBlocking { client.login("127.0.0.1:1", "a", "b") } }
    }

    private suspend fun signedIn() {
        server.enqueue(json(loginOk)); client.login(hostPort(), "klaus", "pw"); server.takeRequest()
    }

    private val ok = """{"success":200,"message":"ok","data":null}"""
    private val mb = 1024 * 1024

    @Test fun `file actions send what the CasaOS and ReCasaOS dashboards send`() = runTest {
        signedIn()
        repeat(4) { server.enqueue(json(ok)) }

        client.createFolder("/DATA/New folder")
        server.takeRequest().let {
            assertEquals("POST", it.method); assertEquals("/v1/folder", it.path)
            assertEquals("""{"path":"/DATA/New folder"}""", it.body.readUtf8())
        }
        client.rename("/DATA/a.txt", "/DATA/b.txt")
        server.takeRequest().let {
            assertEquals("PUT", it.method); assertEquals("/v1/file/name", it.path)
            assertEquals("""{"old_path":"/DATA/a.txt","new_path":"/DATA/b.txt"}""", it.body.readUtf8())
        }
        client.delete(listOf("/DATA/a", "/DATA/b"))
        server.takeRequest().let {
            assertEquals("DELETE", it.method); assertEquals("/v1/batch", it.path)
            assertEquals("""["/DATA/a","/DATA/b"]""", it.body.readUtf8())
        }
        client.transfer(listOf("/DATA/a"), "/DATA/Media", move = true)
        server.takeRequest().let {
            assertEquals("POST", it.method); assertEquals("/v1/batch/task", it.path)
            assertEquals("""{"type":"move","to":"/DATA/Media","style":"skip","item":[{"from":"/DATA/a"}]}""", it.body.readUtf8())
        }
    }

    @Test fun `text files are saved, and folders measured, as the dashboard does`() = runTest {
        signedIn()
        server.enqueue(json(ok))
        client.writeText("/DATA/app/config.yml", "a: \"1\"\nb: 2\n")
        server.takeRequest().let {
            assertEquals("PUT", it.method); assertEquals("/v1/file", it.path)
            assertEquals("""{"path":"/DATA/app/config.yml","content":"a: \"1\"\nb: 2\n"}""", it.body.readUtf8())
        }
        server.enqueue(json("""{"success":200,"message":"ok","data":123456789012}"""))
        assertEquals(123456789012L, client.folderSize("/DATA/Media & more"))
        server.takeRequest().let {
            assertEquals("GET", it.method); assertEquals("/v1/folder/size", it.requestUrl!!.encodedPath)
            assertEquals("/DATA/Media & more", it.requestUrl!!.queryParameter("path"))
        }
        server.enqueue(json("""{"success":200,"message":"ok","data":7}"""))
        assertEquals(7, client.folderCount("/DATA"))
        assertEquals("/v1/folder/count", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test fun `copies and moves are followed on the message bus's event socket`() = runBlocking<Unit> {
        signedIn()
        val report = """{"data":[{"id":"t1","type":"copy","to":"/DATA/Media","processed_size":5,"total_size":10,"finished":false,"status":"PROCESSING","processing_path":"/DATA/a"}],"state":"NORMAL"}"""
        val frame = """{"sourceID":"casaos","name":"casaos:file:operate","properties":{"file_operate":${JsonPrimitive(report)}},"timestamp":"2026-12-10T10:00:00Z","uuid":"u1"}"""
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(frame)
            }
        }))
        var opened = false
        val first = withTimeout(10_000) { client.fileOperations(opened = { opened = true }).first() }
        assertTrue(opened)
        assertEquals(listOf(ServerOperation("t1", "copy", "/DATA/Media", 5, 10, finished = false, status = "PROCESSING")), first)
        server.takeRequest().let {
            assertEquals("/v2/message_bus/event/casaos", it.requestUrl!!.encodedPath)
            assertEquals("casaos:file:operate", it.requestUrl!!.queryParameter("names"))
            assertEquals("A1", it.getHeader("Authorization"))
        }
    }

    @Test fun `a server whose message bus can't be reached ends the reports with a network error`() = runBlocking<Unit> {
        signedIn()
        server.enqueue(json("""{"message":"not found"}""", 404))
        val e = assertThrows(CasaException.Network::class.java) { runTestBlocking { client.fileOperations().first() } }
        assertTrue(e.message!!.contains("404"))
    }

    @Test fun `only ReCasaOS is sent deletes to its trash, asked once per server`() = runTest {
        signedIn()
        server.enqueue(json("""{"success":200,"message":"ok","data":{"initialized":true,"key":"","gpus":0}}"""))
        assertEquals(false, client.hasTrash())
        assertEquals(false, client.hasTrash())
        assertEquals("/v1/users/status", server.takeRequest().path)
        assertEquals(2, server.requestCount) // with the sign-in

        creds.baseUrl = "http://${hostPort()}/" // another server, as far as it knows: asked again
        server.enqueue(json("""{"success":200,"message":"ok","data":{"initialized":true,"first_admin":"web"}}"""))
        assertEquals(true, client.hasTrash())
        assertEquals(true, client.hasTrash())
        assertEquals(3, server.requestCount)
    }

    @Test fun `a server that can't be asked has no trash until it answers`() = runTest {
        signedIn()
        server.enqueue(json("""{"success":500,"message":"busy"}""", 500))
        assertEquals(false, client.hasTrash())
        server.enqueue(json("""{"success":200,"message":"ok","data":{"first_admin":"web"}}"""))
        assertEquals(true, client.hasTrash())
    }

    @Test fun `moving to the trash sends the flag, and says what stayed`() = runTest {
        signedIn()
        server.enqueue(json(ok))
        assertEquals(emptyList<TrashRefusal>(), client.moveToTrash(listOf("/DATA/a", "/DATA/b c")))
        server.takeRequest().let {
            assertEquals("DELETE", it.method); assertEquals("/v1/batch?to_trash=true", it.path)
            assertEquals("""["/DATA/a","/DATA/b c"]""", it.body.readUtf8())
        }

        server.enqueue(json(
            """{"success":60007,"message":"Cannot be moved to the trash","data":[{"path":"/media/usb/x","reason":"cannot be moved to the trash: read-only file system"}]}""",
            409,
        ))
        assertEquals(
            listOf(TrashRefusal("/media/usb/x", "cannot be moved to the trash: read-only file system")),
            client.moveToTrash(listOf("/DATA/a", "/media/usb/x")),
        )

        // Any other failure is one.
        server.enqueue(json("""{"success":500,"message":"permission denied"}""", 500))
        val e = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.moveToTrash(listOf("/DATA/a")) } }
        assertEquals("permission denied", e.message)
    }

    @Test fun `the trash is listed and put back by disk and name`() = runTest {
        signedIn()
        server.enqueue(json(
            """{"success":200,"message":"ok","data":{"items":[{"trash":"/DATA","name":"a.jpg.2","path":"/DATA/Photos/a.jpg",
            "deleted_at":"2026-12-10T10:00:00+01:00","is_dir":false,"size":12}],"size":12,"retention_days":30}}""",
        ))
        val items = client.trash()
        assertEquals(listOf(TrashItem("/DATA", "a.jpg.2", "/DATA/Photos/a.jpg", "2026-12-10T10:00:00+01:00", false)), items)
        assertEquals("/v1/file/trash", server.takeRequest().path)

        server.enqueue(json("""{"success":200,"message":"ok","data":["/DATA/Photos/a (restored).jpg"]}"""))
        assertEquals(listOf("/DATA/Photos/a (restored).jpg"), client.restoreFromTrash(items))
        server.takeRequest().let {
            assertEquals("POST", it.method); assertEquals("/v1/file/trash/restore", it.path)
            assertEquals("""[{"trash":"/DATA","name":"a.jpg.2"}]""", it.body.readUtf8())
        }
    }

    @Test fun `a v1 failure inside a 200 is an error`() = runTest {
        signedIn()
        server.enqueue(json("""{"success":500,"message":"file exists"}"""))
        val e = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.createFolder("/DATA/x") } }
        assertEquals("file exists", e.message)
    }

    @Test fun `uploads are split into numbered chunks with the folder and name`() = runTest {
        signedIn()
        val size = 1024 * 1024 + 10 // one full chunk and a 10-byte one
        repeat(2) { server.enqueue(json(ok)) }
        val progress = mutableListOf<Long>()
        client.upload("/DATA/Photos", "cat.jpg", size.toLong(), ByteArray(size) { 7 }.inputStream()) { done, _ -> progress += done }

        val first = server.takeRequest()
        assertEquals("/v1/file/upload", first.path)
        val body1 = first.body.readUtf8()
        assertEquals("1", formField(body1, "chunkNumber"))
        assertEquals("2", formField(body1, "totalChunks"))
        assertEquals("/DATA/Photos", formField(body1, "path"))
        assertEquals("cat.jpg", formField(body1, "relativePath"))
        assertTrue(body1.contains("name=\"file\"; filename=\"cat.jpg\""))
        val body2 = server.takeRequest().body.readUtf8()
        assertEquals("2", formField(body2, "chunkNumber"))
        assertEquals("10", formField(body2, "currentChunkSize"))
        assertEquals(listOf(1024L * 1024, size.toLong()), progress)
    }

    @Test fun `upload chunks go several at once and the last one only after the rest are answered`() = runTest {
        signedIn()
        val size = 5 * 1024 * 1024 + 3 // five full chunks and a small last one
        val inFlight = java.util.concurrent.atomic.AtomicInteger()
        var most = 0
        val busyAtLast = java.util.concurrent.atomic.AtomicInteger(-1)
        val bytes = java.util.concurrent.ConcurrentHashMap<String, Long>()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val now = inFlight.incrementAndGet()
                synchronized(this) { most = maxOf(most, now) }
                val body = request.body.readUtf8()
                val chunk = formField(body, "chunkNumber")!!
                bytes[chunk] = request.bodySize
                if (chunk == "6") busyAtLast.set(now - 1) else Thread.sleep(150)
                inFlight.decrementAndGet()
                return json(ok)
            }
        }
        val progress = mutableListOf<Long>()
        client.upload("/DATA/Videos", "clip.mp4", size.toLong(), ByteArray(size) { 7 }.inputStream()) { done, _ -> progress += done }

        assertEquals(6, bytes.size)
        assertTrue("chunks should overlap, most at once was $most", most in 2..3)
        assertEquals("nothing else should be in flight when the last chunk arrives", 0, busyAtLast.get())
        assertEquals(size.toLong(), progress.last())
        assertEquals(progress.sorted(), progress)
    }

    private class SentChunk(val number: Int, val of: Int, val size: Int, val totalSize: Long)

    /** Has the server accept every chunk of an upload, and lists them as they arrive. */
    private fun acceptChunks(): List<SentChunk> {
        val sent = java.util.concurrent.CopyOnWriteArrayList<SentChunk>()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                sent += SentChunk(
                    number = formField(body, "chunkNumber")!!.toInt(),
                    of = formField(body, "totalChunks")!!.toInt(),
                    size = formField(body, "currentChunkSize")!!.toInt(),
                    totalSize = formField(body, "totalSize")!!.toLong(),
                )
                return json(ok)
            }
        }
        return sent
    }

    /** Uploads [actual] bytes as if they were [declared], and checks that it fails without the server joining a file. */
    private fun assertWrongSize(declared: Long, actual: Int) {
        val sent = acceptChunks()
        assertThrows("$actual bytes declared as $declared", CasaException.WrongSize::class.java) {
            runTestBlocking { client.upload("/DATA", "a.bin", declared, ByteArray(actual).inputStream()) }
        }
        assertTrue("$actual bytes declared as $declared sent the last chunk", sent.none { it.number == it.of })
    }

    @Test fun `an upload longer than its size fails before the last chunk`() = runTest {
        signedIn()
        assertWrongSize(declared = 0, actual = 3 * mb)
        assertWrongSize(declared = 0, actual = 1)
        assertWrongSize(declared = 1000, actual = 1001)
        assertWrongSize(declared = mb + 10L, actual = mb + 11)
        // The last chunk is full here, so only looking past it shows there's more.
        assertWrongSize(declared = mb.toLong(), actual = mb + 1)
        assertWrongSize(declared = 2L * mb, actual = 3 * mb)
    }

    @Test fun `an upload shorter than its size fails before the last chunk`() = runTest {
        signedIn()
        assertWrongSize(declared = 3L * mb, actual = 1000)
        assertWrongSize(declared = 3L * mb, actual = 0)
        // Ends in the middle chunk, right after it, and in the last one.
        assertWrongSize(declared = 2L * mb + 10, actual = mb + 5)
        assertWrongSize(declared = 2L * mb + 10, actual = 2 * mb)
        assertWrongSize(declared = 2L * mb + 10, actual = 2 * mb + 9)
        assertWrongSize(declared = 2L * mb, actual = 2 * mb - 1)
    }

    @Test fun `an upload with an impossible size fails`() = runTest {
        signedIn()
        assertWrongSize(declared = -1, actual = 0)
        assertWrongSize(declared = -1, actual = 10)
        assertWrongSize(declared = Long.MAX_VALUE, actual = 10)
    }

    @Test fun `an upload that fills its last chunk exactly is sent whole`() = runTest {
        signedIn()
        val sent = acceptChunks()
        client.upload("/DATA", "a.bin", 2L * mb, ByteArray(2 * mb).inputStream())
        assertEquals(listOf(1, 2), sent.map { it.number })
        assertEquals(listOf(2, 2), sent.map { it.of })
        assertEquals(listOf(mb, mb), sent.map { it.size })
    }

    @Test fun `an empty file is uploaded as one empty chunk`() = runTest {
        signedIn()
        val sent = acceptChunks()
        client.upload("/DATA", "empty.txt", 0, ByteArray(0).inputStream())
        val chunk = sent.single()
        assertEquals(listOf(1, 1, 0), listOf(chunk.number, chunk.of, chunk.size))
        assertEquals(0L, chunk.totalSize)
    }

    @Test fun `a file with the right size is read only once`() = runTest {
        signedIn()
        val sent = acceptChunks()
        var opened = 0
        client.uploadMeasured("/DATA", "a.bin", 1000) { opened++; ByteArray(1000).inputStream() }
        assertEquals(1, opened)
        assertEquals(1000L, sent.single().totalSize)
    }

    @Test fun `a file with no size or a size of 0 is measured before it's uploaded`() = runTest {
        signedIn()
        for (reported in listOf(-1L, 0L)) {
            val sent = acceptChunks()
            var opened = 0
            client.uploadMeasured("/DATA", "a.bin", reported) { opened++; ByteArray(mb + 7).inputStream() }
            assertEquals(2, opened)
            assertEquals(listOf(mb, 7), sent.map { it.size })
            assertTrue(sent.all { it.totalSize == mb + 7L })
        }
    }

    @Test fun `a file with the wrong size is measured and uploaded again`() = runTest {
        signedIn()
        for (reported in listOf(1000L, 3L * mb)) {
            val sent = acceptChunks()
            var opened = 0
            val progress = mutableListOf<Pair<Long, Long>>()
            client.uploadMeasured("/DATA", "a.bin", reported, { done, total -> progress += done to total }) {
                opened++
                ByteArray(mb + 7).inputStream()
            }
            assertEquals(3, opened)
            val joined = sent.single { it.number == it.of }
            assertEquals(mb + 7L, joined.totalSize)
            assertEquals(listOf(mb, 7), sent.filter { it.totalSize == mb + 7L }.map { it.size })
            // Starts over with the total unknown, then counts up to the real size.
            val again = progress.drop(progress.indexOf(0L to -1L))
            assertEquals(listOf(0L to -1L, mb.toLong() to mb + 7L, mb + 7L to mb + 7L), again)
        }
    }

    @Test fun `a file that keeps growing fails after one more try`() = runTest {
        signedIn()
        val sent = acceptChunks()
        var opened = 0
        assertThrows(CasaException.WrongSize::class.java) {
            runTestBlocking { client.uploadMeasured("/DATA", "a.log", 1000) { opened++; ByteArray(1000 + opened).inputStream() } }
        }
        assertEquals(3, opened)
        assertEquals(0, sent.size)
    }

    @Test fun `an upload the server refuses isn't tried again`() = runTest {
        signedIn()
        server.enqueue(json("""{"success":500,"message":"disk full"}"""))
        var opened = 0
        assertThrows(CasaException.Server::class.java) {
            runTestBlocking { client.uploadMeasured("/DATA", "a.bin", 10) { opened++; ByteArray(10).inputStream() } }
        }
        assertEquals(1, opened)
    }

    @Test fun `installing fetches the store's compose file and posts it back`() = runTest {
        signedIn()
        val yaml = "name: jellyfin\nservices: {}\n"
        server.enqueue(MockResponse().setBody(yaml))
        server.enqueue(json("""{"message":"compose app is being installed asynchronously"}"""))
        client.installStoreApp("jellyfin")

        val get = server.takeRequest()
        assertEquals("/v2/app_management/apps/jellyfin/compose", get.path)
        assertEquals("application/yaml", get.getHeader("Accept"))
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("/v2/app_management/compose?check_port_conflict=true", post.path)
        assertEquals(yaml, post.body.readUtf8())
    }

    @Test fun `uninstalling deletes the compose app, keeping data unless asked`() = runTest {
        signedIn()
        repeat(2) { server.enqueue(json("""{"message":"ok"}""")) }
        client.uninstallApp("jellyfin", deleteData = false)
        server.takeRequest().let {
            assertEquals("DELETE", it.method)
            assertEquals("/v2/app_management/compose/jellyfin?delete_config_folder=false", it.path)
        }
        client.uninstallApp("jellyfin", deleteData = true)
        assertEquals("/v2/app_management/compose/jellyfin?delete_config_folder=true", server.takeRequest().path)
    }

    @Test fun `previews read only the start of a file`() = runTest {
        signedIn()
        server.enqueue(MockResponse().setBody("x".repeat(5000)))
        assertEquals(100, client.readStart("/DATA/log.txt", 100).size) // a server that ignores the range is cut short
        val req = server.takeRequest()
        assertEquals("/v1/file?path=%2FDATA%2Flog.txt", req.path)
        assertEquals("bytes=0-99", req.getHeader("Range"))
        assertEquals("A1", req.getHeader("Authorization"))
    }

    @Test fun `previews take a partial reply as it comes`() = runTest {
        signedIn()
        server.enqueue(MockResponse().setResponseCode(206).setBody("hello"))
        assertEquals("hello", client.readStart("/DATA/a.txt", 5).decodeToString())
        assertEquals("bytes=0-4", server.takeRequest().getHeader("Range"))
        server.enqueue(MockResponse().setResponseCode(206).setBody("hi")) // a file shorter than the range
        assertEquals("hi", client.readStart("/DATA/b.txt", 1024).decodeToString())
        assertEquals("bytes=0-1023", server.takeRequest().getHeader("Range"))
    }

    @Test fun `a preview of an empty file is empty, and errors say why`() = runTest {
        signedIn()
        server.enqueue(MockResponse().setResponseCode(416))
        assertEquals(0, client.readStart("/DATA/empty.txt", 100).size)
        server.enqueue(json("""{"message":"not found"}""", 404))
        val e = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.readStart("/DATA/gone.txt", 100) } }
        assertEquals(404, e.code)
        server.enqueue(json("{}", 401))                       // original request
        server.enqueue(json("""{"message":"nope"}""", 401))   // refresh rejected
        assertThrows(CasaException.Unauthorized::class.java) { runTestBlocking { client.readStart("/DATA/a.txt", 100) } }
    }

    @Test fun `reading from an offset asks for that range, signed in`() = runTest {
        signedIn()
        server.enqueue(MockResponse().setResponseCode(206).setBody("lo world"))
        val text = client.openFrom("/DATA/a.txt", 3).use { it.readBytes().decodeToString() }
        assertEquals("lo world", text)
        val req = server.takeRequest()
        assertEquals("bytes=3-", req.getHeader("Range"))
        assertEquals("A1", req.getHeader("Authorization"))
        assertEquals("/v1/file?path=%2FDATA%2Fa.txt", req.path)
    }

    @Test fun `a server that ignores the range has the start skipped`() = runTest {
        signedIn()
        server.enqueue(MockResponse().setBody("hello world"))
        assertEquals("world", client.openFrom("/DATA/a.txt", 6).use { it.readBytes().decodeToString() })
        server.enqueue(MockResponse().setBody("hello"))
        assertEquals("hello", client.openFrom("/DATA/a.txt", 0).use { it.readBytes().decodeToString() })
        server.takeRequest()
        assertNull(server.takeRequest().getHeader("Range")) // the whole file needs no range
    }

    @Test fun `reading from the very end gives nothing, and errors say why`() = runTest {
        signedIn()
        server.enqueue(MockResponse().setResponseCode(416))
        assertEquals(0, client.openFrom("/DATA/a.txt", 5).use { it.readBytes().size })
        server.enqueue(json("""{"message":"not found"}""", 404))
        assertThrows(CasaException.Server::class.java) { client.openFrom("/DATA/gone.txt", 0) }
    }

    @Test fun `a connection lost partway through a reply is a network error`() = runTest {
        signedIn()
        val cutShort = { MockResponse().setBody(utilOk).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) }
        server.enqueue(cutShort())
        assertThrows(CasaException.Network::class.java) { runTestBlocking { client.utilization() } }
        server.enqueue(cutShort())
        assertThrows(CasaException.Network::class.java) { runTestBlocking { client.readStart("/DATA/a.txt", 1024) } }
    }

    // region ReCasaOS

    private val twoFactorRequired = """{"success":10014,"message":"Two-factor code required","data":{"pre_auth_token":"P1","expires_at":1}}"""

    @Test fun `a ReCasaOS account with two-factor sign-in asks for a code before signing in`() = runTest {
        server.enqueue(json(twoFactorRequired))
        val challenge = client.login(hostPort(), "klaus", "pw")

        assertEquals("P1", challenge?.preAuthToken)
        assertEquals("http://${hostPort()}", challenge?.baseUrl)
        assertNull(creds.accessToken)
        server.takeRequest()

        server.enqueue(json(loginOk))
        client.verifyTwoFactor(challenge!!, " 123 456 ")
        server.takeRequest().let {
            assertEquals("POST", it.method); assertEquals("/v1/users/2fa/verify", it.path)
            assertNull(it.getHeader("Authorization"))
            assertEquals("""{"pre_auth_token":"P1","code":"123456"}""", it.body.readUtf8())
        }
        assertEquals("A1", creds.accessToken)
        assertEquals("http://${hostPort()}", creds.baseUrl)
    }

    @Test fun `a recovery code goes as one`() = runTest {
        server.enqueue(json(twoFactorRequired)); val challenge = client.login(hostPort(), "klaus", "pw")!!; server.takeRequest()
        server.enqueue(json(loginOk))
        client.verifyTwoFactor(challenge, "abcde-2fg7h")
        assertEquals("""{"pre_auth_token":"P1","recovery_code":"abcde-2fg7h"}""", server.takeRequest().body.readUtf8())
    }

    @Test fun `a wrong code can be tried again, a stale sign-in can't`() = runTest {
        server.enqueue(json(twoFactorRequired)); val challenge = client.login(hostPort(), "klaus", "pw")!!; server.takeRequest()

        server.enqueue(json("""{"success":10015,"message":"Two-factor code invalid"}""", 400))
        val wrong = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.verifyTwoFactor(challenge, "000000") } }
        assertEquals("That code didn't work. Check it and try again.", wrong.message)

        server.enqueue(json("""{"success":20006,"message":"Verification failure"}""", 400))
        assertThrows(CasaException.SignInExpired::class.java) { runTestBlocking { client.verifyTwoFactor(challenge, "123456") } }

        server.enqueue(json("""{"success":10012,"message":"Too many login requests"}""", 429))
        assertEquals(
            "Too many login requests",
            assertThrows(CasaException.Server::class.java) { runTestBlocking { client.verifyTwoFactor(challenge, "123456") } }.message,
        )
        assertNull(creds.accessToken)
    }

    @Test fun `an account that isn't an administrator is told so`() = runTest {
        signedIn()
        server.enqueue(json("""{"success":10011,"message":"Insufficient permissions"}""", 403))
        val e = assertThrows(CasaException.Server::class.java) { runTestBlocking { client.apps() } }
        assertEquals(403, e.code)
        assertTrue(e.message!!.contains("administrator"))
        assertTrue(!creds.signedOut)
    }

    @Test fun `settings name the server's software and version`() = runTest {
        signedIn()
        server.enqueue(json("""{"success":200,"message":"ok","data":{"initialized":true,"key":"","gpus":0}}"""))
        server.enqueue(MockResponse().setBody("0.4.15"))
        assertEquals("CasaOS 0.4.15", client.versionLabel())
        assertEquals("/v1/users/status", server.takeRequest().path)
        assertEquals("/v1/sys/version/current", server.takeRequest().path)

        server.enqueue(json("""{"success":200,"message":"ok","data":{"initialized":true,"key":"","first_admin":"web","gpus":0,"login_style":"classic"}}"""))
        server.enqueue(json("""{"success":200,"message":"ok","data":{"current_version":"v0.4.95","need_update":false,"version":{}}}"""))
        assertEquals("ReCasaOS v0.4.95", client.versionLabel())
        server.takeRequest()
        assertEquals("/v1/sys/version", server.takeRequest().path)
    }

    @Test fun `streaming headers come after a call that needs a fresh token`() = runTest {
        signedIn()
        server.enqueue(json("""{"message":"expired"}""", 401))
        server.enqueue(json("""{"success":200,"data":{"access_token":"A2","refresh_token":"R2","expires_at":2}}"""))
        server.enqueue(json("""{"success":200,"data":{"username":"klaus"}}"""))

        assertEquals(mapOf("Authorization" to "A2"), client.authHeadersForStreaming())
        assertEquals("/v1/users/current", server.takeRequest().path)
    }

    // endregion

    /** The value of a plain field in a multipart form body. */
    private fun formField(body: String, name: String): String? =
        Regex("name=\"$name\"\r\n(?:[^\r\n]+\r\n)*\r\n([^\r]*)\r\n").find(body)?.groupValues?.get(1)

    /** assertThrows takes a non-suspending lambda; this bridges to the suspend API. */
    private fun runTestBlocking(block: suspend () -> Unit) = kotlinx.coroutines.runBlocking { block() }
}
