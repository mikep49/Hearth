package dev.hearth.casaos

import dev.hearth.casaos.data.AppState
import dev.hearth.casaos.data.DiskStats
import dev.hearth.casaos.data.Drive
import dev.hearth.casaos.data.DriveHealth
import dev.hearth.casaos.data.DriveKind
import dev.hearth.casaos.data.InstalledApp
import dev.hearth.casaos.data.SystemStats
import dev.hearth.casaos.data.Volume
import dev.hearth.casaos.report.HostInfo
import dev.hearth.casaos.report.Level
import dev.hearth.casaos.report.ServerReport
import dev.hearth.casaos.report.cleanHardwareName
import dev.hearth.casaos.report.fetchLines
import dev.hearth.casaos.report.fetchTitle
import dev.hearth.casaos.report.findings
import dev.hearth.casaos.report.formatUptime
import dev.hearth.casaos.report.parseHostInfo
import dev.hearth.casaos.report.reportFileName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class ServerReportTest {

    private val gb = 1024L * 1024 * 1024

    private fun stats(cpu: Double = 12.0, temp: Int? = 45, memUsed: Long = 4 * gb) = SystemStats(
        cpuPercent = cpu,
        cpuCores = 4,
        cpuTempC = temp,
        cpuModel = "Intel(R) Core(TM) i5-8500T CPU @ 2.10GHz",
        memTotal = 16 * gb,
        memUsed = memUsed,
        memPercent = memUsed * 100.0 / (16 * gb),
        disk = DiskStats(256 * gb, 64 * gb),
        netRxBytes = 0,
        netTxBytes = 0,
        sampledAtMs = 0,
    )

    private fun app(name: String, state: AppState = AppState.Running, update: Boolean = false) = InstalledApp(
        id = name.lowercase(), name = name, tagline = null, category = null, iconUrl = null, state = state,
        rawStatus = state.name.lowercase(), updateAvailable = update, webPort = null, webPath = "/", scheme = "http",
    )

    private fun report(
        stats: SystemStats = stats(),
        drives: List<Drive>? = emptyList(),
        apps: List<InstalledApp>? = listOf(app("Jellyfin")),
        host: HostInfo? = null,
    ) = ServerReport(
        serverName = "casaos", address = "192.168.1.20", createdAtMs = 0, software = "CasaOS 0.4.15", stats = stats,
        rxRate = 2048, txRate = 512, drives = drives, apps = apps, host = host, hostNote = null, appVersion = "2.4.0",
    )

    @Test
    fun readsTheHostScriptOutput() {
        val info = parseHostInfo(
            """
            user=mike
            hostname=nas
            os=Debian GNU/Linux 12 (bookworm)
            host=Raspberry Pi 4 Model B Rev 1.4
            kernel=Linux 6.1.0-rpi7-rpi-v8
            arch=aarch64
            uptime=273600.52
            load=0.52 0.48 0.40
            swap=2097148 1048574
            pkg.dpkg=1234
            pkg.snap=0
            pkg.flatpak=3
            shell=bash
            gpu= Intel Corporation UHD Graphics 620 (rev 02)
            ip=eth0 192.168.1.20/24
            ip=docker0 172.17.0.1/16
            ip=br-6fc4374490a4 172.24.0.1/16
            ip=casaos0 192.168.123.1/24
            ip=tailscale0 100.64.0.2/32
            processes=212
            docker=Docker version 27.3.1, build ce12230
            failed=nfs-server.service
            reboot=yes
            not a line
            """.trimIndent(),
        )
        assertEquals("mike", info.user)
        assertEquals("nas", info.hostname)
        assertEquals("Debian GNU/Linux 12 (bookworm)", info.os)
        assertEquals("Raspberry Pi 4 Model B Rev 1.4", info.host)
        assertEquals(273600L, info.uptimeSec)
        assertEquals(listOf(0.52, 0.48, 0.40), info.load)
        assertEquals(2097148L * 1024, info.swapTotal)
        assertEquals((2097148L - 1048574) * 1024, info.swapUsed)
        assertEquals(mapOf("dpkg" to 1234, "flatpak" to 3), info.packages)
        assertEquals("Intel Corporation UHD Graphics 620", info.gpu)
        assertEquals(listOf("eth0" to "192.168.1.20/24", "tailscale0" to "100.64.0.2/32"), info.addresses)
        assertEquals(212, info.processes)
        assertEquals("27.3.1", info.docker)
        assertEquals(listOf("nfs-server.service"), info.failedUnits)
        assertTrue(info.rebootRequired)
    }

    @Test
    fun leavesOutPlaceholderMachineNames() {
        assertNull(parseHostInfo("host=System manufacturer System Product Name To Be Filled By O.E.M.").host)
        assertNull(parseHostInfo("host= ").host)
        assertEquals("Dell Inc. OptiPlex 3070", parseHostInfo("host=Dell Inc.   OptiPlex 3070").host)
    }

    @Test
    fun emptyOutputMeansNothingKnown() {
        val info = parseHostInfo("")
        assertNull(info.os)
        assertNull(info.swapTotal)
        assertTrue(info.addresses.isEmpty())
        assertFalse(info.rebootRequired)
    }

    @Test
    fun formatsUptimeLikeFastfetch() {
        assertEquals("0 mins", formatUptime(30))
        assertEquals("1 min", formatUptime(60))
        assertEquals("1 hour", formatUptime(3600))
        assertEquals("3 days, 4 hours, 12 mins", formatUptime(3 * 86400 + 4 * 3600 + 12 * 60 + 5))
        assertEquals("1 day, 1 min", formatUptime(86400 + 60))
    }

    @Test
    fun cleansCpuNames() {
        assertEquals("Intel Core i5-8500T", cleanHardwareName("Intel(R) Core(TM) i5-8500T CPU @ 2.10GHz"))
        assertEquals("AMD Ryzen 5 5600G with Radeon Graphics", cleanHardwareName("AMD Ryzen 5 5600G with Radeon Graphics"))
    }

    @Test
    fun fetchBlockWithoutSsh() {
        val r = report()
        assertEquals("casaos", r.fetchTitle())
        val lines = r.fetchLines().toMap()
        assertEquals("CasaOS 0.4.15", lines["Server"])
        assertEquals("Intel Core i5-8500T (4) @ 45°C", lines["CPU"])
        assertEquals("192.168.1.20", lines["Address"])
        assertEquals("1 (1 running)", lines["Apps"])
        assertTrue("Disk (/)" in lines)
        assertFalse("Kernel" in lines)
        assertFalse("Uptime" in lines)
    }

    @Test
    fun fetchBlockWithSsh() {
        val host = parseHostInfo(
            "user=mike\nhostname=nas\nos=Debian GNU/Linux 12 (bookworm)\narch=x86_64\nkernel=Linux 6.1.0\n" +
                "uptime=3600\nswap=0 0\npkg.dpkg=900\nip=eth0 192.168.1.20/24\n",
        )
        val r = report(host = host)
        assertEquals("mike@nas", r.fetchTitle())
        val lines = r.fetchLines()
        assertEquals(listOf("OS", "Kernel", "Uptime", "Packages"), lines.take(4).map { it.first })
        val map = lines.toMap()
        assertEquals("Debian GNU/Linux 12 (bookworm) x86_64", map["OS"])
        assertEquals("900 (dpkg)", map["Packages"])
        assertEquals("Disabled", map["Swap"])
        assertEquals("192.168.1.20/24", map["Local IP (eth0)"])
        assertFalse("Address" in map)
    }

    @Test
    fun aHealthyServerSaysSo() {
        val f = report().findings()
        assertEquals(Level.Good, f.first().level)
        assertEquals(1, f.size)
    }

    @Test
    fun healthyStillListsThingsToKnow() {
        val f = report(apps = listOf(app("Jellyfin"), app("Plex", AppState.Stopped), app("Immich", update = true))).findings()
        assertEquals(Level.Good, f.first().level)
        assertTrue(f.any { it.level == Level.Info && "Plex" in it.text && "isn't running" in it.text })
        assertTrue(f.any { it.level == Level.Info && "1 app update available: Immich" in it.text })
    }

    @Test
    fun problemsComeWorstFirst() {
        val failing = Drive(
            "sda", "WDC WD40EFRX", 4000 * gb, DriveKind.Hdd, DriveHealth.Failing, 41,
            listOf(Volume("/DATA", 100 * gb, 2 * gb, "ext4")),
        )
        val f = report(stats = stats(cpu = 95.0, temp = 85, memUsed = 15 * gb), drives = listOf(failing)).findings()
        assertTrue(f.none { it.level == Level.Good })
        assertEquals(Level.Critical, f.first().level)
        assertTrue(f.any { "WDC WD40EFRX (sda) reports a SMART failure" in it.text })
        assertTrue(f.any { "/DATA is almost out of space" in it.text })
        assertTrue(f.any { "CPU is busy" in it.text })
        assertTrue(f.any { "running hot, at 85°C" in it.text })
        assertTrue(f.any { "Memory is nearly full" in it.text })
        assertEquals(f.sortedByDescending { it.level }, f)
    }

    @Test
    fun sshFindings() {
        val host = parseHostInfo("load=6.0 5.5 5.0\nswap=1000 100\nfailed=smbd.service\nreboot=yes")
        val f = report(host = host).findings()
        assertTrue(f.any { "load average (5.50) is above the number of cores (4)" in it.text })
        assertTrue(f.any { "Swap is 90% used" in it.text })
        assertTrue(f.any { "1 system service failed: smbd.service" in it.text })
        assertTrue(f.any { it.level == Level.Info && "needs a restart" in it.text })
    }

    @Test
    fun withoutDrivesTheSystemDiskIsStillChecked() {
        val full = stats().copy(disk = DiskStats(100 * gb, 95 * gb))
        assertTrue(report(stats = full, drives = null).findings().any { "system disk is nearly full" in it.text })
    }

    @Test
    fun fileNamesAreSafe() {
        val at = 1_797_000_000_000L // 2026-12-11 14.40 UTC
        assertEquals("Hearth report - casaos - 2026-12-11 14.40.pdf", reportFileName("casaos", at, ZoneOffset.UTC))
        assertEquals("Hearth report - my-nas- home - 2026-12-11 14.40.pdf", reportFileName("my/nas: home", at, ZoneOffset.UTC))
        assertEquals("Hearth report - server - 2026-12-11 14.40.pdf", reportFileName("  ", at, ZoneOffset.UTC))
    }
}
