package dev.hearth.casaos.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/*
 * CasaOS payloads vary between releases (and several are Go structs marshalled as-is), so these parsers
 * read only the fields we need and tolerate anything missing instead of failing the whole screen.
 */

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
private fun JsonElement?.dbl(): Double? = (this as? JsonPrimitive)?.doubleOrNull
private fun JsonElement?.lng(): Long? = (this as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }

fun parseUtilization(data: JsonElement?, nowMs: Long): SystemStats {
    val root = data.obj() ?: throw CasaException.Parse("Unexpected utilization payload")
    val cpu = root["cpu"].obj()
    val mem = root["mem"].obj()
    val net = root["net"].arr().orEmpty()

    val temp = cpu?.get("temperature").lng()?.toInt()?.takeIf { it > 0 }
    val memTotal = mem?.get("total").lng() ?: 0L
    val memUsed = mem?.get("used").lng() ?: 0L

    // `sys_disk` is injected by the notify service; absent on some builds.
    val disk = root["sys_disk"].obj()?.let { d ->
        val size = d["size"].lng() ?: return@let null
        val used = d["used"].lng() ?: (size - (d["avail"].lng() ?: size))
        DiskStats(totalBytes = size, usedBytes = used)
    }

    return SystemStats(
        cpuPercent = cpu?.get("percent").dbl() ?: 0.0,
        cpuCores = cpu?.get("num").lng()?.toInt() ?: 0,
        cpuTempC = temp,
        cpuModel = cpu?.get("model").str().orEmpty(),
        memTotal = memTotal,
        memUsed = memUsed,
        memPercent = mem?.get("usedPercent").dbl() ?: if (memTotal > 0) memUsed * 100.0 / memTotal else 0.0,
        disk = disk,
        netRxBytes = net.sumOf { it.obj()?.get("bytesRecv").lng() ?: 0L },
        netTxBytes = net.sumOf { it.obj()?.get("bytesSent").lng() ?: 0L },
        sampledAtMs = nowMs,
    )
}

/**
 * Each drive with its mounted volumes, system drive first and USB drives last.
 *
 * [disks] is `/v1/disks`: `{disks: [...], storage: [...]}`. `disks` holds the internal data drives with their
 * SMART health (`"true"`/`"false"`) and temperature; it leaves out the drive CasaOS runs from, whose root
 * volume appears in `storage` under the drive name `System`. `storage` lists mounted volumes, with sizes that
 * some builds send as strings. [usb] is `/v1/disks/usb`, a list of drives with their mounted `children`.
 */
