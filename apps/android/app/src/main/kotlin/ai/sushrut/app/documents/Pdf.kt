package ai.sushrut.app.documents

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import java.io.File

/**
 * Minimal A4 PDF writer: headings, label/value rows, paragraphs and bullets with automatic page breaks.
 * Text goes through StaticLayout so Bengali / Devanagari are shaped by the system fonts.
 */
class PdfWriter(private val footer: String) {
    private val doc = PdfDocument()
    private var page: PdfDocument.Page? = null
    private var y = 0f
    private var pageNo = 0

    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = Color.rgb(30, 34, 38) }
    private val muted = TextPaint(body).apply { color = Color.rgb(95, 104, 112); textSize = 9f }
    private val label = TextPaint(body).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); color = Color.rgb(60, 66, 72) }
    private val h1 = TextPaint(body).apply { textSize = 20f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); color = Color.rgb(14, 98, 92) }
    private val h2 = TextPaint(body).apply { textSize = 13f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
    private val rule = Paint().apply { color = Color.rgb(205, 212, 216); strokeWidth = 0.8f }

    private fun newPage() {
        finishPage()
        pageNo++
        page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
        y = M
    }

    private fun finishPage() {
        val p = page ?: return
        draw(footer + "   ·   " + pageNo, muted, M, H - M + 10f, W - 2 * M, onPage = p)
        doc.finishPage(p)
        page = null
    }

    private fun layout(text: String, paint: TextPaint, width: Float) =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.toInt()).setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(1.5f, 1f).build()

    private fun draw(text: String, paint: TextPaint, x: Float, top: Float, width: Float, onPage: PdfDocument.Page? = null): Float {
        val l = layout(text, paint, width)
        val p = onPage ?: page!!
        p.canvas.save(); p.canvas.translate(x, top); l.draw(p.canvas); p.canvas.restore()
        return l.height.toFloat()
    }

    private fun ensure(h: Float) { if (page == null || y + h > H - M - 18f) newPage() }

    fun title(text: String, subtitle: String? = null) = apply {
        ensure(40f)
        y += draw(text, h1, M, y, W - 2 * M) + 2f
        if (subtitle != null) y += draw(subtitle, muted, M, y, W - 2 * M)
        y += 6f; page!!.canvas.drawLine(M, y, W - M, y, rule); y += 10f
    }

    fun heading(text: String) = apply {
        ensure(36f); y += 6f
        y += draw(text, h2, M, y, W - 2 * M) + 4f
    }

    fun row(name: String, value: String) = apply {
        val lw = 130f
        val h = maxOf(layout(name, label, lw).height, layout(value, body, W - 2 * M - lw).height).toFloat()
        ensure(h)
        draw(name, label, M, y, lw); draw(value, body, M + lw, y, W - 2 * M - lw)
        y += h + 4f
    }

    fun paragraph(text: String, small: Boolean = false): PdfWriter {
        val paint = if (small) muted else body
        // Long text is split into lines so it can break across pages
        val lines = text.split("\n").filter { it.isNotBlank() }
        if (lines.isEmpty()) return this
        if (lines.size > 1) { lines.forEach { paragraph(it, small) }; return this }
        val h = layout(text, paint, W - 2 * M).height.toFloat()
        ensure(h)
        draw(text, paint, M, y, W - 2 * M); y += h + 6f
        return this
    }

    fun bullets(items: List<String>, empty: String) = apply {
        if (items.isEmpty()) { paragraph(empty, small = true); return@apply }
        items.forEach { paragraph("•  $it") }
    }

    /** Writes to the app's cache (shared through FileProvider) and closes the document. */
    fun save(ctx: Context, name: String): File {
        finishPage()
        val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val f = File(dir, name)
        f.outputStream().use { doc.writeTo(it) }
        doc.close()
        return f
    }

    private companion object { const val W = 595; const val H = 842; const val M = 42f }
}

/** Opens the share sheet for a file in cache/shared (WhatsApp, email, Drive, print…). */
fun shareFile(ctx: Context, file: File, mime: String, chooserTitle: String) {
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
