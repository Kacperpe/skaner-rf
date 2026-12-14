package pl.kacperpe.skanerrf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.View

/** Wykres liniowy ostatnich N próbek (jedna lub dwie serie). */
class LineGraph(ctx: Context, var minY: Float, var maxY: Float, private val capacity: Int = 200) : View(ctx) {
    private val a = ArrayDeque<Float>()
    private val b = ArrayDeque<Float>()
    var unit = ""
    private val pa = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT; strokeWidth = ctx.dp(2).toFloat(); style = Paint.Style.STROKE }
    private val pb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.OK; strokeWidth = ctx.dp(2).toFloat(); style = Paint.Style.STROKE }
    private val grid = Paint().apply { color = Color.argb(50, 255, 255, 255) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.TEXT2; textSize = ctx.dp(10).toFloat() }

    init { background = Ui.rounded(Ui.SURFACE, 16, ctx) }

    fun add(v: Float, v2: Float? = null) {
        a.addLast(v); if (a.size > capacity) a.removeFirst()
        if (v2 != null) { b.addLast(v2); if (b.size > capacity) b.removeFirst() }
        invalidate()
    }

    fun clear() { a.clear(); b.clear(); invalidate() }

    override fun onDraw(c: Canvas) {
        val pad = context.dp(8).toFloat()
        val w = width - 2 * pad; val h = height - 2 * pad
        fun y(v: Float) = pad + h - ((v.coerceIn(minY, maxY) - minY) / (maxY - minY)) * h
        for (i in 0..4) {
            val v = minY + (maxY - minY) * i / 4
            c.drawLine(pad, y(v), pad + w, y(v), grid)
            c.drawText("%.0f%s".format(v, unit), pad + 2, y(v) - 3, txt)
        }
        fun draw(s: ArrayDeque<Float>, p: Paint) {
            if (s.size < 2) return
            val path = Path()
            s.forEachIndexed { i, v ->
                val x = pad + w * i / (capacity - 1)
                if (i == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
            }
            c.drawPath(path, p)
        }
        draw(a, pa); draw(b, pb)
    }
}

/** Słupki (np. siła sygnału satelitów). */
class BarsView(ctx: Context) : View(ctx) {
    data class Bar(val label: String, val value: Float, val color: Int)
    var bars: List<Bar> = emptyList()
        set(v) { field = v; invalidate() }
    var maxV = 55f
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.TEXT2; textSize = ctx.dp(9).toFloat(); textAlign = Paint.Align.CENTER }

    init { background = Ui.rounded(Ui.SURFACE, 16, ctx) }

    override fun onDraw(c: Canvas) {
        if (bars.isEmpty()) return
        val pad = context.dp(8).toFloat()
        val w = width - 2 * pad; val h = height - 2 * pad - context.dp(12)
        val bw = w / bars.size
        bars.forEachIndexed { i, b ->
            val bh = (b.value / maxV).coerceIn(0f, 1f) * h
            p.color = b.color
            val x = pad + i * bw
            c.drawRoundRect(x + bw * 0.15f, pad + h - bh, x + bw * 0.85f, pad + h, 6f, 6f, p)
            c.drawText(b.label, x + bw / 2, pad + h + context.dp(11), txt)
        }
    }
}

/** Spektrogram przewijany w lewo; jedna kolumna = jedno widmo. */
class SpectrogramView(ctx: Context) : View(ctx) {
    private var bmp: Bitmap? = null
    var minHz = 0f
    var maxHz = 24000f
    var markFrom = 17500f
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = ctx.dp(10).toFloat() }
    private val mark = Paint().apply { color = Color.argb(160, 255, 153, 0); strokeWidth = 2f }

    init { background = Ui.rounded(Color.BLACK, 16, ctx) }

    /** db – widmo w dB (0..binCount), sampleRate – do przeliczenia binów na Hz. */
    fun push(db: FloatArray, sampleRate: Int) {
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        val b = bmp?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp = it }
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val shift = 2
        for (y in 0 until h) System.arraycopy(px, y * w + shift, px, y * w, w - shift)
        val nyq = sampleRate / 2f
        for (y in 0 until h) {
            val hz = maxHz - (maxHz - minHz) * y / h
            val bin = (hz / nyq * (db.size - 1)).toInt().coerceIn(0, db.size - 1)
            val v = ((db[bin] + 100f) / 70f).coerceIn(0f, 1f)
            val col = heat(v)
            for (s in 0 until shift) px[y * w + w - shift + s] = col
        }
        b.setPixels(px, 0, w, 0, 0, w, h)
        invalidate()
    }

    private fun heat(v: Float): Int {
        val r = (255 * (v * 2).coerceIn(0f, 1f)).toInt()
        val g = (255 * (v * 2 - 0.6f).coerceIn(0f, 1f)).toInt()
        val bl = (255 * (0.5f - v).coerceIn(0f, 0.5f) * 1.2f).toInt() + (255 * (v - 0.8f).coerceIn(0f, 0.2f) * 5).toInt()
        return Color.rgb(r, g, bl.coerceIn(0, 255))
    }

    override fun onDraw(c: Canvas) {
        bmp?.let { c.drawBitmap(it, null, Rect(0, 0, width, height), null) }
        val y = height * (maxHz - markFrom) / (maxHz - minHz)
        c.drawLine(0f, y, width.toFloat(), y, mark)
        for (k in listOf(5000, 10000, 15000, 20000)) {
            if (k < minHz || k > maxHz) continue
            val yy = height * (maxHz - k) / (maxHz - minHz)
            c.drawText("${k / 1000} kHz", 6f, yy - 2, txt)
        }
    }
}
