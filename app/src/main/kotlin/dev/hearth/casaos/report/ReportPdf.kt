package dev.hearth.casaos.report

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.PathParser
import dev.hearth.casaos.BuildConfig
import dev.hearth.casaos.R
import dev.hearth.casaos.data.AppState
import dev.hearth.casaos.data.Drive
import dev.hearth.casaos.data.DriveHealth
import dev.hearth.casaos.data.DriveKind
import dev.hearth.casaos.data.STORAGE_FULL
import dev.hearth.casaos.ui.components.formatBytes
import dev.hearth.casaos.ui.components.formatRate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A report saved on the phone, ready to open. */
data class SavedReport(val uri: Uri, val name: String)

/** Makes server reports and saves them as PDFs in Downloads/Hearth, where any PDF viewer can open them. */
class ServerReports(
    private val context: Context,
    private val source: ServerReportSource,
    /** The server's address in Hearth, e.g. `http://192.168.1.20`. */
    private val baseUrl: String,
) {
    /**
     * Reads the server, writes the PDF and returns where it was saved. Throws [dev.hearth.casaos.data.CasaException]
     * when the server can't be reached, and [IOException] when the file can't be saved.
     */
    suspend fun create(serverName: String): SavedReport {
        val address = baseUrl.toHttpUrlOrNull()?.host ?: baseUrl
        val report = try {
            source.collect(serverName, address, BuildConfig.VERSION_NAME)
        } finally {
            source.close() // a report is a one-off: don't keep the SSH login open
        }
        val name = reportFileName(serverName, report.createdAtMs)
        return withContext(Dispatchers.IO) { SavedReport(save(name) { ReportPdf(context).write(report, it) }, name) }
    }

    /** Writes a new file in Downloads/Hearth. A file that fails partway is removed. */
    private fun save(name: String, write: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, PDF)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Hearth")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (e: RuntimeException) {
            throw IOException("Couldn't create the file in Downloads", e)
        } ?: throw IOException("Couldn't create the file in Downloads")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Couldn't write to Downloads")
            out.use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw if (t is RuntimeException) IOException("Couldn't save the report", t) else t
        }
    }

    companion object {
        const val PDF = "application/pdf"
    }
}

/** Draws a [ServerReport] as an A4 PDF: a fastfetch-style overview, then a summary and the details. */
class ReportPdf(private val context: Context) {

    fun write(report: ServerReport, out: OutputStream) {
        val doc = PdfDocument()
        try {
            val sans = ResourcesCompat.getFont(context, R.font.google_sans_flex) ?: Typeface.SANS_SERIF
            val w = Writer(doc, Fonts(sans), footer = "Hearth server report · ${report.serverName}")
            w.newPage()
            w.header(report)
            w.fetch(report)
            w.summary(report)
            w.resources(report)
            w.storage(report)
            w.apps(report)
            w.closing(report)
            w.finish()
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }
}

// A4 in points.
private const val PAGE_W = 595
private const val PAGE_H = 842
private const val MARGIN = 40f
private const val CONTENT_W = PAGE_W - 2 * MARGIN
private const val BOTTOM = PAGE_H - 56f

private object Palette {
    val ink = Color.parseColor("#1B1F27")
    val muted = Color.parseColor("#5B6272")
    val rule = Color.parseColor("#E3E6EC")
    val track = Color.parseColor("#ECEEF2")
    val stripe = Color.parseColor("#F6F7F9")
    val note = Color.parseColor("#F3F4F7")
    val accent = Color.parseColor("#C4561A")
    val good = Color.parseColor("#1B6D3F")
    val info = Color.parseColor("#0061A4")
    val warning = Color.parseColor("#A35C00")
    val critical = Color.parseColor("#BA1A1A")

    // The fetch block is a terminal in Hearth's own dark colors.
    val panel = Color.parseColor("#10131A")
    val panelText = Color.parseColor("#E6E8EE")
    val panelKey = Color.parseColor("#FF8A4C")
    val flame = Color.parseColor("#FF8A4C")
    val flameGlow = Color.parseColor("#FFD2A8")

    /** The color blocks under the fetch lines, as fastfetch ends with the terminal's colors. */
    val blocks = listOf("#2A303D", "#FF6B6B", "#5FD48C", "#FFC857", "#5EB8FF", "#B69CFF", "#4CD9C0", "#E6E8EE").map(Color::parseColor)

