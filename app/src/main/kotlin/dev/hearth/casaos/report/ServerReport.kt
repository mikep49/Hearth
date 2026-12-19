package dev.hearth.casaos.report

import dev.hearth.casaos.data.AppState
import dev.hearth.casaos.data.CasaClient
import dev.hearth.casaos.data.CasaException
import dev.hearth.casaos.data.Drive
import dev.hearth.casaos.data.DriveHealth
import dev.hearth.casaos.data.DriveKind
import dev.hearth.casaos.data.HostKeyStore
import dev.hearth.casaos.data.InstalledApp
import dev.hearth.casaos.data.STORAGE_FULL
import dev.hearth.casaos.data.SavedSsh
import dev.hearth.casaos.data.SshProfile
import dev.hearth.casaos.data.SshUnavailable
import dev.hearth.casaos.data.SystemStats
import dev.hearth.casaos.ui.components.formatBytes
import dev.hearth.casaos.ui.components.formatRate
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the server says about itself over SSH, for the parts of a report CasaOS's API doesn't cover. */
data class HostInfo(
    val user: String? = null,
    val hostname: String? = null,
    /** The distribution, e.g. `Debian GNU/Linux 12 (bookworm)`. */
    val os: String? = null,
    /** The machine, e.g. `Raspberry Pi 4 Model B Rev 1.4` or `Dell Inc. OptiPlex 3070`. */
    val host: String? = null,
    val kernel: String? = null,
    val arch: String? = null,
    val uptimeSec: Long? = null,
    /** The 1, 5 and 15 minute load averages, or empty. */
    val load: List<Double> = emptyList(),
    val swapTotal: Long? = null,
    val swapUsed: Long? = null,
    /** Installed package counts by manager, e.g. `dpkg` to 1234. */
    val packages: Map<String, Int> = emptyMap(),
    val shell: String? = null,
    val gpu: String? = null,
    /** Each network interface's IPv4 address, e.g. `eth0` to `192.168.1.20/24`, leaving out Docker's own. */
    val addresses: List<Pair<String, String>> = emptyList(),
    val processes: Int? = null,
    val docker: String? = null,
    /** systemd units that failed. */
    val failedUnits: List<String> = emptyList(),
    /** The system asks to be restarted to finish installing updates. */
    val rebootRequired: Boolean = false,
)

/** Everything one report shows, read at [createdAtMs]. */
data class ServerReport(
    val serverName: String,
    val address: String,
    val createdAtMs: Long,
    /** What the server runs, e.g. "CasaOS 0.4.15"; null if it didn't say. */
    val software: String?,
    val stats: SystemStats,
    val rxRate: Long,
    val txRate: Long,
    /** Null when the drives couldn't be read. */
    val drives: List<Drive>?,
    /** Null when the apps couldn't be read. */
    val apps: List<InstalledApp>?,
    /** Null when SSH wasn't available; [hostNote] then says why. */
    val host: HostInfo?,
    val hostNote: String?,
    val appVersion: String,
)

/**
 * Reads everything a [ServerReport] shows. CasaOS's API gives the readings, drives and apps; the system details
 * come over SSH with the login saved on the Terminal tab, and the report is made without them if there's none.
 */
