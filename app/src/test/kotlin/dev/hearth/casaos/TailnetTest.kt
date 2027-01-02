package dev.hearth.casaos

import dev.hearth.casaos.data.CasaClient
import dev.hearth.casaos.data.CasaException
import dev.hearth.casaos.data.Credentials
import dev.hearth.casaos.data.KeyValueStore
import dev.hearth.casaos.data.PageCookies
import dev.hearth.casaos.data.PhoneNetwork
import dev.hearth.casaos.data.PhoneTailscale
import dev.hearth.casaos.data.Secrets
import dev.hearth.casaos.data.ServerRoute
import dev.hearth.casaos.data.SshRoute
import dev.hearth.casaos.data.Tailnet
import dev.hearth.casaos.data.TailnetAnswer
import dev.hearth.casaos.data.TailnetConfig
import dev.hearth.casaos.data.TailnetEngine
import dev.hearth.casaos.data.TailnetError
import dev.hearth.casaos.data.TailnetException
import dev.hearth.casaos.data.TailnetPhase
import dev.hearth.casaos.data.TailnetPhone
import dev.hearth.casaos.data.TailnetProblem
import dev.hearth.casaos.data.TailnetRequest
import dev.hearth.casaos.data.TailnetServerFinder
import dev.hearth.casaos.data.TailnetState
import dev.hearth.casaos.data.TokenDto
import dev.hearth.casaos.data.deviceName
import dev.hearth.casaos.data.lookUpServerRoute
import dev.hearth.casaos.data.mayBeServers
import dev.hearth.casaos.data.parseTailscaleStatus
import dev.hearth.casaos.data.readProxyAnswer
import dev.hearth.casaos.data.tailnetProblem
import dev.hearth.casaos.ui.settings.ConnectionSummary
import dev.hearth.casaos.ui.settings.TailscaleState
import dev.hearth.casaos.ui.settings.connectionSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Hearth on a tailnet with a server called "casaos", a phone, an offline laptop and one of Mullvad's exit nodes. */
private fun status(backend: String = "Running", signInUrl: String = "") = """
    {
      "Version": "1.106.8", "BackendState": "$backend", "AuthURL": "$signInUrl",
      "Self": {"HostName": "hearth-pixel-9", "DNSName": "hearth-pixel-9.tail1234.ts.net.", "UserID": 1,
        "TailscaleIPs": ["100.64.0.9", "fd7a:115c:a1e0::9"], "Online": true},
      "CurrentTailnet": {"Name": "someone@example.com"},
      "User": {"1": {"LoginName": "someone@example.com"}},
      "Peer": {
        "a": {"DNSName": "casaos.tail1234.ts.net.", "OS": "linux", "TailscaleIPs": ["100.64.0.2", "fd7a:115c:a1e0::2"], "Online": true},
        "b": {"DNSName": "phone.tail1234.ts.net.", "OS": "android", "TailscaleIPs": ["100.64.0.3"], "Online": true},
        "c": {"DNSName": "laptop.tail1234.ts.net.", "OS": "windows", "TailscaleIPs": ["100.64.0.4"], "Online": false},
        "d": {"DNSName": "us-nyc-wg-301.mullvad.ts.net.", "OS": "", "TailscaleIPs": ["100.64.0.5"], "Online": true}
      }
    }
"""

private const val PAGE = "https://login.tailscale.com/a/123"

private class Prefs(val values: MutableMap<String, String> = Collections.synchronizedMap(mutableMapOf())) : KeyValueStore {
    override fun get(key: String): String? = values[key]
    override fun edit(changes: Map<String, String?>) = changes.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
}

private class Box(var works: Boolean = true) : Secrets {
    override fun encrypt(plain: String) = "sealed:" + plain.reversed()
    override fun decrypt(blob: String) = if (works) blob.removePrefix("sealed:").reversed() else null
}

/** The Go side, as far as the app can tell. */
private class FakeEngine(var port: Int = 1) : TailnetEngine {
    val calls: MutableList<TailnetRequest> = Collections.synchronizedList(mutableListOf())
    val ops get() = calls.map { it.op }

