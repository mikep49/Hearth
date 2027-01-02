package dev.hearth.casaos.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

/**
 * Hearth's own Tailscale device: the Go code in `tailnet/`, as the library `libtailnet.so`. One call takes one
 * JSON request and returns one answer. The requests are listed in `tailnet/main.go`.
 */
internal object TailnetNative {
    /** Whether the library is there for this phone's processor. Loads it, which takes a moment the first time. */
    val available: Boolean by lazy { runCatching { System.loadLibrary("tailnet") }.isSuccess }

    external fun call(request: ByteArray): ByteArray
}

/** One way to ask the device something. [TailnetNative] on the phone; tests use a stand-in. Blocking. */
internal fun interface TailnetEngine {
    fun call(request: TailnetRequest): TailnetAnswer
}

/** The real [TailnetEngine]. */
internal object NativeTailnetEngine : TailnetEngine {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    override fun call(request: TailnetRequest): TailnetAnswer {
        if (!TailnetNative.available) throw TailnetException(TailnetProblem.Unsupported)
        val body = json.encodeToString(TailnetRequest.serializer(), request).toByteArray()
        return json.decodeFromString(TailnetAnswer.serializer(), TailnetNative.call(body).toString(Charsets.UTF_8))
    }
}

// What goes over the line, as in tailnet/main.go.

@Serializable
internal data class TailnetRequest(
    val op: String,
    val config: TailnetConfig? = null,
    val timeoutMs: Int = 0,
    val host: String? = null,
    val network: PhoneNetwork? = null,
    val front: Boolean = false,
)

@Serializable
internal data class TailnetConfig(
    val dir: String,
    val tempDir: String,
    val hostname: String,
    /** Base64, which is how Go reads bytes from JSON. */
    val key: String,
    val model: String,
    val osVersion: String,
    val controlUrl: String = "",
    val debug: Boolean = false,
) {
    override fun toString() = "TailnetConfig($hostname)" // never the key, if this is ever logged
}

/** The networks the phone is on, which Android doesn't let Go code find out for itself. */
@Serializable
internal data class PhoneNetwork(
    val interfaces: List<PhoneInterface>,
    val default: String,
    val gateway: String,
    /** There's no network at all, and the phone says so when there is one again. */
    val offline: Boolean = false,
)

@Serializable
internal data class PhoneInterface(
    val name: String,
    val index: Int,
    val mtu: Int,
    val up: Boolean,
    val loopback: Boolean,
    val pointToPoint: Boolean,
    val multicast: Boolean,
    /** With their prefix length, such as `192.168.1.5/24`. */
    val addresses: List<String>,
)

@Serializable
internal data class TailnetAnswer(
    val error: TailnetError? = null,
    val port: Int = 0,
    val user: String = "",
    val token: String = "",
    val realm: String = "",
    val status: JsonObject? = null,
    val resting: Boolean = false,
    val ips: List<String> = emptyList(),
) {
    /** This answer, or the error it holds as a [TailnetException]. */
    fun orThrow(): TailnetAnswer = if (error == null) this else throw TailnetException(TailnetProblem.of(error.code), error.message)

    /** The page to sign in on, while the device waits for that. */
    val signInUrl: String? get() = (status?.get("AuthURL") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
}

@Serializable
internal data class TailnetError(val code: String, val message: String)

/** Why Hearth's own Tailscale couldn't do something, with the words for it. */
enum class TailnetProblem(private val code: String, val message: String) {
    Unsupported("", "Hearth can't run Tailscale on this phone's processor. Use the Tailscale app instead."),
    Off("off", "Hearth isn't signed in to Tailscale. Sign in under Settings › Tailscale, or turn on the Tailscale app."),
    SignedOut("signed-out", "Hearth's Tailscale sign-in has ended. Sign in again under Settings › Tailscale."),
    Approval("approval", "An admin of your tailnet has to approve Hearth before it can connect."),
    Connecting("connecting", "Hearth couldn't connect to Tailscale. Check the phone's internet connection."),
    Unknown("unknown", "That server isn't on your tailnet"),
    Offline("offline", "The server is offline on Tailscale"),
    Timeout("timeout", "The server took too long to respond"),
    Refused("refused", "Couldn't connect. Is the server on and reachable?"),
    Browser("", "This phone's WebView is too old to open pages over Hearth's own Tailscale. Update Android System WebView, or use the Tailscale app."),
    State("state", "Hearth's Tailscale sign-in couldn't be read. Sign in again."),
    Other("other", "Tailscale ran into a problem"),
    ;

    /** [message] for a page that has the button to sign in itself. */
    val messageBySignIn: String
        get() = when (this) {
            Off -> "Hearth isn't signed in to Tailscale."
            SignedOut -> "Hearth's Tailscale sign-in has ended. Sign in again to reach your server."
            else -> message
        }

    /** Whether it's this phone's connection to the tailnet that's missing, so nothing is known about the server. */
    val onThisPhone: Boolean get() = this in setOf(Unsupported, Off, SignedOut, Approval, Connecting, State)

    companion object {
        fun of(code: String): TailnetProblem = entries.firstOrNull { it.code == code && code.isNotEmpty() } ?: Other
    }
}

/**
 * What kept Hearth's own Tailscale from connecting, if that's behind this failure. It can be further down than the
 * first cause: coroutines may pass on a copy of a failure, with the original as its cause.
 */
internal val Throwable.tailnetProblem: TailnetProblem?
    get() = generateSequence(this) { it.cause }.filterIsInstance<TailnetException>().firstOrNull()?.problem

/** An [IOException], so it goes wherever a failed connection goes. */
class TailnetException(val problem: TailnetProblem, val detail: String? = null) :
    IOException(if (problem == TailnetProblem.Other && !detail.isNullOrBlank()) "${problem.message}: $detail" else problem.message)