class ServerReportSource(
    private val client: CasaClient,
    profile: () -> SshProfile,
    hostKeys: HostKeyStore,
) {
    private val ssh = SavedSsh(profile, hostKeys, "add the OS, kernel and uptime to reports")

    /** Throws [CasaException] if the server can't be reached at all. Takes a few seconds: rates need two readings. */
    suspend fun collect(serverName: String, address: String, appVersion: String): ServerReport = coroutineScope {
        val first = client.utilization()
        val software = async { optional { client.versionLabel() } }
        val drives = async { optional { client.drives() } }
        val apps = async { optional { client.apps() } }
        val host = async { readHost() }
        delay(RATE_SAMPLE_MS)
        val second = optional { client.utilization() } ?: first
        val dt = (second.sampledAtMs - first.sampledAtMs) / 1000.0
        fun rate(a: Long, b: Long) = if (dt > 0) ((b - a) / dt).toLong().coerceAtLeast(0) else 0L
        val (info, note) = host.await()
        ServerReport(
            serverName = serverName,
            address = address,
            createdAtMs = System.currentTimeMillis(),
            software = software.await(),
            stats = second,
            rxRate = rate(first.netRxBytes, second.netRxBytes),
            txRate = rate(first.netTxBytes, second.netTxBytes),
            drives = drives.await(),
            apps = apps.await(),
            host = info,
            hostNote = note,
            appVersion = appVersion,
        )
    }

    private suspend fun readHost(): Pair<HostInfo?, String?> = try {
        withTimeoutOrNull(SSH_TIMEOUT_MS) {
            ssh.read { parseHostInfo(run("sh -s", stdin = HOST_SCRIPT).stdout) }
        }?.let { it to null } ?: (null to "The server took too long to answer over SSH.")
    } catch (e: SshUnavailable) {
        null to e.message
    }

    private suspend fun <T> optional(block: suspend () -> T): T? = try {
        block()
    } catch (e: CasaException) {
        if (e is CasaException.Unauthorized) throw e
        null
    }

    /** Ends the SSH login, if one was opened. */
    suspend fun close() = ssh.close()

    private companion object {
        const val RATE_SAMPLE_MS = 1_000L
        const val SSH_TIMEOUT_MS = 20_000L
    }
}

/**
 * Prints one `key=value` line per detail. Plain POSIX sh, fed on standard input, so the user's login shell
 * doesn't matter; anything missing on the server is just left out.
 */
internal val HOST_SCRIPT = """
    p() { [ -n "${'$'}2" ] && printf '%s=%s\n' "${'$'}1" "${'$'}2"; }
    p user "${'$'}(id -un 2>/dev/null)"
    p hostname "${'$'}(hostname 2>/dev/null || cat /etc/hostname 2>/dev/null)"
    [ -r /etc/os-release ] && p os "${'$'}(sed -n 's/^PRETTY_NAME=//p' /etc/os-release | tr -d '"')"
    model="${'$'}(cat /proc/device-tree/model 2>/dev/null | tr -d '\000')"
    [ -z "${'$'}model" ] && model="${'$'}(cat /sys/devices/virtual/dmi/id/sys_vendor 2>/dev/null) ${'$'}(cat /sys/devices/virtual/dmi/id/product_name 2>/dev/null)"
    p host "${'$'}model"
    p kernel "${'$'}(uname -sr)"
    p arch "${'$'}(uname -m)"
    p uptime "${'$'}(cut -d' ' -f1 /proc/uptime 2>/dev/null)"
    p load "${'$'}(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null)"
    p swap "${'$'}(awk '/^SwapTotal:/{t=${'$'}2} /^SwapFree:/{f=${'$'}2} END{if (t != "") print t" "f}' /proc/meminfo 2>/dev/null)"
    command -v dpkg-query >/dev/null 2>&1 && p pkg.dpkg "${'$'}(dpkg-query -f '.\n' -W 2>/dev/null | wc -l)"
    command -v rpm >/dev/null 2>&1 && p pkg.rpm "${'$'}(rpm -qa 2>/dev/null | wc -l)"
    command -v pacman >/dev/null 2>&1 && p pkg.pacman "${'$'}(pacman -Qq 2>/dev/null | wc -l)"
    command -v apk >/dev/null 2>&1 && p pkg.apk "${'$'}(apk info 2>/dev/null | wc -l)"
    command -v flatpak >/dev/null 2>&1 && p pkg.flatpak "${'$'}(flatpak list 2>/dev/null | wc -l)"
    command -v snap >/dev/null 2>&1 && p pkg.snap "${'$'}(snap list 2>/dev/null | tail -n +2 | wc -l)"
    p shell "${'$'}{SHELL##*/}"
    command -v lspci >/dev/null 2>&1 && p gpu "${'$'}(lspci 2>/dev/null | grep -iE 'vga|3d|display' | head -n 1 | cut -d: -f3-)"
    command -v ip >/dev/null 2>&1 && ip -4 -o addr show scope global 2>/dev/null | awk '{print ${'$'}2" "${'$'}4}' | while read -r line; do p ip "${'$'}line"; done
    p processes "${'$'}(ls -d /proc/[0-9]* 2>/dev/null | wc -l)"
    command -v docker >/dev/null 2>&1 && p docker "${'$'}(docker --version 2>/dev/null)"
    command -v systemctl >/dev/null 2>&1 && systemctl --failed --no-legend --plain 2>/dev/null | awk '{print ${'$'}1}' | while read -r unit; do p failed "${'$'}unit"; done
    [ -f /var/run/reboot-required ] && p reboot yes
    exit 0
""".trimIndent()

