package pl.kacperpe.skanerrf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

data class SignalSample(val time: Long, val rssi: Int?)

/** Przebieg RSSI wykrytych urządzeń w czasie – to nie jest moc widmowa RF. */
class SignalChart @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) : View(context, attrs, defStyleAttr) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val scaled = resources.displayMetrics.scaledDensity
    private val grid = ContextCompat.getColor(context, R.color.rf_border)
    private val muted = ContextCompat.getColor(context, R.color.rf_muted)
    private val accent = ContextCompat.getColor(context, R.color.rf_primary)
    private var data = emptyList<SignalSample>()
    private var end = 0L

    fun update(samples: List<SignalSample>, now: Long) {
        data = samples.toList(); end = now
        contentDescription = data.lastOrNull()?.rssi?.let { "Najsilniejszy ostatni sygnał: $it dBm" } ?: "Brak próbek sygnału"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 43 * density; val right = width - 12 * density
        val top = 14 * density; val bottom = height - 27 * density
        if (right <= left || bottom <= top) return
        fun x(t: Long) = left + ((t - (end - 60000)) / 60000f).coerceIn(0f, 1f) * (right - left)
        fun y(r: Int) = top + (-r / 130f).coerceIn(0f, 1f) * (bottom - top)
        paint.style = Paint.Style.FILL; paint.typeface = Ui.monoTf(context); paint.textSize = 10 * scaled
        for (r in listOf(0, -30, -60, -90, -120)) {
            paint.color = grid; paint.strokeWidth = density; canvas.drawLine(left, y(r), right, y(r), paint)
            paint.color = muted; paint.textAlign = Paint.Align.RIGHT; canvas.drawText("$r", left - 5 * density, y(r) + 3 * density, paint)
        }
        for (seconds in listOf(60, 45, 30, 15, 0)) {
            val px = x(end - seconds * 1000L)
            paint.color = grid; canvas.drawLine(px, top, px, bottom, paint)
            paint.color = muted; paint.textAlign = Paint.Align.CENTER; canvas.drawText(if (seconds == 0) "teraz" else "−${seconds}s", px, bottom + 17 * density, paint)
        }
        paint.color = accent; paint.strokeWidth = 2 * density; paint.strokeJoin = Paint.Join.ROUND
        val path = Path(); var previous: SignalSample? = null
        for (sample in data) {
            val value = sample.rssi
            if (value == null) { previous = null; continue }
            val px = x(sample.time); val py = y(value)
            val prev = previous
            if (prev == null || sample.time - prev.time > 2500) path.moveTo(px, py) else path.lineTo(px, py)
            paint.style = Paint.Style.FILL; canvas.drawCircle(px, py, 1.7f * density, paint)
            previous = sample
        }
        paint.style = Paint.Style.STROKE; canvas.drawPath(path, paint); paint.style = Paint.Style.FILL
        if (data.none { it.rssi != null }) {
            paint.color = muted; paint.textAlign = Paint.Align.CENTER; paint.textSize = 12 * scaled
            canvas.drawText("Brak próbek sygnału", (left + right) / 2, (top + bottom) / 2, paint)
        }
    }
}