fun parseDrives(disks: JsonElement?, usb: JsonElement?): List<Drive> {
    val root = disks.obj()
    val volumesByDrive = root?.get("storage").arr().orEmpty().mapNotNull { el ->
        val o = el.obj() ?: return@mapNotNull null
        val mount = o["mount_point"].str()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val drive = o["drive_name"].str().orEmpty()
        val volume = Volume(
            mountPoint = mount,
            totalBytes = o["size"].lng() ?: 0L,
            availBytes = o["avail"].lng() ?: 0L,
            fsType = o["type"].str()?.takeIf { it.isNotBlank() },
        )
        Triple(drive, o["path"].str().orEmpty(), volume)
    }.groupBy { it.first }

    val drives = mutableListOf<Drive>()
    volumesByDrive["System"]?.let { system ->
        drives += Drive(
            name = "System",
            model = null,
            sizeBytes = system.sumOf { it.third.totalBytes },
            kind = DriveKind.System,
            health = DriveHealth.Unknown,
            temperatureC = null,
            volumes = system.map { it.third },
        )
    }
    root?.get("disks").arr().orEmpty().mapNotNullTo(drives) { el ->
        val o = el.obj() ?: return@mapNotNullTo null
        val name = o["name"].str()?.takeIf { it.isNotBlank() } ?: return@mapNotNullTo null
        Drive(
            name = name,
            model = o["model"].str()?.trim()?.takeIf { it.isNotBlank() },
            sizeBytes = o["size"].lng() ?: 0L,
            kind = if (o["disk_type"].str().equals("HDD", ignoreCase = true)) DriveKind.Hdd else DriveKind.Ssd,
            health = when (o["health"].str()?.lowercase()) {
                "true" -> DriveHealth.Healthy
                "false" -> DriveHealth.Failing
                else -> DriveHealth.Unknown
            },
            temperatureC = o["temperature"].lng()?.toInt()?.takeIf { it > 0 },
            volumes = volumesByDrive[name].orEmpty().map { it.third }.sortedBy { it.mountPoint },
        )
    }

    // A server that boots from a USB drive lists it here too; it's already shown as the system drive.
    val systemDevices = volumesByDrive["System"].orEmpty().map { it.second }
    usb.arr().orEmpty().mapNotNullTo(drives) { el ->
        val o = el.obj() ?: return@mapNotNullTo null
        val name = o["name"].str()?.takeIf { it.isNotBlank() } ?: return@mapNotNullTo null
        if (drives.any { it.name == name } || systemDevices.any { it.startsWith("/dev/$name") }) return@mapNotNullTo null
        Drive(
            name = name,
            model = o["model"].str()?.trim()?.takeIf { it.isNotBlank() },
            sizeBytes = o["size"].lng() ?: 0L,
            kind = DriveKind.Usb,
            health = DriveHealth.Unknown,
            temperatureC = null,
            volumes = o["children"].arr().orEmpty().mapNotNull { c ->
                val child = c.obj() ?: return@mapNotNull null
                val mount = child["mount_point"].str()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Volume(mount, child["size"].lng() ?: 0L, child["avail"].lng() ?: 0L, null)
            }.sortedBy { it.mountPoint },
        )
    }
    return drives
}

/**
 * Picks the best localized string from a `{ "en_us": "…" }` map, falling back to any entry. A name the user
 * gave the app in its settings is stored as `custom` and wins.
 */
private fun JsonElement?.localized(): String? {
    val o = this.obj() ?: return this.str()
    return listOf("custom", "en_us", "en_US").firstNotNullOfOrNull { k -> o[k].str()?.takeIf { it.isNotBlank() } }
        ?: o.values.firstOrNull { it.str()?.isNotBlank() == true }.str()
}

fun parseApps(data: JsonElement?): List<InstalledApp> {
    val apps = data.obj() ?: return emptyList()
    return apps.mapNotNull { (id, value) ->
        val app = value.obj() ?: return@mapNotNull null
        val store = app["store_info"].obj()
        val status = app["status"].str().orEmpty()

        // Missing or empty unless the user set one.
        val host = store?.get("hostname").str()?.takeIf { it.isNotBlank() }

        // Store apps declare their web UI port; custom compose apps only have the raw service ports. An app with
        // its own host and no port is behind a reverse proxy, where the ports on the server aren't the ones to use.
        val port = store?.get("port_map").str()?.takeIf { it.isNotBlank() }
            ?: if (host?.let(::customHost) == null) firstPublishedPort(app["compose"].obj()) else null

        InstalledApp(
            id = id,
            name = store?.get("title").localized() ?: id,
            tagline = store?.get("tagline").localized()?.takeIf { it.isNotBlank() },
            category = store?.get("category").str()?.takeIf { it.isNotBlank() },
            iconUrl = store?.get("icon").str()?.takeIf { it.startsWith("http") },
            state = appState(status),
            rawStatus = status,
            updateAvailable = (app["update_available"] as? JsonPrimitive)?.booleanOrNull ?: false,
            webPort = port,
            webPath = store?.get("index").str()?.takeIf { it.isNotBlank() } ?: "/",
            scheme = store?.get("scheme").str()?.takeIf { it.isNotBlank() } ?: "http",
            image = mainImage(app["compose"].obj(), store?.get("main").str()),
            webHost = host,
        )
    }.sortedBy { it.name.lowercase() }
}