/** Reads [HOST_SCRIPT]'s output. Lines it doesn't know are skipped. */
fun parseHostInfo(output: String): HostInfo {
    val single = mutableMapOf<String, String>()
    val packages = linkedMapOf<String, Int>()
    val addresses = mutableListOf<Pair<String, String>>()
    val failed = mutableListOf<String>()
    for (line in output.lineSequence()) {
        val key = line.substringBefore('=', "").trim()
        val value = line.substringAfter('=', "").trim()
        if (key.isEmpty() || value.isEmpty()) continue
        when {
            key.startsWith("pkg.") -> value.toIntOrNull()?.takeIf { it > 0 }?.let { packages[key.removePrefix("pkg.")] = it }
            key == "ip" -> {
                val iface = value.substringBefore(' ')
                val addr = value.substringAfter(' ', "").trim()
                if (addr.isNotEmpty() && !isContainerInterface(iface)) addresses += iface to addr
            }
            key == "failed" -> failed += value
            else -> single.putIfAbsent(key, value)
        }
    }
    val swap = single["swap"]?.split(Regex("\\s+"))?.mapNotNull { it.toLongOrNull() }
    val swapTotal = swap?.getOrNull(0)?.times(1024)
    val swapFree = swap?.getOrNull(1)?.times(1024)
    return HostInfo(
        user = single["user"],
        hostname = single["hostname"],
        os = single["os"],
        host = single["host"]?.replace(Regex("\\s+"), " ")?.trim()?.takeUnless { isPlaceholderModel(it) },
        kernel = single["kernel"],
        arch = single["arch"],
        uptimeSec = single["uptime"]?.toDoubleOrNull()?.toLong(),
        load = single["load"]?.split(Regex("\\s+"))?.mapNotNull { it.toDoubleOrNull() }.orEmpty(),
        swapTotal = swapTotal,
        swapUsed = if (swapTotal != null && swapFree != null) (swapTotal - swapFree).coerceAtLeast(0) else null,
        packages = packages,
        shell = single["shell"],
        gpu = single["gpu"]?.replace(Regex("""\s*\(rev [0-9a-fA-F]+\)$"""), "")?.let(::cleanHardwareName),
        addresses = addresses,
        processes = single["processes"]?.toIntOrNull()?.takeIf { it > 0 },
        docker = single["docker"]?.let { Regex("""(\d+\.\d+(\.\d+)?)""").find(it)?.value ?: it },
        failedUnits = failed,
        rebootRequired = single["reboot"] == "yes",
    )
}

/** Docker's and CasaOS's bridges and the like, whose addresses only containers use. */
private fun isContainerInterface(name: String) =
    name == "docker0" || name.startsWith("casaos") || name.startsWith("br-") || name.startsWith("veth") || name.startsWith("cni") || name.startsWith("flannel")

/** Firmware that leaves the machine's name at its default says nothing about it. */
private fun isPlaceholderModel(model: String): Boolean {
    val m = model.lowercase()
    return m.isBlank() || "to be filled" in m || m == "system product name" || m == "default string" || m == "o.e.m."
}

/** Drops the trademark marks CPU and GPU names carry, like fastfetch does: `Intel(R) Core(TM) i5` to `Intel Core i5`. */
fun cleanHardwareName(name: String): String =
    name.replace(Regex("""\((R|TM|tm|r)\)"""), "").replace(Regex("""\s+CPU\s+@.*$"""), "").replace(Regex("\\s+"), " ").trim()