    @Volatile var status = status()
    @Volatile var notReady: String? = null
    @Volatile var startError: String? = null
    @Volatile var signOutError: String? = null

    /** The server isn't on the tailnet any more. */
    @Volatile var gone = false

    override fun call(request: TailnetRequest): TailnetAnswer {
        calls += request
        fun failing(code: String?) = TailnetAnswer(error = code?.let { TailnetError(it, "because") })
        return when (request.op) {
            "start" -> if (startError != null) failing(startError) else TailnetAnswer(port = port, user = "hearth", token = "token", realm = "Hearth 1")
            "status" -> TailnetAnswer(status = Json.parseToJsonElement(status).jsonObject)
            "ready" -> failing(notReady)
            "signOut" -> failing(signOutError)
            "resolve" -> if (request.host!!.startsWith("casaos") && !gone) TailnetAnswer(ips = listOf("100.64.0.2", "fd7a:115c:a1e0::2")) else failing("unknown")
            else -> TailnetAnswer()
        }
    }
}

private class FakePhone : TailnetPhone {
    var deleted = 0
    var onChange: (() -> Unit)? = null
    override fun config(key: String) = TailnetConfig("dir", "tmp", "hearth", key, "Pixel 9", "16")
    override fun network() = PhoneNetwork(emptyList(), "wlan0", "192.168.1.1")
    override fun watchNetwork(onChange: () -> Unit) { this.onChange = onChange }
    override fun deleteLogin() { deleted++ }

    /** The Tailscale app is on, and takes Hearth there too. */
    @Volatile var tailscaleApp = false
    override fun leadsToTailnet(address: InetAddress) = tailscaleApp
}

@OptIn(ExperimentalCoroutinesApi::class)
class TailnetSignInTest {
    private val prefs = Prefs()
    private val box = Box()
    private val engine = FakeEngine()
    private val phone = FakePhone()

    private var servers = emptyList<String>()

    private fun TestScope.tailnet() = Tailnet(prefs, box, engine, phone, backgroundScope, StandardTestDispatcher(testScheduler)) { servers }

    private fun TestScope.signedIn() = tailnet().also {
        it.signIn()
        advanceTimeBy(1_000)
        assertEquals(TailnetPhase.On, it.state.value.phase)
    }

    @Test fun `nothing happens until the user signs in`() = runTest {
        val tailnet = tailnet()
        tailnet.setFront(true)
        tailnet.refresh()
        runCurrent()
        assertEquals(TailnetPhase.Off, tailnet.state.value.phase)
        assertFalse(tailnet.handles("100.64.0.2"))
        assertFalse(tailnet.handles("casaos.tail1234.ts.net"))
        assertEquals("the Go library isn't even loaded", emptyList<String>(), engine.ops)
    }

    @Test fun `signing in opens the page once and finishes when it's approved there`() = runTest {
        val tailnet = tailnet()
        val pages = mutableListOf<String>()
        var finished = 0
        backgroundScope.launch { tailnet.signInPage.toList(pages) }
        backgroundScope.launch { tailnet.signInFinished.collect { finished++ } }
        engine.status = status("NoState")
        tailnet.signIn()
        runCurrent()
        assertEquals(TailnetPhase.Starting, tailnet.state.value.phase)
        assertEquals("the network is known before the device starts", listOf("network", "start"), engine.ops.take(2))

        engine.status = status("NeedsLogin", PAGE)
        advanceTimeBy(3_000)
        assertEquals(TailnetPhase.SignIn, tailnet.state.value.phase)
        assertEquals(PAGE, tailnet.state.value.signInUrl)
        assertEquals(listOf(PAGE), pages)
        assertFalse("not before it's done", tailnet.signedIn.value)
        tailnet.openSignInPage()
        runCurrent()
        assertEquals("again, for someone who closed it", listOf(PAGE, PAGE), pages)

        engine.status = status()
        advanceTimeBy(1_500)
        assertEquals(TailnetPhase.On, tailnet.state.value.phase)
        assertEquals("casaos", tailnet.state.value.status?.peers?.first()?.name)
        assertEquals("100.64.0.9", tailnet.address)
        assertEquals(1, finished)
    }

