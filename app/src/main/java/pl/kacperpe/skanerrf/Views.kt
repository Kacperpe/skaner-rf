package pl.kacperpe.skanerrf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import kotlin.math.min

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun themeTextColor(ctx: Context): Int {
    val a = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
    val c = a.getColor(0, Color.GRAY); a.recycle(); return c
}

/** Wykres RSSI w czasie (ostatnie 2 minuty). */
class RssiGraphView(ctx: Context) : View(ctx) {
    var samples: List<Pair<Long, Int>> = emptyList()
        set(v) { field = v; invalidate() }
    private val windowMs = 120_000L
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 152, 0); strokeWidth = ctx.dp(2).toFloat(); style = Paint.Style.STROKE }
    private val grid = Paint().apply { color = Color.argb(70, 128, 128, 128); strokeWidth = 1f; pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = themeTextColor(ctx); textSize = ctx.dp(10).toFloat() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val lo = -100; val hi = -20
        fun y(r: Int) = h - (r.coerceIn(lo, hi) - lo).toFloat() / (hi - lo) * h
        for (r in listOf(-90, -70, -50, -30)) {
            c.drawLine(0f, y(r), w, y(r), grid)
            c.drawText("$r", 4f, y(r) - 4f, text)
        }
        if (samples.isEmpty()) return
        val now = System.currentTimeMillis()
        val p = Path()
        var first = true
        for ((t, r) in samples) {
            if (now - t > windowMs) continue
            val x = w - (now - t).toFloat() / windowMs * w
            if (first) { p.moveTo(x, y(r)); first = false } else p.lineTo(x, y(r))
        }
        c.drawPath(p, line)
    }
}

/** Wykres zajętości kanałów Wi-Fi dla jednego pasma. */
class ChannelView(ctx: Context) : View(ctx) {
    data class Ap(val name: String, val center: Int, val width: Int, val rssi: Int, val color: Int)

    var range = 2400 to 2490
    var ticks: List<Pair<Int, String>> = emptyList()
    var aps: List<Ap> = emptyList()
        set(v) { field = v; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(2).toFloat() }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = themeTextColor(ctx); textSize = ctx.dp(10).toFloat() }
    private val grid = Paint().apply { color = Color.argb(60, 128, 128, 128) }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat() - context.dp(16)
        val (f0, f1) = range
        fun x(f: Int) = (f - f0).toFloat() / (f1 - f0) * w
        fun y(r: Int) = h - (r.coerceIn(-100, -20) + 100).toFloat() / 80f * h
        for ((f, label) in ticks) {
            c.drawLine(x(f), 0f, x(f), h, grid)
            c.drawText(label, x(f) - text.measureText(label) / 2, h + context.dp(13), text)
        }
        for (r in listOf(-90, -70, -50, -30)) c.drawText("$r", 2f, y(r), text)
        for (ap in aps.sortedBy { it.rssi }) {
            val l = x(ap.center - ap.width / 2); val r = x(ap.center + ap.width / 2); val top = y(ap.rssi)
            val p = Path().apply {
                moveTo(l, h)
                cubicTo(l + (r - l) * 0.1f, top, l + (r - l) * 0.2f, top, (l + r) / 2, top)
                cubicTo(l + (r - l) * 0.8f, top, l + (r - l) * 0.9f, top, r, h)
            }
            fill.color = Color.argb(40, Color.red(ap.color), Color.green(ap.color), Color.blue(ap.color))
            stroke.color = ap.color
            c.drawPath(p, fill); c.drawPath(p, stroke)
            val lbl = ap.name.take(14)
            c.drawText(lbl, max(0f, min(w - text.measureText(lbl), (l + r) / 2 - text.measureText(lbl) / 2)), top - 4, text)
        }
    }
}

/** Prosta lista dwuliniowa używana w historii i logu DNS. */
class TwoLineAdapter(private val onClick: ((Int) -> Unit)? = null) : RecyclerView.Adapter<TwoLineAdapter.VH>() {
    data class Item(val title: String, val sub: String, val highlight: Boolean = false)
    var items: List<Item> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val root: View = v.findViewById(R.id.root)
        val title: TextView = v.findViewById(R.id.title)
        val rssi: TextView = v.findViewById(R.id.rssi)
        val line2: TextView = v.findViewById(R.id.line2)
        val line3: TextView = v.findViewById(R.id.line3)
    }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        VH(LayoutInflater.from(p.context).inflate(R.layout.item_device, p, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val it = items[pos]
        h.title.text = it.title
        h.rssi.text = ""
        h.line2.visibility = View.GONE
        h.line3.text = it.sub
        h.line3.maxLines = 14
        for (id in intArrayOf(R.id.deviceType, R.id.signal, R.id.seen)) h.root.findViewById<View>(id).visibility = View.GONE
        h.root.setBackgroundResource(if (it.highlight) R.drawable.rf_card_watch else R.drawable.rf_card)
        h.root.setOnClickListener { onClick?.invoke(h.bindingAdapterPosition) }
    }
}
