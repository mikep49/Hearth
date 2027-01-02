package dev.hearth.casaos.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.system.Os
import android.system.OsConstants
import dev.hearth.casaos.BuildConfig
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/** The phone as Hearth's Tailscale device sees it. */
internal class AndroidTailnetPhone(private val context: Context) : TailnetPhone {
    /** The login belongs to this phone, so it stays out of backups and moves to a new one. */
    private val dir = File(context.noBackupFilesDir, "tailnet")

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** The network the phone uses, while [watchNetwork] keeps up with it. */
    @Volatile private var link: LinkProperties? = null
    @Volatile private var watching = false

    override fun config(key: String) = TailnetConfig(
        dir = dir.path,
        tempDir = context.cacheDir.path,
        hostname = deviceName(Build.MODEL.orEmpty()),
        key = key,
        model = Build.MODEL.orEmpty(),
        osVersion = Build.VERSION.RELEASE.orEmpty(),
        controlUrl = testServer(),
        debug = BuildConfig.DEBUG,
    )

    /** For trying Hearth out with the pretend tailnet in tailnet/testnet, in debug builds only. */
    private fun testServer(): String {
        if (!BuildConfig.DEBUG) return ""
        return runCatching { File(context.filesDir, "tailnet-control-url").readText().trim() }.getOrDefault("")
    }

    override fun network(): PhoneNetwork {
        val link = if (watching) link else connectivity?.run { getLinkProperties(activeNetwork) }
        return PhoneNetwork(
            interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty().mapNotNull(::describe),
            default = link?.interfaceName.orEmpty(),
            gateway = link?.routes.orEmpty()
                .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address && it.gateway?.isAnyLocalAddress == false }
                ?.gateway?.hostAddress.orEmpty(),
            offline = watching && link == null,
        )
    }

    /** Null for an interface that went away while it was being looked at. */
    private fun describe(i: NetworkInterface): PhoneInterface? = runCatching {
        PhoneInterface(
            name = i.name,
            index = i.index,
            mtu = i.mtu,
            up = i.isUp,
            loopback = i.isLoopback,
            pointToPoint = i.isPointToPoint,
            multicast = i.supportsMulticast(),
            addresses = i.interfaceAddresses.mapNotNull { a ->
                a?.address?.hostAddress?.substringBefore('%')?.let { "$it/${a.networkPrefixLength}" }
            },
        )
    }.getOrNull()

    override fun watchNetwork(onChange: () -> Unit) {
        val cm = connectivity ?: return
        link = cm.getLinkProperties(cm.activeNetwork)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null

            // Called for each new network too, right after it becomes the one the phone uses.
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                current = network
                link = linkProperties
                onChange()
            }

            override fun onLost(network: Network) {
                if (current != null && network != current) return
                link = null
                onChange()
            }
        }
        // Android limits how many of these an app may have, and throws past that.
        watching = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        onChange() // Without a network, the callback isn't called until there is one.
    }

    /** With the Tailscale app on, there's a VPN with a Tailscale address, and Android sends what's for the tailnet there. */
    override fun leadsToTailnet(address: InetAddress): Boolean {
        val own = PhoneTailscaleReader(context).read().addresses
        if (own.isEmpty()) return false
        // Which of the phone's addresses it would connect from. This sends nothing. Having the VPN isn't enough: Hearth
        // can be left out of it, and then connects past it.
        return runCatching {
            val socket = Os.socket(if (address is Inet4Address) OsConstants.AF_INET else OsConstants.AF_INET6, OsConstants.SOCK_DGRAM, 0)
            try {
                Os.connect(socket, address, 9)
                (Os.getsockname(socket) as InetSocketAddress).address.hostAddress
            } finally {
                Os.close(socket)
            }
        }.getOrNull() in own
    }

    override fun deleteLogin() {
        dir.deleteRecursively()
    }
}

/** The name Hearth asks for on the tailnet, where names are made of letters, digits and dashes: "hearth-pixel-9" on a Pixel 9. */
internal fun deviceName(model: String): String {
    val slug = model.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trimEnd('-')
    return if (slug.isEmpty()) "hearth" else "hearth-$slug"
}