/** How long the server has been up, the way fastfetch says it: `3 days, 4 hours, 12 mins`. */
fun formatUptime(seconds: Long): String {
    val days = seconds / 86_400
    val hours = seconds % 86_400 / 3_600
    val mins = seconds % 3_600 / 60
    val parts = buildList {
        if (days > 0) add(if (days == 1L) "1 day" else "$days days")
        if (hours > 0) add(if (hours == 1L) "1 hour" else "$hours hours")
        if (mins > 0 || isEmpty()) add(if (mins == 1L) "1 min" else "$mins mins")
    }
    return parts.joinToString(", ")
}

private fun percentOf(used: Long, total: Long) = if (total > 0) used * 100.0 / total else 0.0

internal fun pct(value: Double) = "${value.toInt().coerceIn(0, 100)}%"

/** `3.2 GB / 7.6 GB (42%)`. */
internal fun usage(used: Long, total: Long) = "${formatBytes(used)} / ${formatBytes(total)} (${pct(percentOf(used, total))})"

/** The system drive's root volume, or failing that what the readings say about the system disk. */
internal fun ServerReport.systemVolume(): Pair<Long, Long>? {
    drives?.firstOrNull { it.kind == DriveKind.System }?.volumes?.let { vols ->
        (vols.firstOrNull { it.mountPoint == "/" } ?: vols.firstOrNull())?.let { return it.usedBytes to it.totalBytes }
    }
    return stats.disk?.let { it.usedBytes to it.totalBytes }
}

/** The title line of the fetch block: `user@hostname`, or the server's name in Hearth. */
fun ServerReport.fetchTitle(): String {
    val h = host
    return if (h?.user != null && h.hostname != null) "${h.user}@${h.hostname}" else h?.hostname ?: serverName
}

/** The fetch block's lines, label to value, in fastfetch's order. Lines with nothing to say are left out. */
fun ServerReport.fetchLines(): List<Pair<String, String>> = buildList {
    val h = host
    fun line(label: String, value: String?) { if (!value.isNullOrBlank()) add(label to value) }
    line("OS", listOfNotNull(h?.os, h?.arch).joinToString(" ").ifBlank { null })
    line("Host", h?.host)
    line("Kernel", h?.kernel)
    line("Uptime", h?.uptimeSec?.let(::formatUptime))
    line("Packages", h?.packages?.takeIf { it.isNotEmpty() }?.entries?.joinToString(", ") { "${it.value} (${it.key})" })
    line("Shell", h?.shell)
    line("Server", software)
    val s = stats
    line(
        "CPU",
        buildString {
            append(cleanHardwareName(s.cpuModel).ifBlank { "Unknown" })
            if (s.cpuCores > 0) append(" (${s.cpuCores})")
            s.cpuTempC?.let { append(" @ $it°C") }
        },
    )
    line("GPU", h?.gpu)
    line("CPU usage", pct(s.cpuPercent))
    line("Memory", if (s.memTotal > 0) usage(s.memUsed, s.memTotal) else null)
    if (h?.swapTotal != null) line("Swap", if (h.swapTotal > 0) usage(h.swapUsed ?: 0, h.swapTotal) else "Disabled")
    systemVolume()?.let { (used, total) -> line("Disk (/)", usage(used, total)) }
    h?.addresses?.forEach { (iface, addr) -> line("Local IP ($iface)", addr) }
    if (h?.addresses.isNullOrEmpty()) line("Address", address)
    line("Network", "${formatRate(rxRate)} down, ${formatRate(txRate)} up")
    line("Load", h?.load?.takeIf { it.isNotEmpty() }?.joinToString(", ") { "%.2f".format(Locale.US, it) })
    line("Processes", h?.processes?.toString())
    apps?.let { list -> line("Apps", "${list.size} (${list.count { it.state == AppState.Running }} running)") }
    line("Docker", h?.docker)
}

enum class Level { Good, Info, Warning, Critical }

/** One thing the report's summary says about how the server is doing. */
data class Finding(val level: Level, val text: String)

const val CPU_BUSY = 90.0
const val CPU_HOT_C = 80
const val CPU_CRITICAL_C = 90
const val MEMORY_FULL = 90.0
const val STORAGE_CRITICAL = 97.0
const val DRIVE_HOT_C = 55

/**
 * How the server is doing, worst first: problems to look at, then things to know. With no problem at all, a single
 * [Level.Good] finding says so.
 */
