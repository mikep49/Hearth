package dev.hearth.casaos.data

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/** Trusted SSH host keys, keyed by [HostKeyInfo.id] ("host:port"). Values are the base64 key blob. */
interface HostKeyStore {
    fun hostKey(id: String): String?
    fun trust(id: String, keyBase64: String)
}

/** A host key as the server presented it, ready to show the user. */
data class HostKeyInfo(val id: String, val type: String, val fingerprint: String, val keyBase64: String) {
    companion object {
        fun of(id: String, key: ByteArray) = HostKeyInfo(
            id = id,
            type = publicKeyType(key),
            fingerprint = publicKeyFingerprint(key),
            keyBase64 = Base64.getEncoder().encodeToString(key),
        )
    }
}

/** A public key's fingerprint as `ssh-keygen -lf` prints it, so the user can compare the two. */
internal fun publicKeyFingerprint(key: ByteArray): String =
    "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

/** A public key blob starts with its algorithm name as an SSH string (uint32 length + bytes). */
internal fun publicKeyType(key: ByteArray): String {
    if (key.size < 4) return "unknown"
    val len = ((key[0].toInt() and 0xff) shl 24) or ((key[1].toInt() and 0xff) shl 16) or
        ((key[2].toInt() and 0xff) shl 8) or (key[3].toInt() and 0xff)
    if (len <= 0 || len > key.size - 4 || len > 64) return "unknown"
    return String(key, 4, len, Charsets.US_ASCII)
}

/** How the user proves who they are to the SSH server. */
sealed interface SshAuth {
    data class Password(val password: String) : SshAuth {
        override fun toString() = "Password" // never the password itself, if this is ever logged
    }

    data class Key(val key: SshKey) : SshAuth
}

sealed class SshException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** First connection to this server: the user has to confirm the fingerprint. */
    class UnknownHost(val key: HostKeyInfo) : SshException("This server hasn't been verified yet")

    /** The server's key differs from the one trusted before: either it was reinstalled or someone is intercepting. */
    class HostKeyChanged(val key: HostKeyInfo) : SshException("The server's identity has changed")
    class Auth(message: String) : SshException(message)
    class Network(message: String, cause: Throwable? = null) : SshException(message, cause)
}

fun hostKeyId(host: String, port: Int) = "$host:$port"

/**
 * Trust on first use, like OpenSSH's known_hosts: an unknown key is rejected until the user accepts it,
 * and a key that differs from the stored one is always rejected.
 */
internal class TofuHostKeys(private val id: String, private val store: HostKeyStore) : HostKeyRepository {
    @Volatile var presented: HostKeyInfo? = null
        private set
    @Volatile var lastResult: Int = -1
        private set

    override fun check(host: String?, key: ByteArray): Int {
        val info = HostKeyInfo.of(id, key)
        presented = info
        val known = store.hostKey(id)
        lastResult = when {
            known == null -> HostKeyRepository.NOT_INCLUDED
            known == info.keyBase64 -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
        return lastResult
    }

    // Returning the trusted key lets JSch negotiate that key's algorithm, so the same key is presented each time.
    override fun getHostKey(host: String?, type: String?): Array<HostKey> {
        val known = store.hostKey(id) ?: return emptyArray()
        return runCatching { arrayOf(HostKey(host ?: id, Base64.getDecoder().decode(known))) }.getOrElse { emptyArray() }
    }

    override fun getHostKey(): Array<HostKey> = getHostKey(null, null)
    override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit // keys are trusted only when the user accepts them
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID() = "hearth"
}

/** An interactive shell on the server with a pseudo-terminal attached. Construct before connecting [channel]. */
class SshShell private constructor(private val session: Session, private val channel: ChannelShell) : Closeable {
    // JSch requires the streams to be taken before the channel connects.
    private val input: InputStream = channel.inputStream
    private val output: OutputStream = channel.outputStream

    val isOpen: Boolean get() = session.isConnected && !channel.isClosed

    /** Blocking: call off the main thread. Returns -1 once the shell exits. */
    fun read(buffer: ByteArray): Int = input.read(buffer)

    /** Blocking: call off the main thread. */
    fun write(bytes: ByteArray) {
        output.write(bytes)
        output.flush()
    }

    /** Blocking: call off the main thread. */
    fun resize(columns: Int, rows: Int, widthPx: Int, heightPx: Int) = channel.setPtySize(columns, rows, widthPx, heightPx)

    override fun close() {
        channel.disconnect()
        session.disconnect()
    }

    companion object {
        /**
         * Signs in and opens a shell. Throws [SshException]: [SshException.UnknownHost] and
         * [SshException.HostKeyChanged] carry the presented key so the caller can ask the user and retry.
         */
        suspend fun open(
            host: String,
            port: Int,
            username: String,
            auth: SshAuth,
            hostKeys: HostKeyStore,
            columns: Int,
            rows: Int,
        ): SshShell = connectSession(host, port, username, auth, hostKeys) { session ->
            val channel = session.openChannel("shell") as ChannelShell
            channel.setPtyType("xterm-256color", columns, rows, 0, 0)
            val shell = SshShell(session, channel)
            channel.connect(TIMEOUT_MS)
            shell
        }
    }
}

/**
 * A signed-in connection that runs one command at a time without a terminal, for reading things off the
 * server in the background. Reuse it between commands; each one opens a new channel on the same login.
 */
class SshRunner private constructor(private val session: Session) : Closeable {
    val isOpen: Boolean get() = session.isConnected

    /** What a command printed and how it exited. */
    data class Result(val exitCode: Int, val stdout: String, val stderr: String)

