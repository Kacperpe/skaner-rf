package pl.kacperpe.skanerrf

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class LanActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var progress: TextView
    private lateinit var list: LinearLayout
    private var pending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Skaner LAN", "Wyszukuje urządzenia w sieci, z którą jesteś połączony, i sprawdza ich otwarte porty. Skanuj tylko własną sieć albo taką, na którą masz zgodę.")
        progress = Ui.body(this, if (LanScanner.hosts.isEmpty()) "Naciśnij Skanuj" else LanScanner.progress)
        box.addView(Ui.card(this).apply { addView(progress) })
        box.addView(Ui.button(this, "Skanuj sieć") { LanScanner.scan(this) { refresh() }; refresh() })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        box.addView(list)
        render()
    }

    private fun refresh() {
        if (pending) return
        pending = true
        handler.postDelayed({ pending = false; render() }, 400)
    }

    private fun render() {
        progress.text = LanScanner.progress.ifBlank { "Naciśnij Skanuj" } +
            (LanScanner.gateway?.let { "\nRouter: $it · ten telefon: ${LanScanner.selfIp}" } ?: "")
        list.removeAllViews()
        val hosts = LanScanner.hosts.values.sortedBy { it.ipNum }
        val byKind = hosts.groupingBy { it.kind }.eachCount()
        if (byKind.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(10)) }
            byKind.entries.sortedByDescending { it.value }.take(4).forEach { row.addView(Ui.chip(this, "${it.key} ${it.value}")) }
            list.addView(android.widget.HorizontalScrollView(this).apply { addView(row) })
        }
        for (h in hosts) {
            val emoji = when (h.kind) {
                "Router" -> "📡"; "Kamera / rejestrator" -> "📷"; "Drukarka" -> "🖨"; "Chromecast / TV", "Telewizor" -> "📺"
                "Apple" -> "📱"; "Android", "Ten telefon" -> "📱"; "NAS" -> "🗄"; "IoT / smart home" -> "💡"
                "Komputer Windows", "Komputer / udział" -> "💻"; else -> "🔹"
            }
            val card = Ui.card(this, if (h.kind == "Kamera / rejestrator") android.graphics.Color.parseColor("#3A2E1E") else Ui.SURFACE)
            card.addView(Ui.body(this, "$emoji  ${h.name.ifBlank { h.ip }}").apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
            card.addView(Ui.caption(this, "${h.ip} · ${h.kind}" + if (h.ports.isNotEmpty()) " · porty: " + h.ports.sorted().joinToString(", ") else ""))
            h.banners.values.firstOrNull()?.let { card.addView(Ui.caption(this, it)) }
            card.setOnClickListener {
                MaterialAlertDialogBuilder(this).setTitle(h.ip).setMessage(LanScanner.describe(h)).setPositiveButton("OK", null).show()
            }
            list.addView(card)
        }
    }
}