    @Test fun `once signed in, it takes the tailnet's addresses and names`() = runTest {
        val tailnet = signedIn()
        for (host in listOf("100.64.0.2", "fd7a:115c:a1e0::2", "[fd7a:115c:a1e0::2]", "casaos", "CasaOS", "casaos.tail1234.ts.net", "new.tail1234.ts.net.")) {
            assertTrue(host, tailnet.handles(host))
        }
        for (host in listOf("192.168.1.10", "casaos.local", "nas", "example.com", "100.20.1.1", "ts.net.example.com")) {
            assertFalse(host, tailnet.handles(host))
        }
        assertEquals(ServerRoute.Tailscale, lookUpServerRoute("casaos", tailnet))
        assertEquals(ServerRoute.LocalNetwork, lookUpServerRoute("192.168.1.10", tailnet))
        assertTrue(tailnet.webRules().containsAll(listOf("100.64.0.0/10", "fd7a:115c:a1e0::/48", "*.ts.net", "*.tail1234.ts.net", "casaos")))
    }

    @Test fun `a server that left the tailnet isn't looked for on the local network`() = runTest {
        val tailnet = signedIn()
        engine.status = status().replace("casaos.", "renamed.")
        tailnet.refresh()
        assertTrue(tailnet.handles("renamed"))
        assertTrue("whoever calls itself that there isn't the server", tailnet.handles("casaos"))
        tailnet.signOut()
        assertFalse(tailnet.handles("casaos"))
    }

    @Test fun `it stays signed in when Hearth starts again, and turns on with the first connection`() = runTest {
        signedIn()
        val key = engine.calls.first { it.op == "start" }.config!!.key
        assertFalse("the key is only saved encrypted", prefs.values.values.any { key in it })
        engine.calls.clear()

        val later = tailnet()
        assertEquals(TailnetPhase.On, later.state.value.phase)
        assertTrue(later.handles("casaos"))
        assertEquals("100.64.0.9", later.address)
        assertEquals(emptyList<String>(), engine.ops)
        later.proxy()
        assertEquals("with the same login", key, engine.calls.first { it.op == "start" }.config!!.key)
        later.proxy()
        assertEquals("turned on once", 1, engine.ops.count { it == "start" })
    }

    @Test fun `the device hears whether Hearth is on screen and when the network changes`() = runTest {
        val tailnet = tailnet()
        tailnet.setFront(true)
        tailnet.signIn()
        advanceTimeBy(1_000)
        assertTrue("from before it was on", engine.calls.last { it.op == "front" }.front)
        tailnet.setFront(false)
        runCurrent()
        assertFalse(engine.calls.last { it.op == "front" }.front)
        engine.calls.clear()
        phone.onChange!!()
        runCurrent()
        assertEquals(listOf("network"), engine.ops)
    }

    @Test fun `cancelling a sign-in leaves nothing behind`() = runTest {
        engine.status = status("NeedsLogin", PAGE)
        val tailnet = tailnet()
        tailnet.signIn()
        advanceTimeBy(2_000)
        tailnet.cancelSignIn()
        advanceTimeBy(2_000)
        assertEquals(TailnetState(), tailnet.state.value)
        assertEquals(emptyMap<String, String>(), prefs.values.toMap())
        assertTrue("the device goes off", "stop" in engine.ops)
        engine.calls.clear()
        advanceTimeBy(60_000)
        assertEquals("and nobody asks it anything any more", emptyList<String>(), engine.ops)
    }

    @Test fun `a sign-in nobody finishes ends by itself`() = runTest {
        engine.status = status("NeedsLogin", PAGE)
        val tailnet = tailnet()
        tailnet.signIn()
        advanceTimeBy(20 * 60_000)
        assertEquals(TailnetState(), tailnet.state.value)
    }