    /** Runs [command] and waits for it to finish. [stdin] is written to the command's input, then closed. */
    suspend fun run(command: String, stdin: String? = null): Result = withContext(Dispatchers.IO) {
        val channel = try {
            session.openChannel("exec") as ChannelExec
        } catch (e: JSchException) {
            throw SshException.Network(e.message ?: "Connection lost", e)
        }
        val cancel = currentCoroutineContext().job.invokeOnCompletion { if (it != null) channel.disconnect() }
        try {
            channel.setCommand(command)
            val out = channel.inputStream
            val err = channel.errStream
            val input = channel.outputStream
            channel.connect(TIMEOUT_MS)
            if (stdin != null) input.write(stdin.toByteArray(Charsets.UTF_8))
            input.close()
            // Drain stderr alongside stdout so a chatty command can't fill one pipe and stall.
            var stderr = ""
            val errReader = Thread { stderr = err.readBytes().toString(Charsets.UTF_8) }.apply { start() }
            val stdout = out.readBytes().toString(Charsets.UTF_8)
            errReader.join()
            while (!channel.isClosed) Thread.sleep(10) // the exit status arrives just after the output ends
            Result(channel.exitStatus, stdout, stderr)
        } catch (e: JSchException) {
            throw SshException.Network(e.message ?: "Connection lost", e)
        } catch (e: IOException) {
            throw SshException.Network(e.message ?: "Connection lost", e)
        } finally {
            cancel.dispose()
            channel.disconnect()
        }
    }

    override fun close() = session.disconnect()

    companion object {
        /** Signs in. Throws [SshException] like [SshShell.open]. */
        suspend fun open(host: String, port: Int, username: String, auth: SshAuth, hostKeys: HostKeyStore): SshRunner =
            connectSession(host, port, username, auth, hostKeys) { SshRunner(it) }
    }
}

private const val TIMEOUT_MS = 12_000

/**
 * Opens SSH connections through Hearth's own Tailscale to the servers it [Tailnet.handles], and none to those that are
 * [left behind][Tailnet.isLeftBehind].
 */
internal object SshRoute {
    /** Set when the app starts. Without it, every connection is a direct one. */
    @Volatile var tailnet: Tailnet? = null

    /** How to open the connection to [host], or null for JSch's own way, straight from the phone. */
    fun to(host: String): SocketFactory? = tailnet?.takeIf { it.handles(host) || it.isLeftBehind(host) }?.let(::ThroughTailnet)

    private class ThroughTailnet(private val tailnet: Tailnet) : SocketFactory {
        override fun createSocket(host: String, port: Int): Socket = tailnet.connect(host, port, TIMEOUT_MS)
        override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
        override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
    }
}

/** Signs in, then hands the session to [setUp]. The session is closed if either step fails. */
private suspend fun <T> connectSession(
    host: String,
    port: Int,
    username: String,
    auth: SshAuth,
    hostKeys: HostKeyStore,
    setUp: (Session) -> T,
): T = withContext(Dispatchers.IO) {
    val keys = TofuHostKeys(hostKeyId(host, port), hostKeys)
    val jsch = JSch().apply { hostKeyRepository = keys }
    if (auth is SshAuth.Key) {
        try {
            jsch.addIdentity("hearth", auth.key.privateKey.toByteArray(), null, auth.key.passphrase?.toByteArray())
        } catch (e: JSchException) {
            throw SshException.Auth("Hearth couldn't read the saved SSH key. Remove it and add it again.")
        }
    }
    val session = try {
        jsch.getSession(username, host, port)
    } catch (e: JSchException) {
        throw SshException.Network(e.message ?: "Invalid address", e)
    }
    session.setConfig("StrictHostKeyChecking", "yes")
    when (auth) {
        is SshAuth.Password -> {
            session.setPassword(auth.password)
            session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        }
        // Only the key: falling back to asking for a password would hide that the key was refused.
        is SshAuth.Key -> session.setConfig("PreferredAuthentications", "publickey")
    }
    SshRoute.to(host)?.let(session::setSocketFactory)
    session.serverAliveInterval = 30_000 // keeps NAT/Wi-Fi idle timeouts from silently dropping the connection
    // JSch's connect blocks and ignores interruption, so cancelling the caller has to close the socket.
    val cancel = currentCoroutineContext().job.invokeOnCompletion { if (it != null) session.disconnect() }
    try {
        session.connect(TIMEOUT_MS)
        setUp(session)
    } catch (e: Throwable) {
        session.disconnect()
        throw if (e is JSchException) mapError(e, keys, auth) else e
    } finally {
        cancel.dispose()
    }
}

private fun mapError(e: JSchException, keys: TofuHostKeys, auth: SshAuth): SshException {
    val presented = keys.presented
    if (presented != null && keys.lastResult == HostKeyRepository.NOT_INCLUDED) return SshException.UnknownHost(presented)
    if (presented != null && keys.lastResult == HostKeyRepository.CHANGED) return SshException.HostKeyChanged(presented)
    val msg = e.message.orEmpty()
    if (msg.startsWith("Auth") || msg.startsWith("USERAUTH")) {
        return SshException.Auth(
            when (auth) {
                is SshAuth.Password -> "Wrong username or password. If the server only takes keys, sign in with an SSH key instead."
                is SshAuth.Key -> "The server didn't accept this key. Check the username, and that the key's public half is in ~/.ssh/authorized_keys on the server."
            },
        )
    }
    return SshException.Network(
        when (val cause = e.cause) {
            is TailnetException -> cause.message.orEmpty()
            is java.net.UnknownHostException -> "Couldn't find that server on the network"
            is java.net.ConnectException -> "Couldn't connect. Is SSH enabled on the server, and is the port right?"
            is java.net.SocketTimeoutException -> "The server took too long to respond"
            else -> if ("timeout" in msg) "The server took too long to respond" else msg.ifBlank { "Connection failed" }
        },
        e,
    )
}
