package pl.kacperpe.skanerrf

import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

object ConnLog {
    val events = ArrayList<CellMonitor.Alert>()
    fun add(level: Ui.Level, text: String) {
        val now = System.currentTimeMillis()
        if (events.any { it.text == text && now - it.time < 5 * 60_000 }) return
        events += CellMonitor.Alert(now, level, text)
    }
}

/** Monitor jakości połączenia + wykrywanie podszywających się sieci (evil twin). */
class ConnectionActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val exec = Executors.newFixedThreadPool(2)
    private lateinit var wifiInfo: TextView
    private lateinit var stats: TextView
    private lateinit var graph: LineGraph
    private lateinit var twins: LinearLayout
    private lateinit var events: LinearLayout
    private val gwSamples = ArrayDeque<Float?>()
    private val netSamples = ArrayDeque<Float?>()
    private var lastBssid: String? = null
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Monitor połączenia", "Ping do routera (fiolet) i do internetu 1.1.1.1 (zielony) co sekundę, zmiany punktu dostępowego i sieci podszywające się pod Twoją.")
        wifiInfo = Ui.body(this)
        box.addView(Ui.card(this).apply { addView(wifiInfo) })
        graph = LineGraph(this, 0f, 200f, 120).apply { unit = " ms" }
        box.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(170)).apply { bottomMargin = dp(10) })
        stats = Ui.mono(this)
        box.addView(Ui.card(this).apply { addView(stats) })
        box.addView(Ui.h2(this, "Evil twin – sieci o tej samej nazwie"))
        twins = Ui.card(this); box.addView(twins)
        box.addView(Ui.h2(this, "Zdarzenia"))
        events = Ui.card(this); box.addView(events)
        LanScanner.network(this)
    }

    private val tick = object : Runnable {
        override fun run() {
            exec.execute { val gw = LanScanner.gateway?.let { ping(it) }; val net = ping("1.1.1.1"); runOnUiThread { onPing(gw, net) } }
            handler.postDelayed(this, 1000)
        }
    }
    private val slow = object : Runnable { override fun run() { checkWifi(); handler.postDelayed(this, 5000) } }

    override fun onResume() { super.onResume(); handler.post(tick); handler.post(slow) }
    override fun onPause() { super.onPause(); handler.removeCallbacksAndMessages(null) }
    override fun onDestroy() { exec.shutdownNow(); super.onDestroy() }

    private fun ping(host: String): Float? = try {
        val p = Runtime.getRuntime().exec(arrayOf("/system/bin/ping", "-c", "1", "-W", "1", host))
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        Regex("time=([0-9.]+)").find(out)?.groupValues?.get(1)?.toFloat()
    } catch (_: Exception) { null }

    private fun onPing(gw: Float?, net: Float?) {
        fun push(q: ArrayDeque<Float?>, v: Float?) { q.addLast(v); if (q.size > 120) q.removeFirst() }
        push(gwSamples, gw); push(netSamples, net)
        graph.add(gw ?: 200f, net ?: 200f)
        fun st(q: ArrayDeque<Float?>): String {
            val ok = q.filterNotNull()
            if (q.isEmpty()) return "—"
            val loss = 100 * (q.size - ok.size) / q.size
            val avg = if (ok.isNotEmpty()) ok.average() else 0.0
            val jit = if (ok.size > 1) ok.zipWithNext { a, b -> abs(a - b) }.average() else 0.0
            return "śr %5.1f ms  jitter %4.1f  straty %d%%".format(avg, jit, loss)
        }
        stats.text = "Router   ${st(gwSamples)}\nInternet ${st(netSamples)}"
        val lossNet = netSamples.takeLast(20).count { it == null }
        if (lossNet >= 5) ConnLog.add(Ui.Level.WARN, "Duże straty pakietów do internetu ($lossNet/20)")
        renderEvents()
    }

    @Suppress("DEPRECATION")
    private fun checkWifi() {
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        val ci = wm.connectionInfo
        val ssid = ci?.ssid?.trim('"')?.takeIf { it != "<unknown ssid>" && it.isNotBlank() }
        val bssid = ci?.bssid?.uppercase()
        if (ssid == null || bssid == null || bssid == "02:00:00:00:00:00") {
            wifiInfo.text = "Nie jesteś połączony z Wi-Fi (albo brak uprawnienia do lokalizacji)."
            return
        }
        if (lastBssid != null && lastBssid != bssid) ConnLog.add(Ui.Level.INFO, "Zmiana punktu dostępowego: $lastBssid → $bssid")
        lastBssid = bssid
        val results = try { wm.scanResults } catch (_: Exception) { emptyList() }
        val mine = results.firstOrNull { it.BSSID.equals(bssid, true) }
        val mySec = mine?.let { Lookup.security(it.capabilities) } ?: "?"
        wifiInfo.text = "Sieć: $ssid\nAP: $bssid ${Lookup.vendor(bssid) ?: ""}\n" +
            "Sygnał: ${ci.rssi} dBm · ${ci.frequency} MHz (kanał ${Lookup.channelOf(ci.frequency)}) · ${ci.linkSpeed} Mb/s\nZabezpieczenie: $mySec" +
            "\nIP: ${LanScanner.selfIp ?: "?"} · router: ${LanScanner.gateway ?: "?"}"

        twins.removeAllViews()
        val same = results.filter { it.SSID == ssid }
        val myVendor = Lookup.vendor(bssid)
        var issues = 0
        for (r in same.sortedByDescending { it.level }) {
            val b = r.BSSID.uppercase()
            val sec = Lookup.security(r.capabilities)
            val vend = Lookup.vendor(b)
            val problems = mutableListOf<String>()
            if (mySec != "?" && sec != mySec) problems += "inne zabezpieczenie ($sec zamiast $mySec)"
            if (sec == "Otwarta" && mySec != "Otwarta") problems += "OTWARTA kopia Twojej sieci"
            val random = ((b.substring(0, 2).toIntOrNull(16) ?: 0) and 2) != 0
            if (myVendor != null && vend != null && vend != myVendor) problems += "inny producent ($vend)"
            if (random && b != bssid) problems += "losowy adres – często telefonowy hotspot"
            val lvl = when {
                b == bssid -> Ui.Level.OK
                problems.any { it.startsWith("OTWARTA") || it.startsWith("inne zabezp") } -> Ui.Level.BAD
                problems.isNotEmpty() -> Ui.Level.WARN
                else -> Ui.Level.INFO
            }
            if (lvl == Ui.Level.BAD || lvl == Ui.Level.WARN) {
                issues++
                ConnLog.add(lvl, "Podejrzana kopia „$ssid”: $b – ${problems.joinToString(", ")}")
            }
            twins.addView(Ui.check(this, lvl, "$b · ${r.level} dBm · kan. ${Lookup.channelOf(r.frequency)}" + if (b == bssid) " (połączony)" else "",
                if (problems.isEmpty()) (if (b == bssid) "Twój punkt dostępowy" else "Wygląda jak ten sam router/system (np. mesh)") else problems.joinToString(", ")))
        }
        if (same.isEmpty()) twins.addView(Ui.caption(this, "Brak wyników skanu – włącz skanowanie na ekranie Skaner."))
        else if (issues == 0) twins.addView(Ui.caption(this, "Nie wykryto podszywających się sieci."))
    }

    private fun renderEvents() {
        events.removeAllViews()
        val e = ConnLog.events.takeLast(10).reversed()
        if (e.isEmpty()) events.addView(Ui.caption(this, "Brak zdarzeń."))
        e.forEach { events.addView(Ui.check(this, it.level, it.text, fmt.format(Date(it.time)))) }
    }
}