    @Test fun `signing out forgets the tailnet even if Tailscale can't be told`() = runTest {
        val tailnet = signedIn()
        engine.signOutError = "connecting"
        val before = phone.deleted
        assertFalse(tailnet.signOut())
        assertTrue(phone.deleted > before)
        assertEquals(emptyMap<String, String>(), prefs.values.toMap())
        assertEquals(TailnetPhase.Off, tailnet.state.value.phase)
        assertFalse(tailnet.handles("casaos"))
        assertEquals(emptyList<String>(), tailnet.addresses)

        engine.signOutError = null
        tailnet.signIn()
        advanceTimeBy(1_000)
        assertTrue(tailnet.signOut())
    }

    @Test fun `after signing out, servers on the tailnet are left alone without the Tailscale app`() = runTest {
        servers = listOf(
            "http://casaos.tail1234.ts.net", "http://100.64.0.2:8080", "http://[fd7a:115c:a1e0::2]",
            // Good away from the tailnet too, or no worse off there than before.
            "http://casaos", "http://192.168.1.10", "https://safe.tail1234.ts.net",
        )
        val guarded = listOf("casaos.tail1234.ts.net", "CasaOS.tail1234.ts.net.", "100.64.0.2", "fd7a:115c:a1e0::2")
        val tailnet = signedIn()
        guarded.forEach { assertFalse("signed in, it goes through the tailnet: $it", tailnet.isLeftBehind(it)) }
        tailnet.signOut()

        val elsewhere = InetAddress.getByAddress(byteArrayOf(10, 6, 6, 6))
        for (later in listOf(tailnet, tailnet())) {
            for (host in guarded) {
                assertTrue(host, later.isLeftBehind(host))
                val to = InetSocketAddress(InetAddress.getByAddress(host, elsewhere.address), 80)
                assertEquals(host, TailnetProblem.Off, assertThrows(TailnetException::class.java) { later.checkLeftBehind(to) }.problem)
            }
            for (host in listOf("casaos", "192.168.1.10", "safe.tail1234.ts.net", "100.64.0.3")) assertFalse(host, later.isLeftBehind(host))
        }
        val film = "http://100.64.0.2:8080/a.mp4".toHttpUrl()
        assertEquals("nor does a player get the login", TailnetProblem.Off, runCatching { tailnet.forPlayer(film, emptyMap()) }.exceptionOrNull()?.tailnetProblem)

        // The browser also opens addresses nobody saved, and the login it has for those is the page's own.
        val pages = listOf("http://100.64.0.2:8080/a", "http://100.64.0.3/", "http://[fd7a:115c:a1e0::3]:81/")
        for (page in pages + "http://photos.tail1234.ts.net/") assertTrue(page, tailnet.isLeftBehind(page.toHttpUrl()))
        for (page in pages) {
            assertEquals(page, TailnetProblem.Off, assertThrows(TailnetException::class.java) { tailnet.checkLeftBehind(page.toHttpUrl()) }.problem)
        }
        for (page in listOf("http://casaos/", "http://192.168.1.10:81/", "http://example.com/", "https://photos.tail1234.ts.net/")) {
            assertFalse(page, tailnet.isLeftBehind(page.toHttpUrl()))
            tailnet.checkLeftBehind(page.toHttpUrl())
        }

        phone.tailscaleApp = true
        tailnet.checkLeftBehind(InetSocketAddress(InetAddress.getByName("100.64.0.2"), 80))
        pages.forEach { tailnet.checkLeftBehind(it.toHttpUrl()) }
        assertEquals(film.toString(), tailnet.forPlayer(film, emptyMap()).first)
        phone.tailscaleApp = false

        servers = servers - "http://100.64.0.2:8080"
        tailnet.serversChanged()
        runCurrent()
        assertFalse("removed, and maybe added again on purpose", tailnet.isLeftBehind("100.64.0.2"))
        servers = servers + "http://100.64.0.2:8080"
        assertFalse("also for its pages", tailnet.isLeftBehind(pages.first().toHttpUrl()))
        assertTrue(tailnet.isLeftBehind("casaos.tail1234.ts.net"))
        assertFalse("also after starting again", tailnet().isLeftBehind("100.64.0.2"))

        tailnet.signIn()
        advanceTimeBy(1_000)
        assertFalse("back on the tailnet", tailnet.isLeftBehind("casaos.tail1234.ts.net"))
    }

