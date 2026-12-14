package pl.kacperpe.skanerrf

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class HistoryActivity : AppCompatActivity() {

    private lateinit var header: TextView
    private var rows: List<HistoryDb.Row> = emptyList()
    private val adapter = TwoLineAdapter { pos ->
        val r = rows.getOrNull(pos) ?: return@TwoLineAdapter
        if (Store.devices.containsKey(r.key)) startActivity(Intent(this, DetailActivity::class.java).putExtra("key", r.key))
    }
    private var query = ""
    private val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(8)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); fitsSystemWindows = true }
        header = TextView(this).apply { textSize = 12f }
        val search = EditText(this).apply { hint = "Szukaj w historii (MAC, nazwa, producent)"; isSingleLine = true; textSize = 14f }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s.toString().trim(); load() }
        })
        val clear = com.google.android.material.button.MaterialButton(this).apply {
            text = "Wyczyść historię"
            setOnClickListener {
                MaterialAlertDialogBuilder(this@HistoryActivity).setMessage("Usunąć całą historię urządzeń i sesji?")
                    .setPositiveButton("Usuń") { _, _ -> thread { HistoryDb.get(this@HistoryActivity).clearAll(); runOnUiThread { load() } } }
                    .setNegativeButton("Anuluj", null).show()
            }
        }
        val list = RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@HistoryActivity); adapter = this@HistoryActivity.adapter }
        col.addView(header)
        col.addView(search)
        col.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        col.addView(clear)
        col.setPadding(0, 0, 0, 0); col.fitsSystemWindows = false
        Ui.screen(this, "Historia", scroll = false).addView(col, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
    }

    override fun onResume() { super.onResume(); load() }

    private fun load() {
        val q = query
        thread {
            val db = HistoryDb.get(this)
            val total = db.totalDevices()
            val sessions = db.sessions(5)
            val r = db.devices(q)
            runOnUiThread {
                rows = r
                val sb = StringBuilder("Znanych urządzeń: $total\nOstatnie sesje:\n")
                sessions.forEach {
                    val mins = (it.end - it.start) / 60000
                    sb.append("• ${fmt.format(Date(it.start))} · $mins min · ${it.devices} urządzeń, ${it.newDevices} nowych\n")
                }
                header.text = sb
                adapter.items = r.map {
                    val icon = when (it.type) { "WIFI" -> "📶"; "BLE" -> "🔵"; "PROBE" -> "📡"; else -> "•" }
                    TwoLineAdapter.Item(
                        "$icon ${it.name.ifBlank { it.mac }}",
                        "${it.mac} ${it.vendor}\n" +
                            "sesji: ${it.sessions} · pierwszy ${fmt.format(Date(it.firstSeen))} · ostatni ${fmt.format(Date(it.lastSeen))} · max ${it.bestRssi} dBm" +
                            (it.tracker?.let { t -> "\n⚠ $t" } ?: ""),
                        highlight = it.sessions >= 3 && it.tracker != null,
                    )
                }
            }
        }
    }
}