    fun of(level: Level) = when (level) {
        Level.Good -> good
        Level.Info -> info
        Level.Warning -> warning
        Level.Critical -> critical
    }

    /** A usage bar turns amber when nearly full and red when almost out. */
    fun forPercent(p: Double) = when {
        p >= STORAGE_CRITICAL -> critical
        p >= STORAGE_FULL -> warning
        else -> accent
    }
}

private class Fonts(sans: Typeface) {
    val regular: Typeface = Typeface.create(sans, 400, false)
    val medium: Typeface = Typeface.create(sans, 500, false)
    val bold: Typeface = Typeface.create(sans, 700, false)
    val mono: Typeface = Typeface.MONOSPACE
    val monoBold: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
}

private fun paint(typeface: Typeface, size: Float, color: Int, spacing: Float = 0f) =
    TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = size
        this.color = color
        letterSpacing = spacing
    }

private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }

/** [text] cut short with an ellipsis to fit [width]. */
private fun fit(text: String, p: TextPaint, width: Float): String = TextUtils.ellipsize(text, p, width, TextUtils.TruncateAt.END).toString()

/** Lays the report out top to bottom, starting a new page when the next block doesn't fit. */
private class Writer(private val doc: PdfDocument, private val f: Fonts, private val footer: String) {
    private var page: PdfDocument.Page? = null
    private var number = 0
    private var y = MARGIN
    private val canvas: Canvas get() = page!!.canvas

    private val body = paint(f.regular, 10f, Palette.ink)
    private val bodyMuted = paint(f.regular, 9f, Palette.muted)
    private val label = paint(f.medium, 10f, Palette.ink)

