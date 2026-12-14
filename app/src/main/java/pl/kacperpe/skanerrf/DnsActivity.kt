package pl.kacperpe.skanerrf

import android.content.ContentValues
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DnsActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var btn: Button
    private lateinit var btnGroup: Button
    private lateinit var status: TextView
    private val adapter = TwoLineAdapter()
    private var query = ""
    private var grouped = false
    private var onlyTrackers = false
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    // skrócona lista znanych domen reklamowych/śledzących (sufiksy)
    private val trackerSuffixes = listOf(
        "doubleclick.net", "googlesyndication.com", "google-analytics.com", "googleadservices.com", "googletagmanager.com",
        "adservice.google.com", "analytics.google.com", "app-measurement.com", "crashlytics.com", "firebase",
        "graph.facebook.com", "facebook.com/tr", "connect.facebook.net", "fbcdn.net", "an.facebook.com",
        "ads.", "adsystem.", "adnxs.com", "rubiconproject.com", "pubmatic.com", "criteo.", "taboola.com", "outbrain.com",
        "scorecardresearch.com", "amplitude.com", "mixpanel.com", "segment.io", "branch.io", "adjust.com", "appsflyer.com",
        "sentry.io", "bugsnag.com", "flurry.com", "unity3d.com/ads", "applovin.com", "mopub.com", "inmobi.com", "chartboost.com",
        "yandex.ru/clck", "mc.yandex", "tiktok.com/business", "analytics.tiktok", "bytedance", "umeng.com",
    )

    private fun isTracker(domain: String): Boolean {
        val d = domain.lowercase()
        return trackerSuffixes.any { d == it || d.endsWith(".$it") || d.contains(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(8)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); fitsSystemWindows = true }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btn = com.google.android.material.button.MaterialButton(this).apply { setOnClickListener { toggle() } }
        btnGroup = com.google.android.material.button.MaterialButton(this).apply { text = "Wg aplikacji"; setOnClickListener { grouped = !grouped; text = if (grouped) "Lista zapytań" else "Wg aplikacji"; render() } }
        row.addView(btn)
        row.addView(btnGroup)
        row.addView(com.google.android.material.button.MaterialButton(this).apply {
            text = "Tylko śledzące"; isAllCaps = false
            setOnClickListener { onlyTrackers = !onlyTrackers; text = if (onlyTrackers) "Wszystkie" else "Tylko śledzące"; render() }
        })
        row.addView(com.google.android.material.button.MaterialButton(this).apply { text = "Eksport PCAP"; setOnClickListener { exportPcap() } })
        row.addView(com.google.android.material.button.MaterialButton(this).apply { text = "Wyczyść"; setOnClickListener { DnsLog.clear(); render() } })
        status = TextView(this).apply { textSize = 12f }
        val search = EditText(this).apply { hint = "Filtr (domena, aplikacja)"; isSingleLine = true; textSize = 14f }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s.toString().trim().lowercase(); render() }
        })
        col.addView(HorizontalScrollView(this).apply { addView(row) })
        col.addView(TextView(this).apply {
            textSize = 11f
            text = "Lokalny VPN przechwytuje tylko zapytania DNS (reszta ruchu idzie normalnie) i pokazuje, która apka łączy się z jaką domeną. " +
                "Wyłącz „Prywatny DNS” w ustawieniach Androida i „Bezpieczny DNS” w Chrome, inaczej zapytania go ominą."
        })
        col.addView(status)
        col.addView(search)
        col.addView(RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@DnsActivity); adapter = this@DnsActivity.adapter },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        col.setPadding(0, 0, 0, 0); col.fitsSystemWindows = false
        Ui.screen(this, "Ruch DNS aplikacji", scroll = false).addView(col, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
    }

    private val tick = object : Runnable { override fun run() { render(); handler.postDelayed(this, 1500) } }
    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    private fun toggle() {
        if (DnsLog.running) {
            startService(Intent(this, DnsVpnService::class.java).setAction(DnsVpnService.ACTION_STOP))
            DnsLog.running = false
            render()
            return
        }
        val prep = VpnService.prepare(this)
        if (prep != null) startActivityForResult(prep, 7) else onActivityResult(7, RESULT_OK, null)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && resultCode == RESULT_OK) {
            startService(Intent(this, DnsVpnService::class.java))
            handler.postDelayed({ render() }, 500)
        }
    }

    private fun render() {
        btn.text = if (DnsLog.running) "Stop VPN" else "Start VPN"
        val all = DnsLog.entries.toList()
        val trackerCount = all.count { isTracker(it.domain) }
        val f = all.filter {
            (query.isEmpty() || it.domain.lowercase().contains(query) || it.app.lowercase().contains(query)) &&
                (!onlyTrackers || isTracker(it.domain))
        }
        status.text = "Zapytań: ${all.size} · aplikacji: ${all.map { it.app }.distinct().size} · domen: ${all.map { it.domain }.distinct().size} · śledzących: $trackerCount"
        adapter.items = if (grouped) {
            f.groupBy { it.app }.entries.sortedByDescending { it.value.size }.map { (app, list) ->
                val doms = list.groupingBy { it.domain }.eachCount().entries.sortedByDescending { it.value }
                val trk = list.count { isTracker(it.domain) }
                TwoLineAdapter.Item("$app  (${list.size})" + if (trk > 0) "  · $trk śledzących" else "",
                    doms.take(12).joinToString("\n") { (if (isTracker(it.key)) "⚠ " else "") + "${it.value}× ${it.key}" } +
                        if (doms.size > 12) "\n… +${doms.size - 12} domen" else "", highlight = trk > 0)
            }
        } else {
            f.asReversed().take(500).map {
                val ans = if (it.rcode == 3) "NXDOMAIN" else if (it.rcode < 0) "brak odpowiedzi" else it.answers.take(4).joinToString(", ")
                val trk = isTracker(it.domain)
                TwoLineAdapter.Item((if (trk) "⚠ " else "") + it.domain, "${fmt.format(Date(it.time))} · ${it.app} · ${it.qtype}\n$ans", highlight = trk || it.rcode == 3)
            }
        }
    }

    private fun exportPcap() {
        val name = "dns_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".pcap"
        try {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.tcpdump.pcap")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
            contentResolver.openOutputStream(uri)!!.use { it.write(DnsLog.pcapBytes()) }
            Toast.makeText(this, "Zapisano w Pobranych: $name", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Błąd: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