    @Test fun `an https server can't be passed for, but the apps on it can`() = runTest {
        servers = listOf("https://casaos.tail1234.ts.net")
        val tailnet = signedIn()
        tailnet.signOut()
        for (later in listOf(tailnet, tailnet())) {
            assertFalse(later.isLeftBehind("casaos.tail1234.ts.net"))
            assertFalse(later.isLeftBehind("https://casaos.tail1234.ts.net/".toHttpUrl()))
            for (page in listOf("http://casaos.tail1234.ts.net:8080/", "http://100.64.0.2:8080/")) assertTrue(page, later.isLeftBehind(page.toHttpUrl()))
        }

        servers = emptyList()
        tailnet.serversChanged()
        runCurrent()
        assertFalse("removed", tailnet.isLeftBehind("http://casaos.tail1234.ts.net:8080/".toHttpUrl()))
    }

    @Test fun `on another tailnet, a server of the one before isn't looked for anywhere else`() = runTest {
        servers = listOf("http://casaos.tail1234.ts.net")
        val tailnet = signedIn()
        tailnet.signOut()
        engine.status = status().replace("tail1234", "tail5678")
        engine.gone = true
        tailnet.signIn()
        advanceTimeBy(1_000)
        val failure = assertThrows(TailnetException::class.java) { tailnet.dns.lookup("casaos.tail1234.ts.net") }
        assertEquals(TailnetProblem.Unknown, failure.problem)
        assertEquals("the phone's own DNS isn't even asked", 0, failure.suppressed.size)
    }

    @Test fun `a sign-in that has ended can be renewed, without becoming another device`() = runTest {
        val tailnet = signedIn()
        engine.notReady = "signed-out"
        engine.status = status("NeedsLogin")
        tailnet.refresh()
        assertTrue(tailnet.state.value.signInEnded)
        assertTrue("its servers still go through it, and say why they can't be reached", tailnet.handles("casaos"))
        assertEquals(TailnetProblem.SignedOut, assertThrows(TailnetException::class.java) { tailnet.awaitReady() }.problem)

        engine.calls.clear()
        tailnet.signIn()
        runCurrent()
        assertTrue("it asks for a page to sign in on", "signIn" in engine.ops)
        assertFalse("but doesn't start over", "start" in engine.ops)
        engine.status = status("NeedsLogin", PAGE)
        advanceTimeBy(1_500)
        assertEquals(TailnetPhase.SignIn, tailnet.state.value.phase)
        tailnet.cancelSignIn()
        runCurrent()
        assertTrue("given up, it's as before", tailnet.state.value.signInEnded)

        engine.notReady = null
        engine.status = status()
        tailnet.signIn()
        advanceTimeBy(1_500)
        assertEquals(TailnetPhase.On, tailnet.state.value.phase)
        assertNull(tailnet.state.value.problem)
    }

    @Test fun `an approval can come later`() = runTest {
        engine.status = status("NeedsMachineAuth")
        val tailnet = tailnet()
        tailnet.signIn()
        advanceTimeBy(20 * 60_000)
        assertEquals(TailnetPhase.Approval, tailnet.state.value.phase)

        engine.notReady = "approval"
        val later = tailnet()
        later.refresh()
        assertEquals("also after starting again", TailnetPhase.Approval, later.state.value.phase)
        engine.notReady = null
        engine.status = status()
        later.refresh()
        assertEquals(TailnetPhase.On, later.state.value.phase)
        assertTrue(later.handles("casaos"))
    }

    @Test fun `a login that can't be read any more asks to sign in again`() = runTest {
        signedIn()
        val key = engine.calls.first { it.op == "start" }.config!!.key
        box.works = false
        engine.calls.clear()
        val later = tailnet()
        assertEquals(TailnetProblem.State, assertThrows(TailnetException::class.java) { later.proxy() }.problem)
        assertTrue(later.state.value.signInEnded)
        later.signIn()
        advanceTimeBy(1_500)
        assertNotEquals("a new login", key, engine.calls.first { it.op == "start" }.config!!.key)
        assertNull(later.state.value.problem)
    }