    fun newPage() {
        page?.let(doc::finishPage)
        number++
        page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, number).create())
        y = MARGIN
        val p = paint(f.regular, 8f, Palette.muted)
        val base = PAGE_H - 28f
        canvas.drawRect(MARGIN, base - 14f, PAGE_W - MARGIN, base - 13.5f, fill(Palette.rule))
        canvas.drawText(fit(footer, p, CONTENT_W - 60), MARGIN, base, p)
        val n = "Page $number"
        canvas.drawText(n, PAGE_W - MARGIN - p.measureText(n), base, p)
    }

    /** Moves to a new page unless [height] more fits on this one. */
    private fun room(height: Float) {
        if (y + height > BOTTOM) newPage()
    }

    fun finish() {
        page?.let(doc::finishPage)
        page = null
    }

    private fun text(s: String, p: TextPaint, x: Float, top: Float) = canvas.drawText(s, x, top - p.ascent(), p)

    private fun lineHeight(p: TextPaint) = p.descent() - p.ascent()

    private fun wrapped(s: String, p: TextPaint, width: Float): StaticLayout =
        StaticLayout.Builder.obtain(s, 0, s.length, p, width.toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(2f, 1f)
            .build()

    private fun draw(layout: StaticLayout, x: Float, top: Float) {
        canvas.save()
        canvas.translate(x, top)
        layout.draw(canvas)
        canvas.restore()
    }

    /** A paragraph across the page. */
    private fun paragraph(s: String, p: TextPaint = body, gap: Float = 6f) {
        val l = wrapped(s, p, CONTENT_W)
        room(l.height.toFloat())
        draw(l, MARGIN, y)
        y += l.height + gap
    }

    private fun section(title: String, firstBlock: Float) {
        // Keeps a heading with the start of what it heads.
        room(48f + firstBlock)
        y += 22f
        val p = paint(f.bold, 13f, Palette.ink)
        text(title, p, MARGIN, y)
        y += lineHeight(p) + 4f
        canvas.drawRect(MARGIN, y, PAGE_W - MARGIN, y + 0.75f, fill(Palette.rule))
        y += 10f
    }

    fun header(r: ServerReport) {
        val kicker = paint(f.bold, 8.5f, Palette.accent, spacing = 0.12f)
        text("SERVER REPORT", kicker, MARGIN, y)
        y += lineHeight(kicker) + 4f
        val title = paint(f.bold, 24f, Palette.ink)
        text(fit(r.serverName, title, CONTENT_W), title, MARGIN, y)
        y += lineHeight(title) + 2f
        val meta = listOfNotNull(formatDate(r.createdAtMs), r.address, r.software).joinToString("  ·  ")
        val p = paint(f.regular, 10f, Palette.muted)
        text(fit(meta, p, CONTENT_W), p, MARGIN, y)
        y += lineHeight(p) + 16f
    }

    /** The overview: Hearth's flame where fastfetch has the distro's logo, then `label: value` lines and color blocks. */
    fun fetch(r: ServerReport) {
        val lines = r.fetchLines()
        val pad = 18f
        val logoW = 104f
        val lineH = 13.5f
        val keyP = paint(f.monoBold, 9f, Palette.panelKey)
        val valP = paint(f.mono, 9f, Palette.panelText)
        val textX = MARGIN + pad + logoW + 12f
        val textW = PAGE_W - MARGIN - pad - textX
        val textH = lineH * (lines.size + 2) + 10f + 11f
        val height = maxOf(textH, logoW + 16f) + pad * 2
        room(height)
        val top = y
        canvas.drawRoundRect(RectF(MARGIN, top, PAGE_W - MARGIN, top + height), 12f, 12f, fill(Palette.panel))
        drawFlame(MARGIN + pad, top + pad + 4f, logoW)

        var ly = top + pad
        val title = r.fetchTitle()
        text(fit(title, keyP, textW), keyP, textX, ly)
        ly += lineH
        text("-".repeat(title.length.coerceIn(4, (textW / valP.measureText("-")).toInt())), valP, textX, ly)
        ly += lineH
        for ((key, value) in lines) {
            val k = "$key: "
            text(k, keyP, textX, ly)
            val kw = keyP.measureText(k)
            text(fit(value, valP, textW - kw), valP, textX + kw, ly)
            ly += lineH
        }
        ly += 10f
        Palette.blocks.forEachIndexed { i, c ->
            val x = textX + i * 18f
            canvas.drawRect(x, ly, x + 18f, ly + 11f, fill(c))
        }
        y = top + height + 4f
    }

    /** The flame from Hearth's icon, drawn as paths so it stays sharp at any zoom. */
    private fun drawFlame(left: Float, top: Float, size: Float) {
        // The icon's paths sit in a 108-unit square; the flame spans x 36..72 and y 22..78 of it.
        val scale = size / 60f
        canvas.save()
        canvas.translate(left + size / 2f - 54f * scale, top - 22f * scale)
        canvas.scale(scale, scale)
        canvas.drawPath(PathParser.createPathFromPathData(FLAME_OUTER), fill(Palette.flame))
        canvas.drawPath(PathParser.createPathFromPathData(FLAME_INNER), fill(Palette.flameGlow))
        canvas.restore()
    }

    fun summary(r: ServerReport) {
        val findings = r.findings()
        section("Summary", 20f)
        for (finding in findings) {
            val l = wrapped(finding.text, body, CONTENT_W - 18f)
            room(l.height + 6f)
            canvas.drawCircle(MARGIN + 4.5f, y + lineHeight(body) / 2f, 4f, fill(Palette.of(finding.level)))
            draw(l, MARGIN + 18f, y)
            y += l.height + 7f
        }
        if (r.host == null) {
            val why = r.hostNote?.let { " $it" }.orEmpty()
            val l = wrapped("System details like the OS, kernel, load and failed services come over SSH, so they aren't in this report.$why", bodyMuted, CONTENT_W - 24f)
            val h = l.height + 16f
            room(h + 6f)
            y += 4f
            canvas.drawRoundRect(RectF(MARGIN, y, PAGE_W - MARGIN, y + h), 8f, 8f, fill(Palette.note))
            draw(l, MARGIN + 12f, y + 8f)
            y += h + 4f
        }
    }

    fun resources(r: ServerReport) {
        val s = r.stats
        section("Resources", 28f)
        val cpu = buildString {
            append(pct(s.cpuPercent))
            if (s.cpuCores > 0) append(" of ${plural(s.cpuCores, "core")}")
            s.cpuTempC?.let { append(", $it°C") }
        }
        bar("CPU", cpu, s.cpuPercent, if (s.cpuPercent >= CPU_BUSY) Palette.warning else Palette.accent)
        if (s.memTotal > 0) bar("Memory", usage(s.memUsed, s.memTotal), s.memPercent, if (s.memPercent >= MEMORY_FULL) Palette.warning else Palette.accent)
        r.host?.let { h ->
            val total = h.swapTotal ?: 0
            val used = h.swapUsed ?: 0
            if (total > 0) bar("Swap", usage(used, total), used * 100.0 / total, Palette.accent)
        }
        r.systemVolume()?.let { (used, total) ->
            val p = if (total > 0) used * 100.0 / total else 0.0
            bar("System disk", usage(used, total), p, Palette.forPercent(p))
        }
        pair("Network", "${formatRate(r.rxRate)} down, ${formatRate(r.txRate)} up")
        r.host?.load?.takeIf { it.size == 3 }?.let { l ->
            pair("Load average", "%.2f, %.2f, %.2f  (1, 5 and 15 minutes)".format(java.util.Locale.US, l[0], l[1], l[2]))
        }
        r.host?.uptimeSec?.let { pair("Up for", formatUptime(it)) }
    }

    /** A labelled usage bar: label on the left, the bar, and what it shows on the right. */
    private fun bar(name: String, value: String, percent: Double, color: Int, labelPaint: TextPaint = label) {
        val rowH = 22f
        room(rowH)
        val labelW = 96f
        val valueW = 170f
        val mid = y + rowH / 2f - 4f
        text(fit(name, labelPaint, labelW - 8f), labelPaint, MARGIN, mid - lineHeight(labelPaint) / 2f)
        val barL = MARGIN + labelW
        val barR = PAGE_W - MARGIN - valueW - 10f
        val barTop = mid - 4f
        canvas.drawRoundRect(RectF(barL, barTop, barR, barTop + 8f), 4f, 4f, fill(Palette.track))
        val frac = (percent / 100.0).coerceIn(0.0, 1.0).toFloat()
        if (frac > 0f) canvas.drawRoundRect(RectF(barL, barTop, barL + maxOf(8f, (barR - barL) * frac), barTop + 8f), 4f, 4f, fill(color))
        val v = fit(value, bodyMuted, valueW)
        text(v, bodyMuted, PAGE_W - MARGIN - bodyMuted.measureText(v), mid - lineHeight(bodyMuted) / 2f)
        y += rowH
    }

    /** A label and a line of text, lined up with the bars. */
    private fun pair(name: String, value: String) {
        val l = wrapped(value, body, CONTENT_W - 96f)
        room(l.height + 8f)
        text(name, label, MARGIN, y)
        draw(l, MARGIN + 96f, y)
        y += l.height + 8f
    }

    fun storage(r: ServerReport) {
        val drives = r.drives
        section("Storage", if (drives.isNullOrEmpty()) 14f else 40f)
        when {
            drives == null -> return paragraph("The server didn't say which drives it has.", bodyMuted)
            drives.isEmpty() -> return paragraph("The server reported no drives.", bodyMuted)
        }
        drives.forEachIndexed { i, d ->
            if (i > 0) y += 8f
            val title = paint(f.bold, 10.5f, Palette.ink)
            room(lineHeight(title) + 18f + 22f * d.volumes.size.coerceAtMost(3))
            text(fit(driveTitle(d), title, CONTENT_W), title, MARGIN, y)
            y += lineHeight(title) + 2f
            // The details, with the health in its own color.
            var x = MARGIN
            for ((part, color) in driveDetails(d)) {
                val p = paint(f.regular, 9f, color)
                val sep = if (x > MARGIN) "  ·  " else ""
                if (sep.isNotEmpty()) {
                    text(sep, bodyMuted, x, y)
                    x += bodyMuted.measureText(sep)
                }
                text(part, p, x, y)
                x += p.measureText(part)
            }
            y += lineHeight(bodyMuted) + 6f
            if (d.volumes.isEmpty()) paragraph("Not mounted", bodyMuted, gap = 2f)
            for (v in d.volumes) {
                val free = "${formatBytes(v.availBytes)} free"
                bar(v.mountPoint, "${usage(v.usedBytes, v.totalBytes)}, $free", v.percent, Palette.forPercent(v.percent), bodyMuted)
            }
        }
    }

    fun apps(r: ServerReport) {
        val apps = r.apps
        section("Apps", if (apps.isNullOrEmpty()) 14f else 40f)
        when {
            apps == null -> return paragraph("The server didn't list its apps.", bodyMuted)
            apps.isEmpty() -> return paragraph("No apps are installed.", bodyMuted)
        }
        val running = apps.count { it.state == AppState.Running }
        val updates = apps.count { it.updateAvailable }
        paragraph(
            "${plural(apps.size, "app")}, $running running" + if (updates > 0) ", ${plural(updates, "update")} available." else ".",
            bodyMuted,
            gap = 8f,
        )
        // Name, status, image, update.
        val cols = floatArrayOf(MARGIN, MARGIN + 170f, MARGIN + 250f, PAGE_W - MARGIN - 62f)
        val rowH = 18f
        val head = paint(f.bold, 8f, Palette.muted, spacing = 0.06f)
        fun headerRow() {
            listOf("APP", "STATUS", "IMAGE", "UPDATE").forEachIndexed { i, h -> text(h, head, cols[i] + 6f, y + 3f) }
            y += rowH
        }
        room(rowH * 2)
        headerRow()
        apps.forEachIndexed { i, app ->
            if (y + rowH > BOTTOM) {
                newPage()
                headerRow()
            }
            if (i % 2 == 0) canvas.drawRoundRect(RectF(MARGIN, y, PAGE_W - MARGIN, y + rowH), 4f, 4f, fill(Palette.stripe))
            val ty = y + (rowH - lineHeight(body)) / 2f
            text(fit(app.name, label, cols[1] - cols[0] - 12f), label, cols[0] + 6f, ty)
            val (status, color) = when (app.state) {
                AppState.Running -> "Running" to Palette.good
                AppState.Stopped -> "Stopped" to Palette.warning
                AppState.Restarting -> "Restarting" to Palette.info
                AppState.Unknown -> (app.rawStatus.ifBlank { "Unknown" }.replaceFirstChar { it.uppercase() }) to Palette.muted
            }
            val sp = paint(f.medium, 9.5f, color)
            text(fit(status, sp, cols[2] - cols[1] - 12f), sp, cols[1] + 6f, ty)
            val ip = paint(f.mono, 8f, Palette.muted)
            text(fit(app.image ?: "—", ip, cols[3] - cols[2] - 12f), ip, cols[2] + 6f, y + (rowH - lineHeight(ip)) / 2f)
            if (app.updateAvailable) text("Available", paint(f.medium, 9.5f, Palette.accent), cols[3] + 6f, ty)
            y += rowH
        }
    }

    fun closing(r: ServerReport) {
        y += 18f
        paragraph(
            "Made by Hearth ${r.appVersion} on ${formatDate(r.createdAtMs)}. The readings are a snapshot of that moment; " +
                "network speeds are averaged over one second.",
            bodyMuted,
        )
    }
}

