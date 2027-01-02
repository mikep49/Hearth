package dev.hearth.casaos.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.Base64
import javax.net.SocketFactory

/** How Hearth's own Tailscale is doing, for the screens that show it. */
data class TailnetState(
    val phase: TailnetPhase = TailnetPhase.Off,
    /** The page to sign in to Tailscale on, during [TailnetPhase.SignIn]. */
    val signInUrl: String? = null,
    /** What the device last said of itself and the tailnet, once it's been on since Hearth started. */
    val status: TailscaleStatus? = null,
    /** What went wrong the last time, if it did. */
    val problem: TailnetProblem? = null,
) {
    /** Signed in once, but it takes signing in again to get back on the tailnet. */
    val signInEnded: Boolean get() = phase == TailnetPhase.On && (problem == TailnetProblem.SignedOut || problem == TailnetProblem.State)
}

enum class TailnetPhase {
    /** Hearth isn't signed in to Tailscale, and connects like any other app. */
    Off,

    /** Asking Tailscale for a page to sign in on. */
    Starting,

    /** Waiting for the user to sign in on [TailnetState.signInUrl], the first time or after the sign-in ran out. */
    SignIn,

    /** Signed in, on a tailnet where an admin has to approve each new device. */
    Approval,

    /** Signed in. The device connects when something needs it. */
    On,
}

/** The proxy on this phone that leads to the tailnet, and its login, which only Hearth knows. */
internal data class TailnetProxy(val port: Int, val user: String, val token: String, val realm: String) {
    val authorization: String get() = "Basic " + Base64.getEncoder().encodeToString("$user:$token".toByteArray())

    override fun toString() = "TailnetProxy($port)" // never the token, if this is ever logged
}

/** What [Tailnet] needs from the phone. */
internal interface TailnetPhone {
    fun config(key: String): TailnetConfig
    fun network(): PhoneNetwork

    /** Calls [onChange] whenever [network] may have changed, from now on. */
    fun watchNetwork(onChange: () -> Unit)

    /** Deletes the device's login from the phone. */
    fun deleteLogin()

    /** Whether Hearth's ordinary connections to [address] go over a tailnet, which the Tailscale app then takes care of. */
    fun leadsToTailnet(address: InetAddress): Boolean
}

/**
 * Hearth as a device of its own on the user's tailnet, so it reaches the server through Tailscale without the
 * Tailscale app. There's no VPN: Hearth's own connections to addresses on the tailnet go through the device,
 * and nothing else does, in Hearth or in other apps.
 *
 * The device is off until something in Hearth needs it. It stays connected while Hearth is on screen or a
 * connection is open, and a few seconds after that it lets go, until the next connection.
 */