    @Test fun `says why signing in didn't work`() = runTest {
        engine.startError = "other"
        val tailnet = tailnet()
        tailnet.signIn()
        runCurrent()
        assertEquals(TailnetState(problem = TailnetProblem.Other), tailnet.state.value)

        engine.startError = null
        engine.status = status("NoState")
        tailnet.signIn()
        advanceTimeBy(20_000)
        assertEquals("still trying, but it's no secret", TailnetProblem.Connecting, tailnet.state.value.problem)
        assertEquals(TailnetPhase.Starting, tailnet.state.value.phase)
    }

    @Test fun `a player that makes its own connections is pointed at the proxy`() = runTest {
        engine.port = 4567
        val tailnet = signedIn()
        val (url, headers) = tailnet.forPlayer("http://casaos:8080/v1/file?path=%2FDATA%2Fa%20b.mp4".toHttpUrl(), mapOf("Authorization" to "abc"))
        assertEquals("http://127.0.0.1:4567/v1/file?path=%2FDATA%2Fa%20b.mp4", url)
        assertEquals("abc", headers["Authorization"])
        assertEquals("http://casaos:8080", headers["Hearth-Server"])
        assertEquals(tailnet.proxy().authorization, headers["Hearth-Authorization"])
        val lan = "http://192.168.1.10/v1/file?path=%2Fa.mp4"
        assertEquals("not on the tailnet", lan to mapOf("Authorization" to "abc"), tailnet.forPlayer(lan.toHttpUrl(), mapOf("Authorization" to "abc")))
    }
}

/** Connections, with a stand-in for the proxy that leads everything to one server in the test process. */
class TailnetSocketTest {
    private val web = MockWebServer()
    private val engine = FakeEngine()
    private val connects = Collections.synchronizedList(mutableListOf<List<String>>())

    /** What the proxy answers instead of connecting. */
    @Volatile private var refusal: String? = null

    /** What it sends right behind its answer, which is the server's first word. */
    @Volatile private var greeting = ""

    private val phone = FakePhone()
    private val proxy = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val tailnet: Tailnet