/** The image of the app's main container: the one the store names, else the first. */
private fun mainImage(compose: JsonObject?, main: String?): String? {
    val services = compose?.get("services").obj() ?: return null
    val name = main?.takeIf { it.isNotBlank() } ?: compose?.get("x-casaos").obj()?.get("main").str()
    val service = (name?.let { services[it] } ?: services.values.firstOrNull()).obj()
    return service?.get("image").str()?.takeIf { it.isNotBlank() }
}

private fun firstPublishedPort(compose: JsonObject?): String? {
    val services = compose?.get("services").obj() ?: return null
    for (service in services.values) {
        for (port in service.obj()?.get("ports").arr().orEmpty()) {
            port.obj()?.get("published").str()?.takeIf { it.isNotBlank() && it != "0" }?.let { return it }
        }
    }
    return null
}

fun appState(raw: String): AppState {
    val s = raw.lowercase()
    return when {
        s.isEmpty() -> AppState.Unknown
        "restart" in s -> AppState.Restarting
        "running" in s || s == "up" || s.startsWith("up ") -> AppState.Running
        "stop" in s || "exit" in s || "created" in s || "paused" in s || "down" in s -> AppState.Stopped
        else -> AppState.Unknown
    }
}

/**
 * Explains why CasaOS refused an app's compose file, from the `data` of its 400 reply:
 * `{"ports_in_use": {"TCP": ["8080"], "UDP": []}}` or `{"ports_out_of_range": ["70000"]}`. Null for anything else.
 */
fun validationMessage(data: JsonElement?): String? {
    val o = data.obj() ?: return null
    o["ports_in_use"].obj()?.let { inUse ->
        val ports = inUse["TCP"].arr().orEmpty().mapNotNull { it.str() } +
            inUse["UDP"].arr().orEmpty().mapNotNull { it.str()?.let { p -> "$p/udp" } }
        if (ports.isNotEmpty()) {
            return if (ports.size == 1) "Port ${ports[0]} is already used by something else on the server."
            else "Ports ${ports.joinToString(", ")} are already used by something else on the server."
        }
    }
    val outOfRange = o["ports_out_of_range"].arr().orEmpty().mapNotNull { it.str() }
    if (outOfRange.isNotEmpty()) return "Port ${outOfRange.joinToString(", ")} is out of range (1 to 65535)."
    return null
}

/** One page of a folder listing, in the server's order. */
class FolderPage(
    val entries: List<FileEntry>,
    /** How many items the page held, counting any skipped for having no name. */
    val received: Int,
    /** How many items the whole folder holds, if the server says. */
    val total: Int?,
)

fun parseFolderPage(path: String, data: JsonElement?): FolderPage {
    val o = data.obj()
    val content = o?.get("content").arr().orEmpty()
    val entries = content.mapNotNull { el ->
        val e = el.obj() ?: return@mapNotNull null
        val name = e["name"].str() ?: return@mapNotNull null
        FileEntry(
            name = name,
            path = e["path"].str() ?: (path.trimEnd('/') + "/" + name),
            isDir = (e["is_dir"] as? JsonPrimitive)?.booleanOrNull ?: false,
            size = e["size"].lng() ?: 0L,
            modified = (e["modified"].str() ?: e["date"].str())?.takeIf { it.isNotBlank() },
        )
    }
    return FolderPage(entries, content.size, o?.get("total").lng()?.toInt())
}

/** Folders first, then case-insensitive name order, like other file managers. */
fun sortFolder(entries: Collection<FileEntry>): List<FileEntry> =
    entries.sortedWith(compareByDescending<FileEntry> { it.isDir }.thenBy { it.name.lowercase() })

/**
 * Turns whatever the user typed into a base URL like `http://192.168.1.10:8080`, or null if unusable.
 * Defaults to plain http because CasaOS ships without TLS and is normally reached over the LAN.
 */