class Tailnet internal constructor(
    private val prefs: KeyValueStore,
    private val box: Secrets,
    private val engine: TailnetEngine,
    private val phone: TailnetPhone,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** The addresses of the saved servers, such as `http://casaos.tail1234.ts.net`. */
    private val servers: () -> List<String> = { emptyList() },
) {
    private val _state = MutableStateFlow(TailnetState(if (prefs.get(KEY_SIGNED_IN) != null) TailnetPhase.On else TailnetPhase.Off))
    val state: StateFlow<TailnetState> = _state.asStateFlow()

    private val _signedIn = MutableStateFlow(_state.value.phase == TailnetPhase.On)

    /** Whether Hearth has a place on a tailnet, connected right now or not. */
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val _signInPage = MutableSharedFlow<String>(extraBufferCapacity = 1)

    /** The page for a sign-in the user just started, once there is one, to open in a browser. */
    val signInPage: SharedFlow<String> = _signInPage.asSharedFlow()

    private val _finished = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** A sign-in the user started just worked. */
    val signInFinished: SharedFlow<Unit> = _finished.asSharedFlow()

    /** The names that devices on the tailnet have or had since Hearth signed in, and the tailnet's own. */
    @Volatile private var names: Set<String> = prefs.get(KEY_NAMES).orEmpty().lines().filter { it.isNotEmpty() }.toSet()
    @Volatile private var domain: String? = prefs.get(KEY_DOMAIN)

    @Volatile private var ownAddresses: List<String> = prefs.get(KEY_ADDRESSES).orEmpty().lines().filter { it.isNotEmpty() }

    /**
     * The saved servers Hearth reached through its Tailscale until it signed out, by name or address. Away from the
     * tailnet, whoever runs the network the phone is on decides where those lead. So they're left alone unless the
     * Tailscale app takes Hearth there: the login to the server goes with every request, unencrypted over plain http.
     *
     * One with an https address is in here with "https://" in front. Another machine can't pass for that server, but
     * it can for the apps on it that are on plain http.
     */
    @Volatile private var leftBehind: Set<String> = prefs.get(KEY_LEFT).orEmpty().lines().filter { it.isNotEmpty() }.toSet()

    /** Hearth's own addresses on the tailnet, known from the last time it was connected. Empty when signed out. */
    val addresses: List<String> get() = ownAddresses

    /** The one of them people type. */
    val address: String? get() = ownAddresses.firstOrNull { ':' !in it } ?: ownAddresses.firstOrNull()

    private val lock = Any()
    private var proxy: TailnetProxy? = null // guarded by lock
    private var watching = false // guarded by lock
    @Volatile private var front = false
    @Volatile private var signingIn: Job? = null

    /** One at a time, so the device hears about changes in the order they happened. */
    private val inOrder = io.limitedParallelism(1)

    // region connections

    /**
     * Whether connections to [host] go through Hearth's own Tailscale: it's signed in, and that's an address
     * or the name of a device on the tailnet.
     */
    fun handles(host: String): Boolean {
        if (!_signedIn.value) return false
        val name = plain(host)
        return isTailscaleAddress(name) || name.endsWith(".ts.net") || name in names || domain?.let { name.endsWith(".$it") } == true
    }

    /** Opens the sockets of Hearth's HTTP clients. Connections [handles] says no to are ordinary ones. */
    val sockets: SocketFactory = TailnetSockets(this)

    /** Looks names up, on the tailnet first if [handles] says so. */
    val dns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (handles(hostname)) return lookUp(hostname)
            try {
                return Dns.SYSTEM.lookup(hostname)
            } catch (e: UnknownHostException) {
                throw if (isLeftBehind(hostname)) notOnTailnet() else e
            }
        }
    }

    /**
     * Whether [host] is a name only this tailnet may give a meaning to. Any machine on the network the phone is on
     * could call itself "casaos", so once no device on the tailnet does, it leads nowhere rather than there.
     */
    private fun isOwnName(host: String): Boolean {
        val name = host.lowercase().trimEnd('.')
        return '.' !in name || domain?.let { name.endsWith(".$it") } == true
    }

    private fun lookUp(name: String): List<InetAddress> {
        proxy()
        awaitReady()
        val answer = engine.call(TailnetRequest("resolve", host = name, timeoutMs = WAKE_MS))
        // A server of the tailnet Hearth was on before this one isn't looked for elsewhere either, just as while signed out.
        if (answer.error?.code == "unknown" && !isOwnName(name) && plain(name) !in leftBehind) {
            // A site on someone else's tailnet, which they published with Tailscale Funnel.
            return try {
                Dns.SYSTEM.lookup(name)
            } catch (e: UnknownHostException) {
                throw TailnetException(TailnetProblem.Unknown).apply { addSuppressed(e) }
            }
        }
        // Every device has an IPv4 and an IPv6 address, and both lead the same way, so one will do.
        return answer.orThrow().ips.take(1).map { InetAddress.getByAddress(name, InetAddress.getByName(it).address) }
    }

    /** [host] the one way it's compared here: a name in lower case, or an address without brackets and written as Java does. */
    private fun plain(host: String): String {
        val name = host.lowercase().removePrefix("[").removeSuffix("]").trimEnd('.')
        return if (':' in name) runCatching { InetAddress.getByName(name).hostAddress?.substringBefore('%') }.getOrNull() ?: name else name
    }

    /** Whether [host] is a server that Hearth only connects to over a tailnet, and has no way to by itself now. */
    fun isLeftBehind(host: String): Boolean = plain(host) in leftBehind && !handles(host)

    /** Throws if [host] is [left behind][isLeftBehind] and the Tailscale app doesn't lead there either. Blocking. */
    internal fun checkLeftBehind(host: String) {
        if (isLeftBehind(host)) dns.lookup(host).forEach { checkLeftBehind(InetSocketAddress(it, 0)) }
    }

    /** The same for a connection about to be opened, where a name has been looked up already. */
    internal fun checkLeftBehind(to: InetSocketAddress) {
        if (isLeftBehind(to.hostString) && to.address?.let(phone::leadsToTailnet) != true) throw notOnTailnet()
    }

    /**
     * Whether the page at [url] is [left behind][isLeftBehind]: it's on such a server, or has a name or address of its
     * own on the tailnet. The browser sends the page's own login there, and what answers would pass for the app.
     */
    fun isLeftBehind(url: HttpUrl): Boolean {
        if (isLeftBehind(url.host)) return true
        val host = plain(url.host)
        if (url.isHttps || leftBehind.isEmpty() || handles(host) || !(isTailscaleAddress(host) || host.endsWith(".ts.net"))) return false
        return HTTPS + host in leftBehind || servers().none { it.toHttpUrlOrNull()?.host?.let(::plain) == host }
    }

    /** Throws if the page at [url] is [left behind][isLeftBehind] and the Tailscale app doesn't lead there either. Blocking. */
    internal fun checkLeftBehind(url: HttpUrl) {
        if (!isLeftBehind(url)) return
        val found = runCatching { dns.lookup(url.host) }.getOrDefault(emptyList())
        if (found.isEmpty() || !found.all(phone::leadsToTailnet)) throw notOnTailnet()
    }

    private fun notOnTailnet() = TailnetException(if (_signedIn.value) TailnetProblem.Unknown else TailnetProblem.Off)

    /** Call when the saved servers change. A removed one isn't left behind any more: whoever adds it again knows where its address leads. */
    fun serversChanged() {
        if (leftBehind.isEmpty()) return
        scope.launch(io) {
            val saved = servers().mapNotNull(::asLeftBehind).toSet()
            synchronized(lock) { leaveBehind(leftBehind intersect saved) }
        }
    }

    private fun leaveBehind(servers: Set<String>) {
        if (servers == leftBehind) return
        leftBehind = servers
        prefs.edit(mapOf(KEY_LEFT to servers.joinToString("\n").ifEmpty { null }))
    }

    /** Whether the address of [server] only means something on the tailnet. A name such as "casaos" can be one on the local network as well. */
    private fun isOnlyOnTailnet(server: String): Boolean {
        val host = plain(server.toHttpUrlOrNull()?.host ?: return false)
        return handles(host) && (isIpAddress(host) || '.' in host)
    }

    /** [server] the way [leftBehind] has it. */
    private fun asLeftBehind(server: String): String? =
        server.toHttpUrlOrNull()?.let { if (it.isHttps) HTTPS + plain(it.host) else plain(it.host) }

    /** Opens a connection to [port] on [host], a device on the tailnet by name or address. Blocking. */
    fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        val socket = sockets.createSocket()
        try {
            // One that's left behind is looked up first, to see whether the Tailscale app leads there.
            val to = if (isLeftBehind(host)) InetSocketAddress(dns.lookup(host).first(), port) else InetSocketAddress.createUnresolved(host, port)
            socket.connect(to, timeoutMs)
        } catch (e: Throwable) {
            runCatching { socket.close() }
            throw e
        }
        return socket
    }

    /** Waits for the device to connect to the tailnet, if it isn't. Blocking. */
    internal fun awaitReady() {
        val error = engine.call(TailnetRequest("ready", timeoutMs = WAKE_MS)).error
        if (error == null) {
            if (_state.value.phase == TailnetPhase.On) _state.update { if (it.phase == TailnetPhase.On) it.copy(problem = null) else it }
            return
        }
        val problem = TailnetProblem.of(error.code)
        // So Settings says so too, and offers to sign in again.
        if (problem == TailnetProblem.SignedOut) _state.update { if (it.phase == TailnetPhase.On) it.copy(problem = problem) else it }
        throw TailnetException(problem, error.message)
    }

    /** Turns the device on if it isn't, and returns the way to it. Blocking, and not quick the first time. */
    internal fun proxy(): TailnetProxy = synchronized(lock) {
        proxy?.let { return it }
        if (!_signedIn.value) throw TailnetException(TailnetProblem.Off)
        val key = prefs.get(KEY_KEY)?.let(box::decrypt)
        try {
            if (key == null) throw TailnetException(TailnetProblem.State)
            turnOn(key)
        } catch (e: TailnetException) {
            if (e.problem == TailnetProblem.State) _state.value = _state.value.copy(problem = e.problem)
            throw e
        }
    }

    /** Call with [lock]. */
    private fun turnOn(key: String): TailnetProxy {
        // Before it starts, or it would find no network at all.
        engine.call(TailnetRequest("network", network = phone.network())).orThrow()
        val answer = engine.call(TailnetRequest("start", config = phone.config(key))).orThrow()
        engine.call(TailnetRequest("front", front = front))
        if (!watching) {
            watching = true
            phone.watchNetwork(::networkChanged)
        }
        return TailnetProxy(answer.port, answer.user, answer.token, answer.realm).also { proxy = it }
    }

    private val isOn: Boolean get() = synchronized(lock) { proxy != null }

    private fun networkChanged() {
        scope.launch(inOrder) {
            if (isOn) runCatching { engine.call(TailnetRequest("network", network = phone.network())) }
        }
    }

    /** Whether Hearth is on screen. In the background the device disconnects once nothing uses it. */
    fun setFront(front: Boolean) {
        this.front = front
        scope.launch(inOrder) {
            if (isOn) runCatching { engine.call(TailnetRequest("front", front = this@Tailnet.front)) }
        }
    }

    // endregion

    // region signing in and out

    /**
     * Signs in to Tailscale, for the first time or again. [state] follows along: once it has a
     * [TailnetState.signInUrl], the user signs in there in a browser.
     */
    fun signIn() {
        if (signingIn?.isActive == true) return
        _state.value = TailnetState(TailnetPhase.Starting, status = _state.value.status)
        signingIn = scope.launch(io) {
            try {
                start()
                followSignIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val problem = (e as? TailnetException)?.problem ?: TailnetProblem.Other
                _state.value = TailnetState(if (_signedIn.value) TailnetPhase.On else TailnetPhase.Off, problem = problem)
            }
        }
    }

    private fun start() = synchronized(lock) {
        if (proxy != null) {
            // On since before its sign-in ended, and maybe resting.
            engine.call(TailnetRequest("signIn")).orThrow()
            return@synchronized
        }
        val saved = prefs.get(KEY_KEY)?.let(box::decrypt)
        // Anything left of an earlier login goes, unless this is that login signing in again.
        if (saved != null && _signedIn.value) {
            try {
                turnOn(saved)
                return@synchronized
            } catch (e: TailnetException) {
                if (e.problem != TailnetProblem.State) throw e
            }
        }
        phone.deleteLogin()
        val key = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes).let { Base64.getEncoder().encodeToString(it) }
        prefs.edit(mapOf(KEY_KEY to box.encrypt(key)))
        turnOn(key)
    }

    /** Opens the page to sign in on again, for someone who closed it too early. */
    fun openSignInPage() {
        _state.value.signInUrl?.let(_signInPage::tryEmit)
    }

    private suspend fun followSignIn() {
        var waited = 0L
        var asked = -ASK_AGAIN_MS
        while (true) {
            val answer = engine.call(TailnetRequest("status")).orThrow()
            val status = answer.status?.let { parseTailscaleStatus(it.toString()) }
            when (status?.backend) {
                TailscaleBackend.Running -> {
                    connected(status)
                    _finished.tryEmit(Unit)
                    return
                }
                TailscaleBackend.NeedsMachineAuth -> {
                    // It's on the tailnet's list now, so it's remembered even if the approval takes days.
                    setSignedIn()
                    _state.value = TailnetState(TailnetPhase.Approval, status = status)
                }
                else -> {
                    val url = answer.signInUrl
                    // A new device asks for the page by itself, one that was signed in before has to be told to.
                    if (url == null && status?.backend == TailscaleBackend.NeedsLogin && waited >= ASK_AFTER_MS && waited - asked >= ASK_AGAIN_MS) {
                        asked = waited
                        engine.call(TailnetRequest("signIn")).orThrow()
                    }
                    if (url != null && url != _state.value.signInUrl) _signInPage.tryEmit(url)
                    _state.value = when {
                        url != null -> TailnetState(TailnetPhase.SignIn, signInUrl = url, status = status)
                        // Still trying, but by now the user should know why nothing happens.
                        else -> TailnetState(TailnetPhase.Starting, status = status, problem = TailnetProblem.Connecting.takeIf { waited >= SLOW_MS })
                    }
                }
            }
            delay(POLL_MS)
            waited += POLL_MS
            if (waited >= GIVE_UP_MS) {
                // Nobody is going to finish this one. A device that waits for approval keeps its place.
                if (_state.value.phase != TailnetPhase.Approval) cancelSignIn()
                return
            }
        }
    }

    /** Gives up a sign-in that isn't finished. A device that was signed in before keeps its place on the tailnet. */
    fun cancelSignIn() {
        val job = signingIn ?: return
        signingIn = null
        scope.launch(io) {
            job.cancelAndJoin()
            if (_signedIn.value) {
                _state.value = TailnetState(TailnetPhase.On, problem = TailnetProblem.SignedOut)
            } else {
                runCatching { engine.call(TailnetRequest("signOut", timeoutMs = SIGN_OUT_MS)) }
                synchronized(lock) { forget(problem = null) }
            }
        }
    }

    /**
     * Takes Hearth off the tailnet and deletes its login. False if Tailscale couldn't be told, for example
     * without internet: then the device stays listed in Tailscale's admin console until it's removed there.
     */
    suspend fun signOut(): Boolean = withContext(io) {
        signingIn?.cancelAndJoin()
        signingIn = null
        val told = runCatching {
            proxy() // it has to be on to tell Tailscale
            engine.call(TailnetRequest("signOut", timeoutMs = SIGN_OUT_MS)).orThrow()
        }.isSuccess
        synchronized(lock) { forget(problem = null) }
        told
    }

    /** Call with [lock]. */
    private fun forget(problem: TailnetProblem?) {
        if (_signedIn.value) leaveBehind(servers().filter(::isOnlyOnTailnet).mapNotNull(::asLeftBehind).toSet())
        runCatching { engine.call(TailnetRequest("stop")) }
        proxy = null
        phone.deleteLogin()
        prefs.edit(listOf(KEY_SIGNED_IN, KEY_KEY, KEY_NAMES, KEY_DOMAIN, KEY_ADDRESSES).associateWith { null })
        names = emptySet()
        domain = null
        ownAddresses = emptyList()
        _signedIn.value = false
        _state.value = TailnetState(TailnetPhase.Off, problem = problem)
    }

    private fun setSignedIn() {
        if (_signedIn.value) return
        prefs.edit(mapOf(KEY_SIGNED_IN to "1"))
        _signedIn.value = true
    }

    // endregion

    /**
     * Connects if need be and reads how the device and the tailnet are doing into [state], for as long as a
     * screen shows it. Does nothing while signed out or signing in.
     */
    suspend fun refresh() = withContext(io) {
        if (!_signedIn.value || signingIn?.isActive == true) return@withContext
        try {
            proxy()
            val problem = engine.call(TailnetRequest("ready", timeoutMs = WAKE_MS)).error?.let { TailnetProblem.of(it.code) }
            val answer = engine.call(TailnetRequest("status")).orThrow()
            val status = answer.status?.let { parseTailscaleStatus(it.toString()) } ?: throw TailnetException(TailnetProblem.Other)
            synchronized(lock) {
                // Signed out, or signing in again, while this was being read.
                if (signingIn?.isActive == true || !_signedIn.value) return@withContext
                if (status.backend == TailscaleBackend.Running) {
                    connected(status)
                } else {
                    val phase = if (problem == TailnetProblem.Approval) TailnetPhase.Approval else TailnetPhase.On
                    _state.value = TailnetState(phase, status = status, problem = problem)
                }
            }
        } catch (e: TailnetException) {
            if (_signedIn.value) _state.value = _state.value.copy(problem = e.problem)
        }
    }

    /** Takes down what [status] says, for [handles] to go by when Hearth starts again. */
    private fun connected(status: TailscaleStatus) {
        val devices = status.peers.mapNotNull { it.dnsName?.lowercase() }
        // Names stay even after their device is gone: see [isOwnName].
        names += devices.filter { !it.endsWith(".mullvad.ts.net") }.map { it.substringBefore('.') }
        domain = (status.self?.dnsName ?: devices.firstOrNull())?.lowercase()?.substringAfter('.', "")?.ifEmpty { null }
        ownAddresses = status.self?.addresses.orEmpty()
        prefs.edit(
            mapOf(
                KEY_NAMES to names.joinToString("\n"),
                KEY_DOMAIN to domain,
                KEY_ADDRESSES to ownAddresses.joinToString("\n"),
            ),
        )
        setSignedIn()
        _state.value = TailnetState(TailnetPhase.On, status = status)
    }

    /** What the in-app browser should fetch through [proxy], written the way Chromium matches addresses. */
    internal fun webRules(): List<String> =
        listOf("100.64.0.0/10", "fd7a:115c:a1e0::/48", "*.ts.net") + listOfNotNull(domain?.let { "*.$it" }) + names + domains

    /**
     * The address and headers that get [url] to a player that makes its own connections, as Android's does: it
     * asks the proxy, which fetches from the server. [url] and [headers] themselves when that's not needed.
     */
    suspend fun forPlayer(url: HttpUrl, headers: Map<String, String>): Pair<String, Map<String, String>> = withContext(io) {
        if (!reaches(url.host)) {
            checkLeftBehind(url.host)
            return@withContext url.toString() to headers
        }
        val proxy = proxy()
        val server = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')
        url.newBuilder().scheme("http").host("127.0.0.1").port(proxy.port).build().toString() to
            headers + mapOf("Hearth-Server" to server, "Hearth-Authorization" to proxy.authorization)
    }

    /** The user's own domains that turned out to lead to an address on the tailnet. */
    private val domains = ConcurrentHashMap.newKeySet<String>()

    /** [handles], looking [host] up too: a domain of the user's own can lead to an address on the tailnet. Blocking. */
    fun reaches(host: String): Boolean {
        if (handles(host)) return true
        if (!_signedIn.value || isIpAddress(host)) return false
        val here = runCatching { Dns.SYSTEM.lookup(host).any { it.hostAddress?.let(::isTailscaleAddress) == true } }.getOrDefault(false)
        if (here) domains += host else domains -= host
        return here
    }

    /** What [reaches] said of [host] the last time, without looking it up. */
    fun reachedBefore(host: String): Boolean = handles(host) || _signedIn.value && host in domains

    private companion object {
        const val KEY_SIGNED_IN = "signed_in"
        const val KEY_KEY = "key"
        const val KEY_NAMES = "names"
        const val KEY_DOMAIN = "domain"
        const val KEY_ADDRESSES = "addresses"
        const val KEY_LEFT = "left"
        const val HTTPS = "https://"
        const val KEY_BYTES = 32

        /** How long connecting to the tailnet may take, which is 1 to 3 seconds as a rule. */
        const val WAKE_MS = 15_000
        const val SIGN_OUT_MS = 8_000
        const val POLL_MS = 1_000L
        const val SLOW_MS = 15_000L
        const val GIVE_UP_MS = 15 * 60 * 1_000L
        const val ASK_AFTER_MS = 2_000L
        const val ASK_AGAIN_MS = 15_000L
    }
}