    init {
        thread(isDaemon = true) {
            while (true) {
                val near = runCatching { proxy.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { near.use(::serve) }
            }
        }
        engine.port = proxy.localPort
        val saved = Prefs(Collections.synchronizedMap(mutableMapOf("signed_in" to "1", "key" to "sealed:yek", "names" to "casaos", "domain" to "tail1234.ts.net")))
        tailnet = Tailnet(saved, Box(), engine, phone, TestScope(), Dispatchers.IO) { listOf("http://100.64.0.2", "http://casaos.tail1234.ts.net") }
    }

    private fun serve(near: Socket) {
        val input = near.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(input.read().also { if (it < 0) return }.toChar())
        connects += head.lines().filter { it.isNotEmpty() }
        refusal?.let {
            near.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\nHearth-Error: $it\r\nContent-Length: 2\r\n\r\nno".toByteArray())
            return
        }
        near.getOutputStream().write("HTTP/1.1 200 Connection established\r\n\r\n$greeting".toByteArray())
        if (greeting.isNotEmpty()) return
        Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), web.port).use { far ->
            val up = thread(isDaemon = true) { runCatching { input.copyTo(far.getOutputStream()); far.shutdownOutput() } }
            runCatching { far.getInputStream().copyTo(near.getOutputStream()) }
            near.close()
            up.join()
        }
    }

    @After fun stop() {
        proxy.close()
        web.shutdown()
        SshRoute.tailnet = null
    }

    private val http = OkHttpClient.Builder().socketFactory(tailnet.sockets).dns(tailnet.dns).build()

    private fun get(url: String) = http.newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body.string() }

    @Test fun `a request to a device on the tailnet goes through the proxy`() {
        web.enqueue(MockResponse().setBody("hello"))
        assertEquals(200 to "hello", get("http://casaos/v1/users/status"))
        val request = web.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("casaos", request.getHeader("Host"))
        assertNull("its login stays on the phone", request.getHeader("Proxy-Authorization"))
        val connect = connects.single()
        assertEquals("CONNECT 100.64.0.2:80 HTTP/1.1", connect.first())
        assertTrue(connect.contains("Proxy-Authorization: " + tailnet.proxy().authorization))
        assertTrue("with OkHttp's own patience", connect.contains("Hearth-Timeout: 10000"))
    }

    @Test fun `a request to anything else doesn't`() {
        web.enqueue(MockResponse().setBody("direct"))
        assertEquals(200 to "direct", get(web.url("/").toString()))
        assertEquals(emptyList<List<String>>(), connects)
        assertEquals("the device isn't even turned on for it", emptyList<String>(), engine.ops)
    }

    @Test fun `a name of the tailnet never leads to a machine on the local network`() {
        engine.gone = true
        for (name in listOf("casaos", "casaos.tail1234.ts.net")) {
            assertEquals(name, TailnetProblem.Unknown, assertThrows(TailnetException::class.java) { tailnet.dns.lookup(name) }.problem)
        }
        assertEquals(listOf("resolve", "resolve"), engine.ops.filter { it == "resolve" })
    }

    @Test fun `signed out, no request leaves for a server on the tailnet`() {
        runBlocking { tailnet.signOut() }
        for (host in listOf("100.64.0.2", "casaos.tail1234.ts.net")) {
            val failure = runCatching { get("http://$host/v1/sys/utilization") }.exceptionOrNull()
            assertEquals(host, TailnetProblem.Off, failure?.tailnetProblem)
            SshRoute.tailnet = tailnet
            assertNotNull("SSH asks first too: $host", SshRoute.to(host))
            assertEquals(host, TailnetProblem.Off, assertThrows(TailnetException::class.java) { tailnet.connect(host, 22, 5_000) }.problem)
        }
        assertEquals(0, web.requestCount)
        assertEquals(emptyList<List<String>>(), connects)
    }

    @Test fun `nothing the server says first gets lost`() {
        greeting = "SSH-2.0-OpenSSH_9.6\r\n"
        tailnet.connect("casaos", 22, 5_000).use { socket ->
            assertEquals("SSH-2.0-OpenSSH_9.6", socket.getInputStream().bufferedReader().readLine())
            assertEquals("waits as long as it likes afterwards", 0, socket.soTimeout)
        }
        assertEquals("CONNECT casaos:22 HTTP/1.1", connects.single().first())
    }

    @Test fun `IPv6 addresses get their brackets`() {
        greeting = "x"
        tailnet.sockets.createSocket().use { it.connect(InetSocketAddress(InetAddress.getByName("fd7a:115c:a1e0::2"), 80), 5_000) }
        assertEquals("CONNECT [fd7a:115c:a1e0:0:0:0:0:2]:80 HTTP/1.1", connects.single().first())
    }

    @Test fun `failures are the ones an ordinary connection has where there is one`() {
        fun fail(code: String): Throwable {
            refusal = code
            return runCatching { tailnet.connect("casaos", 80, 5_000) }.exceptionOrNull()!!
        }
        assertTrue(fail("refused") is ConnectException)
        assertTrue(fail("timeout") is SocketTimeoutException)
        assertEquals(TailnetProblem.Offline, (fail("offline") as TailnetException).problem)
        assertEquals(TailnetProblem.Other, (fail("something new") as TailnetException).problem)
    }

    @Test fun `when the phone isn't on the tailnet, it says so and doesn't blame the server`() {
        engine.notReady = "connecting"
        val client = CasaClient(object : Credentials {
            override val baseUrl = "http://casaos"
            override val accessToken = "t"
            override val refreshToken = null
            override fun signIn(baseUrl: String, username: String, token: TokenDto) = Unit
            override fun updateTokens(token: TokenDto) = Unit
            override fun signOut() = Unit
        }, http)
        val e = assertThrows(CasaException.Network::class.java) { runBlocking { client.utilization() } }
        assertEquals(TailnetProblem.Connecting.message, e.message)
        assertEquals(TailnetProblem.Connecting, e.tailnetProblem)
        assertTrue(TailnetProblem.Connecting.onThisPhone)
        assertFalse("but this is the server's doing", TailnetProblem.Offline.onThisPhone)
        assertFalse(TailnetProblem.Timeout.onThisPhone)
    }

    @Test fun `SSH goes through it only for servers on the tailnet`() {
        assertNull(SshRoute.to("casaos"))
        SshRoute.tailnet = tailnet
        assertNotNull(SshRoute.to("casaos"))
        assertNotNull(SshRoute.to("100.64.0.2"))
        assertNull(SshRoute.to("192.168.1.10"))
    }

    @Test fun `finds the CasaOS servers on the tailnet`() = runBlocking {
        web.enqueue(MockResponse().setBody("""{"success":200,"data":{"initialized":true}}"""))
        val found = TailnetServerFinder(tailnet, http).find()!!.toList()
        assertEquals(listOf("casaos.tail1234.ts.net" to "100.64.0.2"), found.map { it.address to it.ip })
        assertTrue(found.single().onTailnet)
        assertEquals("asks no phones, nor devices that are off", 1, connects.size)
    }
}

