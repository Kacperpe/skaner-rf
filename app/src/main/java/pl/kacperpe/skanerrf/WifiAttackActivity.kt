package pl.kacperpe.skanerrf

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Zdarzenia deauth/disassoc – z ESP32 (ramki na żywo) albo z heurystyki telefonu. */
object DeauthLog {
    data class Ev(val time: Long, val src: String, val dst: String, val rssi: Int, val ch: Int, val reason: Int, val kind: String, val source: String)
    val events = ArrayList<Ev>()

    fun add(src: String, dst: String, rssi: Int, ch: Int, reason: Int, kind: String, source: String) {
        synchronized(events) {
            events += Ev(System.currentTimeMillis(), src.uppercase(), dst.uppercase(), rssi, ch, reason, kind, source)
            if (events.size > 3000) events.subList(0, 1000).clear()
        }
    }

    fun recent(ms: Long): List<Ev> {
        val t = System.currentTimeMillis() - ms
        return synchronized(events) { events.filter { it.time >= t } }
    }

    /** Kody przyczyny z 802.11 często nadużywane w atakach deauth. */
    fun reasonName(r: Int): String = when (r) {
        1 -> "nieokreślona"; 2 -> "poprzednia autoryzacja nieważna"; 3 -> "stacja opuszcza sieć"
        4 -> "brak aktywności"; 6 -> "ramka od nieuwierzytelnionej stacji"; 7 -> "ramka od niepołączonej stacji"
        8 -> "stacja opuszcza BSS"; 15 -> "timeout 4-way handshake"; else -> "kod $r"
    }
}

class WifiAttackActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var dyn: LinearLayout
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    // heurystyka telefonu: nagłe rozłączenia mimo silnego sygnału
    @Volatile private var lastRssi = 0
    @Volatile private var connected = false
    private val disconnects = ArrayDeque<Pair<Long, Int>>()

    private val wifiReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == WifiManager.NETWORK_STATE_CHANGED_ACTION) {
                val info = i.getParcelableExtra<android.net.NetworkInfo>(WifiManager.EXTRA_NETWORK_INFO)
                val nowConn = info?.isConnected == true
                if (connected && !nowConn) {
                    // rozłączenie – zapamiętaj ostatni znany sygnał
                    val now = System.currentTimeMillis()
                    disconnects.addLast(now to lastRssi)
                    while (disconnects.isNotEmpty() && now - disconnects.first().first > 120_000) disconnects.removeFirst()
                    if (lastRssi > -65 && lastRssi != 0)
                        DeauthLog.add("telefon", "", lastRssi, 0, 0, "rozłączenie mimo sygnału $lastRssi dBm", "telefon")
                }
                connected = nowConn
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dyn = Ui.screen(this, "Ataki Wi-Fi", "Wykrywa ataki na sieci: wymuszone rozłączenia (deauth/disassoc), zalew fałszywych sieci (beacon flood) i podstawione punkty dostępu (KARMA / evil twin). " +
            "Ramki deauth na żywo widzi tylko sniffer ESP32 – bez niego telefon rozpoznaje atak po objawach.")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.button(this, if (Esp32Client.connected) "ESP32 ✓" else "Podłącz ESP32", false) {
            if (!Esp32Client.connected) { Esp32Client.connect(this); render() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
        row.addView(Ui.button(this, "Evil twin →", false) { startActivity(Intent(this, ConnectionActivity::class.java)) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
        dyn.addView(row)
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dyn.addView(holder)
        this.holder = holder
    }

    private lateinit var holder: LinearLayout

    private val tick = object : Runnable { override fun run() { pollRssi(); render(); handler.postDelayed(this, 2000) } }

    override fun onResume() {
        super.onResume()
        registerReceiver(wifiReceiver, IntentFilter(WifiManager.NETWORK_STATE_CHANGED_ACTION))
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(wifiReceiver) } catch (_: Exception) {}
        handler.removeCallbacks(tick)
    }

    @Suppress("DEPRECATION")
    private fun pollRssi() {
        try {
            val ci = applicationContext.getSystemService(WifiManager::class.java).connectionInfo
            if (ci != null && ci.networkId != -1) { lastRssi = ci.rssi; connected = true }
        } catch (_: Exception) {}
    }

    private fun render() {
        holder.removeAllViews()

        // ---- deauth / disassoc ----
        val recent = DeauthLog.recent(60_000)
        val last10s = DeauthLog.recent(10_000)
        val fromEsp = recent.filter { it.source == "ESP32" }
        holder.addView(Ui.h2(this, "Wymuszone rozłączenia (deauth)"))
        holder.addView(Ui.card(this, if (last10s.size >= 20) android.graphics.Color.parseColor("#3A1E28") else Ui.SURFACE).apply {
            when {
                last10s.size >= 20 -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.BAD, "Trwa atak deauth: ${last10s.size} ramek w 10 s",
                    "Ktoś masowo rozłącza urządzenia w eterze. Twój telefon i tak się przed tym nie obroni – to atak na warstwę radiową."))
                fromEsp.isNotEmpty() -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.WARN, "Ramki deauth/disassoc: ${fromEsp.size} w ostatniej minucie", "Pojedyncze bywają normalne (rozłączanie). Seria w stronę jednego urządzenia to atak."))
                !Esp32Client.connected -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.INFO, "Podłącz ESP32, żeby widzieć ramki deauth na żywo", "Bez niego poniżej jest tylko heurystyka z objawów."))
                else -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.OK, "Brak ramek deauth", "Sniffer nasłuchuje."))
            }
            // najaktywniejsze źródła
            recent.filter { it.source == "ESP32" }.groupingBy { it.src }.eachCount().entries.sortedByDescending { it.value }.take(5).forEach { (src, n) ->
                val ex = recent.last { it.src == src }
                addView(Ui.check(this@WifiAttackActivity, if (n > 10) Ui.Level.BAD else Ui.Level.WARN, "$src · $n ramek",
                    "${ex.kind} · powód: ${DeauthLog.reasonName(ex.reason)} · kan. ${ex.ch}" + (Lookup.vendor(src)?.let { " · $it" } ?: "")))
            }
        })

        // objawy po stronie telefonu
        val drops = disconnects.toList()
        holder.addView(Ui.h2(this, "Objawy na Twoim telefonie"))
        holder.addView(Ui.card(this).apply {
            val suspicious = drops.count { it.second > -65 && it.second != 0 }
            when {
                suspicious >= 3 -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.BAD, "$suspicious rozłączeń mimo silnego sygnału", "Przy ataku deauth telefon rozłącza się, choć router jest blisko. Zwykła utrata zasięgu poprzedza słabnący sygnał."))
                suspicious >= 1 -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.WARN, "$suspicious nietypowe rozłączenie(a)", "Sygnał był mocny, a mimo to nastąpiło rozłączenie."))
                else -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.OK, "Brak nietypowych rozłączeń", "Połączeń: ${if (connected) "aktywne, ${lastRssi} dBm" else "brak"}"))
            }
            drops.takeLast(5).reversed().forEach { addView(Ui.caption(this@WifiAttackActivity, "${fmt.format(Date(it.first))} · rozłączenie przy ${it.second} dBm")) }
        })

        // ---- beacon flood ----
        val now = System.currentTimeMillis()
        val freshWifi = Store.devices.values.filter { it.type == "WIFI" && now - it.firstSeen < 20_000 }
        holder.addView(Ui.h2(this, "Zalew fałszywych sieci (beacon flood)"))
        holder.addView(Ui.card(this).apply {
            when {
                freshWifi.size >= 40 -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.BAD, "Nagle pojawiło się ${freshWifi.size} nowych sieci w 20 s", "Klasyczny beacon flood – ktoś rozgłasza setki fałszywych SSID, żeby zaśmiecić listę."))
                freshWifi.size >= 15 -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.WARN, "Dużo nowych sieci naraz (${freshWifi.size})", "Może to być beacon flood albo po prostu ruchliwe miejsce."))
                else -> addView(Ui.check(this@WifiAttackActivity, Ui.Level.OK, "Normalna liczba nowych sieci", "Włącz skanowanie, żeby to działało."))
            }
        })

        // ---- KARMA / evil twin ----
        holder.addView(Ui.h2(this, "Podstawione punkty dostępu"))
        holder.addView(Ui.card(this).apply {
            // ten sam SSID na wielu BSSID o różnych producentach / jeden z losowym MAC
            val bySsid = Store.devices.values.filter { it.type == "WIFI" && it.name.isNotBlank() && now - it.lastSeen < 60_000 }.groupBy { it.name }
            val twins = bySsid.filter { (_, aps) -> aps.size >= 2 && aps.any { it.randomMac } && aps.any { it.security == "Otwarta" } }
            // jeden BSSID odpowiadający na wiele nazw (KARMA) – wykrywalne gdy ten sam vendor/MAC ma dużo SSID w probe resp
            if (twins.isEmpty()) addView(Ui.check(this@WifiAttackActivity, Ui.Level.OK, "Brak oznak KARMA / evil twin", "Pełną analizę bliźniaków Twojej sieci masz w Monitorze połączenia."))
            twins.forEach { (ssid, aps) ->
                addView(Ui.check(this@WifiAttackActivity, Ui.Level.WARN, "„$ssid” nadawane z ${aps.size} punktów",
                    aps.joinToString("\n") { "${it.mac} ${it.security}" + if (it.randomMac) " (losowy MAC)" else "" } + "\nOtwarta kopia z losowym MAC bywa pułapką (evil portal)."))
            }
        })

        holder.addView(Ui.caption(this, "Evil portal poznasz tak: sieć bez hasła o znajomej nazwie, która po połączeniu od razu żąda logowania na stronie. Nie podawaj tam danych i rozłącz się."))
    }
}