fun normalizeBaseUrl(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    // Decide on the scheme before touching trailing slashes, or "http://" collapses to "http:" and parses as a host.
    val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
    val url = withScheme.toHttpUrlOrNull() ?: return null
    return buildString {
        append(url.scheme).append("://")
        append(if (':' in url.host) "[${url.host}]" else url.host)
        val defaultPort = if (url.scheme == "https") 443 else 80
        if (url.port != defaultPort) append(':').append(url.port)
    }
}

/**
 * URL for opening the app's web UI, on the host set in the app's settings or else on the same host as the
 * CasaOS server. Null if it has no web UI to open.
 */
fun InstalledApp.webUrl(serverBaseUrl: String): String? =
    webAddress(scheme, webHost, webPort, webPath, serverBaseUrl.toHttpUrlOrNull()?.host.orEmpty())

/**
 * The address of an app's web UI from its settings, or null if they don't make one. [host] is what the user
 * typed as the app's own host; when that's empty or unusable, the app is on [serverHost].
 *
 * Like the CasaOS dashboard, an app with its own host needs no port, as behind a reverse proxy. On the server's
 * host it does need one, or the address would be the CasaOS dashboard's own.
 */
fun webAddress(scheme: String, host: String?, port: String?, path: String, serverHost: String): String? {
    val custom = host?.let(::customHost)
    // The parsed host also says 80 when no port was typed, so that counts as none.
    val usedPort = port?.takeIf { it.isNotBlank() } ?: custom?.port?.takeIf { it != 80 }?.toString()
    if (custom == null && (usedPort == null || serverHost.isEmpty())) return null
    val name = custom?.host ?: serverHost
    return buildString {
        append(scheme).append("://")
        append(if (':' in name) "[$name]" else name)
        if (usedPort != null) append(':').append(usedPort)
        if (!path.startsWith("/")) append('/')
        append(path)
    }
}

/**
 * The host, and the port if there is one, in what the user [typed] as an app's host, or null if it's no use as
 * one. People also paste a whole address there. Its scheme and path are dropped, since those have settings of
 * their own, and so is a user name or password.
 */
private fun customHost(typed: String): HttpUrl? {
    val host = typed.trim().substringAfter("://").substringBefore('/')
    // An IPv6 address needs brackets in a URL, but is often typed without them.
    val bare = '[' !in host && host.count { it == ':' } > 1
    return (if (bare) "http://[$host]" else "http://$host").toHttpUrlOrNull()
}

/**
 * The App Store listing: `{list: {id: info}, installed: [id…]}`. Each info carries the title, icon and so on
 * itself; older stores keep them on the main container's entry under `apps`, so that's the fallback.
 */
fun parseStoreApps(data: JsonElement?): List<StoreApp> {
    val root = data.obj() ?: return emptyList()
    val installed = root["installed"].arr().orEmpty().mapNotNull { it.str()?.lowercase() }.toSet()
    return root["list"].obj().orEmpty().mapNotNull { (id, value) ->
        val info = value.obj() ?: return@mapNotNull null
        val main = info["apps"].obj()?.let { apps -> (info["main"].str()?.let { apps[it] } ?: apps.values.firstOrNull()).obj() }
        fun field(name: String): JsonElement? = info[name]?.takeIf { it !is JsonNull } ?: main?.get(name)
        val title = field("title").localized()?.takeIf { it.isNotBlank() } ?: id
        StoreApp(
            id = id,
            title = title,
            tagline = field("tagline").localized()?.takeIf { it.isNotBlank() },
            description = field("description").localized()?.trim()?.takeIf { it.isNotBlank() },
            category = field("category").str()?.takeIf { it.isNotBlank() },
            developer = field("developer").str()?.takeIf { it.isNotBlank() } ?: field("author").str()?.takeIf { it.isNotBlank() },
            iconUrl = field("icon").str()?.takeIf { it.startsWith("http") },
            screenshots = field("screenshot_link").arr().orEmpty().mapNotNull { it.str()?.takeIf { s -> s.startsWith("http") } },
            installed = id.lowercase() in installed,
        )
    }.sortedBy { it.title.lowercase() }
}