class TailnetPartsTest {
    @Test fun `reads the proxy's answer and not a byte more`() {
        val input = ByteArrayInputStream("HTTP/1.1 200 OK\r\nA: b\r\n\r\nrest".toByteArray())
        assertEquals(200, readProxyAnswer(input).first)
        assertEquals("rest", input.readBytes().decodeToString())
        val refused = ByteArrayInputStream("HTTP/1.1 502 Bad Gateway\r\nhearth-error: refused\r\n\r\n".toByteArray())
        assertEquals(502 to TailnetProblem.Refused, readProxyAnswer(refused))
    }

    @Test fun `the device is named after the phone`() {
        assertEquals("hearth-pixel-9-pro", deviceName("Pixel 9 Pro"))
        assertEquals("hearth-sm-s921b", deviceName("SM-S921B"))
        assertEquals("hearth-2201117ty", deviceName(" 2201117TY_"))
        assertEquals("hearth", deviceName("小米"))
        assertTrue(deviceName("x".repeat(200)).length <= 63)
    }

    @Test fun `looks for servers only on devices that could be one`() {
        assertEquals(listOf("casaos"), mayBeServers(parseTailscaleStatus(status())).map { it.name })
        assertEquals(emptyList<Any>(), mayBeServers(null))
    }

    @Test fun `a download sends the page's cookies to its own server only`() {
        val cookies = PageCookies("http://casaos:8080/file".toHttpUrl(), "a=1; b=x=y;  ; c=")
        assertEquals(listOf("a" to "1", "b" to "x=y", "c" to ""), cookies.loadForRequest("http://casaos:8080/other".toHttpUrl()).map { it.name to it.value })
        assertEquals(0, cookies.loadForRequest("http://elsewhere:8080/file".toHttpUrl()).size)
        assertEquals(0, cookies.loadForRequest("http://casaos:9090/file".toHttpUrl()).size)
        assertEquals(0, PageCookies("http://casaos/".toHttpUrl(), null).loadForRequest("http://casaos/".toHttpUrl()).size)
    }

    @Test fun `Settings says how Hearth's own Tailscale is doing`() {
        val off = TailscaleState(PhoneTailscale(), ServerRoute.Tailscale)
        assertEquals(ConnectionSummary.Kind.Problem, connectionSummary("casaos", off, null).kind)
        val on = off.copy(hearth = TailnetState(TailnetPhase.On), hearthAddresses = listOf("fd7a:115c:a1e0::9", "100.64.0.9"))
        assertEquals("the phone's Tailscale doesn't matter then", ConnectionSummary.Kind.Tailscale, connectionSummary("casaos", on, null).kind)
        assertEquals("100.64.0.9", on.ownAddress)
        val ended = on.copy(hearth = TailnetState(TailnetPhase.On, problem = TailnetProblem.SignedOut))
        val summary = connectionSummary("casaos", ended, null)
        assertEquals(ConnectionSummary.Kind.Problem, summary.kind)
        assertEquals(TailnetProblem.SignedOut.messageBySignIn, summary.text)
    }
}