fun ServerReport.findings(): List<Finding> {
    val out = mutableListOf<Finding>()
    val s = stats
    if (s.cpuPercent >= CPU_BUSY) out += Finding(Level.Warning, "The CPU is busy, at ${pct(s.cpuPercent)}.")
    s.cpuTempC?.let { t ->
        when {
            t >= CPU_CRITICAL_C -> out += Finding(Level.Critical, "The CPU is very hot, at $t°C. Check the cooling.")
            t >= CPU_HOT_C -> out += Finding(Level.Warning, "The CPU is running hot, at $t°C.")
        }
    }
    if (s.memPercent >= MEMORY_FULL) out += Finding(Level.Warning, "Memory is nearly full, at ${pct(s.memPercent)}.")
    host?.let { h ->
        val cores = s.cpuCores
        val load5 = h.load.getOrNull(1)
        if (cores > 0 && load5 != null && load5 > cores) {
            out += Finding(Level.Warning, "The load average (%.2f) is above the number of cores (%d).".format(Locale.US, load5, cores))
        }
        val swapTotal = h.swapTotal ?: 0
        if (swapTotal > 0 && percentOf(h.swapUsed ?: 0, swapTotal) >= 50) {
            out += Finding(Level.Warning, "Swap is ${pct(percentOf(h.swapUsed ?: 0, swapTotal))} used, so memory is running short.")
        }
        if (h.failedUnits.isNotEmpty()) {
            out += Finding(Level.Warning, "${plural(h.failedUnits.size, "system service")} failed: ${h.failedUnits.joinToString(", ")}.")
        }
        if (h.rebootRequired) out += Finding(Level.Info, "The server needs a restart to finish installing updates.")
    }
    drives?.forEach { d ->
        val name = driveName(d)
        if (d.health == DriveHealth.Failing) out += Finding(Level.Critical, "$name reports a SMART failure. Back up its data and replace it.")
        d.temperatureC?.takeIf { it >= DRIVE_HOT_C }?.let { out += Finding(Level.Warning, "$name is hot, at $it°C.") }
        d.volumes.forEach { v ->
            when {
                v.percent >= STORAGE_CRITICAL -> out += Finding(Level.Critical, "${v.mountPoint} is almost out of space (${pct(v.percent)}, ${formatBytes(v.availBytes)} free).")
                v.percent >= STORAGE_FULL -> out += Finding(Level.Warning, "${v.mountPoint} is nearly full (${pct(v.percent)}, ${formatBytes(v.availBytes)} free).")
            }
        }
    }
    if (drives == null) {
        s.disk?.takeIf { it.percent >= STORAGE_FULL }?.let { out += Finding(Level.Warning, "The system disk is nearly full, at ${pct(it.percent)}.") }
    }
    apps?.let { list ->
        val down = list.filter { it.state != AppState.Running }
        if (down.isNotEmpty()) {
            out += Finding(Level.Info, "${plural(down.size, "app")} ${if (down.size == 1) "isn't" else "aren't"} running: ${down.joinToString(", ") { it.name }}.")
        }
        val updates = list.filter { it.updateAvailable }
        if (updates.isNotEmpty()) {
            out += Finding(Level.Info, "${plural(updates.size, "app update")} available: ${updates.joinToString(", ") { it.name }}.")
        }
    }
    val sorted = out.sortedByDescending { it.level }
    return if (out.none { it.level >= Level.Warning }) listOf(Finding(Level.Good, "Everything looks healthy.")) + sorted else sorted
}

/** How a drive is named in a report: its model when known, with its kernel name. */
internal fun driveName(d: Drive): String = when {
    d.kind == DriveKind.System -> "The system drive"
    d.model != null -> "${d.model} (${d.name})"
    else -> d.name
}

internal fun plural(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"

/** The saved file's name, e.g. `Hearth report - casaos - 2026-12-19 14.30.pdf`. Leaves out characters file names can't hold. */
fun reportFileName(serverName: String, atMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm").withZone(zone).format(Instant.ofEpochMilli(atMs))
    val safe = serverName.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "-").trim().take(60).ifBlank { "server" }
    return "Hearth report - $safe - $time.pdf"
}
