package dev.hearth.casaos.data

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/** Makes sockets that go through Hearth's own Tailscale for the addresses [Tailnet.handles], and are ordinary ones for the rest. */
internal class TailnetSockets(private val tailnet: Tailnet) : SocketFactory() {
    override fun createSocket(): Socket = TailnetSocket(tailnet)

    override fun createSocket(host: String, port: Int): Socket = connected(InetSocketAddress(host, port))
    override fun createSocket(host: InetAddress, port: Int): Socket = connected(InetSocketAddress(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connected(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connected(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))

    private fun connected(to: InetSocketAddress, from: InetSocketAddress? = null): Socket = createSocket().apply {
        if (from != null) bind(from)
        connect(to)
    }
}

/**
 * A socket that decides how to connect when it's told where to. For a device on the tailnet it connects to the
 * proxy on this phone and has that open the connection; from then on it's like any socket to the device.
 */
private class TailnetSocket(private val tailnet: Tailnet) : Socket() {
    // Socket.connect(endpoint) comes here too.
    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        val to = endpoint as? InetSocketAddress
        // An address looked up by name already is the better one to go by: it's where the name led.
        val host = to?.address?.hostAddress?.substringBefore('%') ?: to?.hostString
        if (to == null || host == null || !tailnet.handles(host)) {
            if (to != null) tailnet.checkLeftBehind(to)
            super.connect(endpoint, timeout)
            return
        }
        val proxy = tailnet.proxy()
        // Apart from the connection itself, so waking up doesn't count as the server being slow.
        tailnet.awaitReady()
        super.connect(InetSocketAddress(InetAddress.getByAddress(LOOPBACK), proxy.port), LOCAL_TIMEOUT_MS)
        val readTimeout = soTimeout
        val patience = if (timeout > 0) timeout else DEFAULT_TIMEOUT_MS
        // The proxy keeps the time; this only ends the wait should it not answer at all.
        soTimeout = patience + LOCAL_TIMEOUT_MS
        val target = if (':' in host) "[$host]:${to.port}" else "$host:${to.port}"
        getOutputStream().write(
            ("CONNECT $target HTTP/1.1\r\nHost: $target\r\nProxy-Authorization: ${proxy.authorization}\r\n" +
                "Hearth-Timeout: $patience\r\n\r\n").toByteArray(Charsets.US_ASCII),
        )
        val (status, problem) = readProxyAnswer(getInputStream())
        if (status != 200) throw connectionError(problem)
        soTimeout = readTimeout
    }

    private companion object {
        val LOOPBACK = byteArrayOf(127, 0, 0, 1)
        const val LOCAL_TIMEOUT_MS = 5_000
        const val DEFAULT_TIMEOUT_MS = 30_000
    }
}

/** As the exception an ordinary socket throws where there is one, which the callers have their own words for. */
private fun connectionError(problem: TailnetProblem): IOException = when (problem) {
    TailnetProblem.Refused -> ConnectException(problem.message)
    TailnetProblem.Timeout -> SocketTimeoutException(problem.message)
    else -> TailnetException(problem)
}

/**
 * Reads the proxy's answer to a CONNECT: its HTTP status, and what went wrong if it isn't 200. It reads byte
 * by byte so as not to take anything after the empty line, which already comes from the server.
 */
internal fun readProxyAnswer(input: InputStream): Pair<Int, TailnetProblem> {
    val head = StringBuilder()
    while (!head.endsWith("\r\n\r\n")) {
        val b = input.read()
        if (b < 0) throw EOFException("The connection to Tailscale closed")
        head.append(b.toChar())
        if (head.length > 8 * 1024) throw IOException("Unexpected answer from Tailscale")
    }
    val lines = head.lines()
    val status = lines.first().split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Unexpected answer from Tailscale")
    val code = lines.firstOrNull { it.startsWith("Hearth-Error:", ignoreCase = true) }?.substringAfter(':')?.trim().orEmpty()
    return status to TailnetProblem.of(code)
}
