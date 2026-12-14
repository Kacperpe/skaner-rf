package pl.kacperpe.skanerrf

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.abs
import kotlin.math.pow

class ChannelActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var chart: ChannelView
    private lateinit var advice: TextView
    private var band = 0 // 0 = 2,4 GHz, 1 = 5 GHz, 2 = 6 GHz
    private val palette = intArrayOf(
        Color.rgb(244, 67, 54), Color.rgb(33, 150, 243), Color.rgb(76, 175, 80), Color.rgb(255, 152, 0),
        Color.rgb(156, 39, 176), Color.rgb(0, 188, 212), Color.rgb(255, 87, 34), Color.rgb(121, 85, 72),
        Color.rgb(233, 30, 99), Color.rgb(139, 195, 74),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(10)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("2,4 GHz", "5 GHz", "6 GHz").forEachIndexed { i, t ->
            row.addView(com.google.android.material.button.MaterialButton(this).apply { text = t; setOnClickListener { band = i; render() } },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        chart = ChannelView(this)
        advice = TextView(this).apply { textSize = 13f; setPadding(0, pad, 0, 0) }
        col.addView(row)
        col.addView(TextView(this).apply {
            text = "Sieci z ostatnich 30 s. Wysokość = siła sygnału, szerokość = szerokość kanału."
            textSize = 12f
        })
        col.addView(chart, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(320)))
        col.addView(advice)
        col.setPadding(0, 0, 0, 0)
        Ui.screen(this, "Kanały Wi-Fi").addView(col)
        chart.background = Ui.rounded(Ui.SURFACE, 16, this)
        if (!Store.running) advice.text = "Włącz skanowanie na głównym ekranie."
    }

    private val tick = object : Runnable {
        override fun run() { render(); handler.postDelayed(this, 2000) }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    private fun render() {
        val now = System.currentTimeMillis()
        val nets = Store.devices.values.filter { it.type == "WIFI" && it.freq > 0 && now - it.lastSeen < 30_000 }
        val inBand = nets.filter {
            when (band) {
                0 -> it.freq < 3000
                1 -> it.freq in 3000..5924
                else -> it.freq >= 5925
            }
        }
        when (band) {
            0 -> { chart.range = 2395 to 2500; chart.ticks = (1..13).map { 2407 + it * 5 to "$it" } }
            1 -> { chart.range = 5160 to 5900; chart.ticks = listOf(36, 44, 52, 60, 100, 108, 116, 124, 132, 140, 149, 157, 165).map { 5000 + it * 5 to "$it" } }
            else -> { chart.range = 5935 to 7135; chart.ticks = (1..233 step 16).map { 5950 + it * 5 to "$it" } }
        }
        chart.aps = inBand.mapIndexed { i, d ->
            ChannelView.Ap(d.name.ifBlank { d.mac.takeLast(5) }, d.centerFreq.takeIf { it > 0 } ?: d.freq, d.widthMhz, d.rssi, palette[i % palette.size])
        }

        val sb = StringBuilder()
        sb.append("Sieci w paśmie: ${inBand.size}\n\n")
        val candidates = when (band) {
            0 -> listOf(1, 6, 11)
            1 -> listOf(36, 40, 44, 48, 52, 56, 60, 64, 100, 104, 108, 112, 116, 120, 124, 128, 132, 136, 140, 149, 153, 157, 161, 165)
            else -> (1..233 step 4).toList()
        }
        val base = if (band == 0) 2407 else if (band == 1) 5000 else 5950
        // interferencja = suma mocy (mW) sieci, których pasmo zachodzi na dany kanał 20 MHz
        val scores = candidates.associateWith { ch ->
            val f = base + ch * 5
            inBand.filter { d ->
                val cf = if (d.centerFreq > 0) d.centerFreq else d.freq
                abs(cf - f) < d.widthMhz / 2 + 10
            }.sumOf { 10.0.pow(it.rssi / 10.0) }
        }
        if (inBand.isEmpty()) sb.append("Brak sieci – każdy kanał jest wolny.")
        else {
            val best = scores.minByOrNull { it.value }!!
            sb.append("Najmniej zajęty kanał: ${best.key}\n")
            if (band == 0) {
                sb.append("W 2,4 GHz używaj tylko 1, 6 albo 11 i szerokości 20 MHz.\n\n")
                for (ch in candidates) {
                    val n = inBand.count { abs(it.freq - (base + ch * 5)) < 20 }
                    sb.append("Kanał $ch: $n sieci w zasięgu nakładania, obciążenie %.1f dB\n".format(10 * kotlin.math.log10(scores[ch]!! + 1e-12)))
                }
            } else {
                val top = scores.entries.sortedBy { it.value }.take(5).joinToString(", ") { it.key.toString() }
                sb.append("Inne dobre kanały: $top\n")
                if (band == 1) sb.append("Kanały 52–144 to DFS: router może je zmieniać przy wykryciu radaru.\n")
            }
        }
        sb.append("\nNajsilniejsze sieci:\n")
        inBand.sortedByDescending { it.rssi }.take(15).forEach {
            sb.append("${it.rssi} dBm  kan. ${it.channel}  ${it.widthMhz} MHz  ${it.name.ifBlank { "(ukryta)" }}  ${it.security}\n")
        }
        advice.text = sb
    }
}
