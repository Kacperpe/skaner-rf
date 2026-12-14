package pl.kacperpe.skanerrf

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.abs
import kotlin.math.sqrt

class MagnetActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var sm: SensorManager
    private lateinit var big: TextView
    private lateinit var sub: TextView
    private lateinit var graph: LineGraph
    private var baseline: Float? = null
    private var smooth = 0f
    private var sound = false
    private var tone: ToneGenerator? = null
    private var nextBeep = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Magnetometr", "Wykrywa metal, magnesy i przewody pod napięciem (prąd zmienny słabiej). Odsuń telefon od innych urządzeń, naciśnij „Zeruj”, potem powoli przesuwaj go wzdłuż ściany lub przedmiotu.")
        big = TextView(this).apply { textSize = 48f; gravity = Gravity.CENTER; setTextColor(Ui.TEXT); typeface = android.graphics.Typeface.MONOSPACE }
        sub = Ui.caption(this).apply { gravity = Gravity.CENTER }
        box.addView(Ui.card(this).apply { addView(big); addView(sub) })
        graph = LineGraph(this, 0f, 150f, 200).apply { unit = " µT" }
        box.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(180)).apply { bottomMargin = dp(10) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.button(this, "Zeruj") { baseline = smooth; graph.clear() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
        row.addView(Ui.button(this, "Dźwięk", false) {
            sound = !sound
            if (sound && tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
        box.addView(row)
        box.addView(Ui.caption(this, "Pole Ziemi w Polsce to ok. 50 µT. Odchylenie o kilkanaście µT oznacza metal lub magnes w pobliżu. Czujnik jest zwykle przy górnej krawędzi telefonu.").apply { setPadding(0, dp(10), 0, 0) })
        sm = getSystemService(SensorManager::class.java)
        if (sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) == null) big.text = "brak czujnika"
    }

    override fun onResume() {
        super.onResume()
        sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onPause() { super.onPause(); sm.unregisterListener(this) }
    override fun onDestroy() { tone?.release(); super.onDestroy() }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
        val mag = sqrt(x * x + y * y + z * z)
        smooth = if (smooth == 0f) mag else smooth * 0.8f + mag * 0.2f
        if (baseline == null && smooth > 0) baseline = smooth
        val dev = abs(smooth - (baseline ?: smooth))
        big.text = "%.1f µT".format(smooth)
        big.setTextColor(when { dev > 30 -> Ui.BAD; dev > 10 -> Ui.WARN; else -> Ui.TEXT })
        sub.text = "odchylenie od zera: %.1f µT".format(dev) + when { dev > 30 -> " · silne źródło!"; dev > 10 -> " · coś metalowego blisko"; else -> "" }
        graph.add(smooth, baseline)
        val now = System.currentTimeMillis()
        if (sound && now >= nextBeep && dev > 3) {
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 30)
            nextBeep = now + (900 - (dev.coerceAtMost(60f) / 60f * 840)).toLong()
        }
    }
}