private fun driveTitle(d: Drive): String = when {
    d.kind == DriveKind.System -> "System drive"
    d.model != null -> "${d.model}  (${d.name})"
    else -> d.name
}

/** A drive's kind, size, health and temperature, each with its color. */
private fun driveDetails(d: Drive): List<Pair<String, Int>> = buildList {
    add(d.kind.label to Palette.muted)
    if (d.sizeBytes > 0) add(formatBytes(d.sizeBytes) to Palette.muted)
    when (d.health) {
        DriveHealth.Healthy -> if (d.kind != DriveKind.System && d.kind != DriveKind.Usb) add("Health OK" to Palette.good)
        DriveHealth.Failing -> add("SMART failure" to Palette.critical)
        DriveHealth.Unknown -> Unit
    }
    d.temperatureC?.let { add("$it°C" to if (it >= DRIVE_HOT_C) Palette.warning else Palette.muted) }
}

private fun formatDate(ms: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(ms))

// The flame from res/drawable/ic_launcher_foreground.xml.
private const val FLAME_OUTER = "M54,22 C60,32 72,40 72,57 C72,69 64,78 54,78 C44,78 36,69 36,57 C36,49 40,44 44,40 C44,46 47,49 50,50 C48,42 50,30 54,22 Z"
private const val FLAME_INNER = "M54,50 C58,56 63,59 63,66 C63,72 59,76 54,76 C49,76 45,72 45,66 C45,61 48,58 50,56 C51,59 52,60 53,61 C52,57 52,53 54,50 Z"
