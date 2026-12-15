package pl.kacperpe.skanerrf

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val adapter = DeviceAdapter { d -> startActivity(Intent(this, DetailActivity::class.java).putExtra("key", d.key)) }
    private lateinit var status: TextView
    private lateinit var heroTitle: TextView
    private lateinit var heroDot: View
    private lateinit var btnStart: MaterialButton
    private lateinit var chipsBox: LinearLayout
    private lateinit var settingsContent: LinearLayout
    private val filters = arrayOf("Wszystko", "Wi-Fi", "BLE", "Trackery", "Kamery/IoT", "Obserwowane", "Nowe", "ESP32")
    private var filter = 0
    private var query = ""
    private val intervals = longArrayOf(2000, 5000, 10000, 30000)
    private var intervalIdx = 1
    private var pendingAfterPerms: (() -> Unit)? = null

    private val prefs by lazy { getSharedPreferences("skaner", MODE_PRIVATE) }

    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        thread { Lookup.load(applicationContext) }
        ScanService.createChannels(this)

        status = findViewById(R.id.status)
        heroTitle = findViewById(R.id.heroTitle)
        heroDot = findViewById(R.id.heroDot)
        btnStart = findViewById(R.id.btnStart)
        chipsBox = findViewById(R.id.chips)
        settingsContent = findViewById(R.id.settingsContent)
        findViewById<View>(R.id.hero).background = Ui.rounded(Ui.SURFACE, 20, this)
        findViewById<EditText>(R.id.search).background = Ui.rounded(Ui.SURFACE, 22, this)
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        Store.rules = Rule.parse(prefs.getString("watch", DEFAULT_WATCH) ?: "")
        intervalIdx = prefs.getInt("interval", 1).coerceIn(intervals.indices)

        btnStart.setOnClickListener { if (Store.running) stopScan() else withPermissions { startScan() } }
        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim()?.lowercase() ?: ""; render() }
        })

        buildChips()
        buildTools()
        buildSettings()

        val panes = mapOf(R.id.nav_scan to R.id.paneScan, R.id.nav_tools to R.id.paneTools, R.id.nav_settings to R.id.paneSettings)
        findViewById<BottomNavigationView>(R.id.bottomNav).setOnItemSelectedListener { item ->
            panes.forEach { (nav, pane) -> findViewById<View>(pane).visibility = if (nav == item.itemId) View.VISIBLE else View.GONE }
            if (item.itemId == R.id.nav_settings) buildSettings()
            true
        }
    }

    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(refresh) }

    // ---------- filtry ----------

    private fun buildChips() {
        chipsBox.removeAllViews()
        filters.forEachIndexed { i, f ->
            chipsBox.addView(Ui.chip(this, f, if (i == filter) Ui.ACCENT else Ui.SURFACE).apply {
                textSize = 13f
                setPadding(dp(14), dp(7), dp(14), dp(7))
                setOnClickListener { filter = i; buildChips(); render() }
            })
        }
    }

    // ---------- narzędzia ----------

    private fun go(c: Class<*>) = startActivity(Intent(this, c))

    private fun buildTools() {
        val box = findViewById<LinearLayout>(R.id.toolsContent)
        box.removeAllViews()
        box.addView(Ui.h1(this, "Narzędzia"))
        box.addView(Ui.caption(this, "Analiza otoczenia, sieci i telefonu. Wszystko działa pasywnie albo tylko na Twoim sprzęcie."))

        box.addView(Ui.h2(this, "Ochrona przed inwigilacją"))
        box.addView(Ui.grid(this, listOf(
            Ui.tile(this, "🛡", "Audyt telefonu", "Stalkerware, certyfikaty, uprawnienia") { go(AuditActivity::class.java) },
            Ui.tile(this, "🎙", "Mikrofon i kamera", "Kto nagrywa, na żywo") { go(MicCamActivity::class.java) },
            Ui.tile(this, "✅", "Utwardzanie", "Lista kroków przeciw podsłuchowi") { go(HardeningActivity::class.java) },
            Ui.tile(this, "🔒", "Blokada awaryjna", "Lockdown i szybka blokada ekranu") { go(LockdownActivity::class.java) },
            Ui.tile(this, "📶", "Fałszywe BTS", "Stacje bazowe, wykrywanie IMSI-catcherów") { go(CellActivity::class.java) },
            Ui.tile(this, "🛰", "GPS", "Satelity, zakłócanie i spoofing") { go(GnssActivity::class.java) },
            Ui.tile(this, "🔊", "Ultradźwięki", "Beacony 18–22 kHz, spektrogram") { go(UltrasoundActivity::class.java) },
            Ui.tile(this, "🏨", "Tryb hotelowy", "Ukryte kamery i urządzenia IoT") { go(HotelActivity::class.java) },
            Ui.tile(this, "🥷", "Prywatność w sieci", "Co zdradza telefon i jak to ukryć") { go(PrivacyActivity::class.java) },
            Ui.tile(this, "🫥", "Odcisk w sieci", "Ślad, szyfrowanie ruchu, Tor, root") { go(FingerprintActivity::class.java) },
            Ui.tile(this, "🏷", "Trackery", "AirTag, SmartTag, Tile wokół Ciebie") { filter = 3; buildChips(); selectNav(R.id.nav_scan) },
        )))

        box.addView(Ui.h2(this, "Sieć"))
        box.addView(Ui.grid(this, listOf(
            Ui.tile(this, "🖧", "Skaner LAN", "Urządzenia i porty w Twoim Wi-Fi") { go(LanActivity::class.java) },
            Ui.tile(this, "📈", "Monitor połączenia", "Ping, straty, evil twin") { go(ConnectionActivity::class.java) },
            Ui.tile(this, "💥", "Ataki Wi-Fi", "Deauth, beacon flood, KARMA") { go(WifiAttackActivity::class.java) },
            Ui.tile(this, "🔐", "Audyt routera", "Porty, UPnP, WPS, panel admina") { go(RouterActivity::class.java) },
            Ui.tile(this, "📊", "Kanały Wi-Fi", "Zajętość 2,4/5/6 GHz") { go(ChannelActivity::class.java) },
            Ui.tile(this, "🌐", "Ruch DNS", "Które apki z czym się łączą") { go(DnsActivity::class.java) },
            Ui.tile(this, "🦈", "Pełny ruch", "Jak Wireshark – Twój ruch, .pcap") { go(TrafficActivity::class.java) },
            Ui.tile(this, "📡", "ESP32", if (Esp32Client.connected) "Połączony" else "Probe requesty przez sniffer") { toggleEsp() },
        )))

        box.addView(Ui.h2(this, "Czujniki"))
        box.addView(Ui.grid(this, listOf(
            Ui.tile(this, "💳", "NFC", "Odczyt tagów i kart") { go(NfcActivity::class.java) },
            Ui.tile(this, "🧲", "Magnetometr", "Metal, przewody, magnesy") { go(MagnetActivity::class.java) },
        )))

        box.addView(Ui.h2(this, "Dane"))
        box.addView(Ui.grid(this, listOf(
            Ui.tile(this, "📄", "Raport z sesji", "Oś czasu i alerty w HTML") { makeReport() },
            Ui.tile(this, "🗺", "Mapa", "Pozycje urządzeń, OpenStreetMap") { go(MapActivity::class.java) },
            Ui.tile(this, "🕘", "Historia", "Sesje i znane urządzenia") { go(HistoryActivity::class.java) },
            Ui.tile(this, "💾", "Eksport", "CSV albo WiGLE") { exportMenu() },
        )))
    }

    private fun selectNav(id: Int) { findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = id }

    private fun toggleEsp() {
        if (Esp32Client.connected) { Esp32Client.disconnect(); toast("ESP32 rozłączony"); buildTools(); return }
        withPermissions {
            Esp32Client.connect(this)
            toast("ESP32: ${Esp32Client.state}. Dane zobaczysz w filtrze ESP32.")
        }
    }

    private fun exportMenu() {
        MaterialAlertDialogBuilder(this).setTitle("Eksport")
            .setItems(arrayOf("CSV (wszystkie dane)", "WiGLE CSV (wigle.net)")) { _, w -> if (w == 0) exportCsv() else exportWigle() }
            .show()
    }

    private fun makeReport() {
        thread {
            val r = try { Report.save(this) } catch (e: Exception) { null }
            runOnUiThread {
                if (r == null) { toast("Nie udało się zapisać raportu"); return@runOnUiThread }
                toast("Raport zapisany w Pobranych")
                try {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(r, "text/html").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                } catch (_: Exception) { }
            }
        }
    }

    // ---------- ustawienia ----------

    private fun buildSettings() {
        val box = settingsContent
        box.removeAllViews()
        box.addView(Ui.h1(this, "Ustawienia"))

        box.addView(Ui.h2(this, "Skanowanie"))
        box.addView(Ui.card(this).apply {
            addView(Ui.body(this@MainActivity, "Skan Wi-Fi co ${intervals[intervalIdx] / 1000} s"))
            addView(Ui.caption(this@MainActivity, "Krótszy interwał działa tylko z wyłączonym „Ograniczaniem skanowania Wi-Fi” w opcjach programisty."))
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            intervals.forEachIndexed { i, v ->
                row.addView(Ui.chip(this@MainActivity, "${v / 1000} s", if (i == intervalIdx) Ui.ACCENT else Ui.SURFACE2).apply {
                    textSize = 13f; setPadding(dp(14), dp(7), dp(14), dp(7))
                    setOnClickListener {
                        intervalIdx = i; prefs.edit().putInt("interval", i).apply(); buildSettings()
                        if (Store.running) toast("Zadziała po ponownym starcie skanowania")
                    }
                })
            }
            addView(row)
        })

        box.addView(Ui.h2(this, "Lista obserwowanych"))
        box.addView(Ui.card(this).apply {
            addView(Ui.body(this@MainActivity, "Reguł: ${Store.rules.size}"))
            addView(Ui.caption(this@MainActivity, "Prefiks MAC, BLE company ID albo fragment nazwy. Pasujące urządzenia są wyróżnione."))
            addView(Ui.button(this@MainActivity, "Edytuj listę", false) { editWatchlist() }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
            })
        })

        box.addView(Ui.h2(this, "Dane"))
        box.addView(Ui.card(this).apply {
            addView(Ui.body(this@MainActivity, "Bazy producentów: ${Lookup.ouiCount()} OUI, ${Lookup.companyCount()} firm Bluetooth"))
            addView(Ui.button(this@MainActivity, "Wyczyść bieżącą sesję", false) {
                Store.devices.clear(); Store.wifiScansOk = 0; Store.wifiScansRejected = 0; render(); toast("Wyczyszczono")
            }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
        })

        box.addView(Ui.h2(this, "Informacje"))
        box.addView(Ui.card(this).apply {
            addView(Ui.caption(this@MainActivity,
                "Skaner RF jest pasywny: nie wysyła ataków ani nie zakłóca sieci. " +
                    "Art. 66 ust. 4 pkt 4 Prawa o ruchu drogowym zakazuje wyposażania pojazdu w urządzenia ostrzegające o kontroli – nie używaj apki w ten sposób podczas jazdy."))
        })
    }

    // ---------- uprawnienia i start ----------

    private fun neededPermissions(): Array<String> {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            p += Manifest.permission.BLUETOOTH_SCAN
            p += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            p += Manifest.permission.NEARBY_WIFI_DEVICES
            p += Manifest.permission.POST_NOTIFICATIONS
        }
        return p.toTypedArray()
    }

    private fun withPermissions(action: () -> Unit) {
        val missing = neededPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) { action(); return }
        pendingAfterPerms = action
        requestPermissions(missing.toTypedArray(), 1)
    }

    private fun startScan() {
        val i = Intent(this, ScanService::class.java).putExtra(ScanService.EXTRA_INTERVAL, intervals[intervalIdx])
        ContextCompat.startForegroundService(this, i)
        handler.postDelayed({ render() }, 300)
    }

    private fun stopScan() {
        stopService(Intent(this, ScanService::class.java))
        Store.running = false
        render()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        val locOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val action = pendingAfterPerms
        pendingAfterPerms = null
        if (locOk) action?.invoke() else toast("Bez dokładnej lokalizacji Android nie pokaże wyników skanu Wi-Fi")
    }

    // ---------- lista ----------

    private fun render() {
        val running = Store.running
        btnStart.text = if (running) "Zatrzymaj" else "Rozpocznij skanowanie"
        btnStart.backgroundTintList = android.content.res.ColorStateList.valueOf(if (running) Ui.SURFACE2 else Ui.ACCENT)
        heroTitle.text = if (running) "Skanowanie aktywne" else "Skanowanie wyłączone"
        heroDot.background = Ui.rounded(if (running) Ui.OK else Ui.BAD, 5, this)

        val all = Store.devices.values.toList()
        val shown = all.filter { d ->
            when (filter) {
                1 -> d.type == "WIFI"
                2 -> d.type == "BLE"
                3 -> d.tracker != null
                4 -> Lookup.deviceCategory(d.vendor, d.name) != null
                5 -> d.match != null
                6 -> d.isNew
                7 -> d.source == "ESP32"
                else -> true
            } && (query.isEmpty() || d.mac.lowercase().contains(query) || d.name.lowercase().contains(query) ||
                d.vendor.lowercase().contains(query) || d.extra.lowercase().contains(query))
        }.sortedWith(compareByDescending<Device> { it.followAlerted }
            .thenByDescending { it.match != null }
            .thenByDescending { System.currentTimeMillis() - it.lastSeen < 15000 }
            .thenByDescending { it.rssi })

        val total = Store.wifiScansOk + Store.wifiScansRejected
        val parts = mutableListOf(
            "Wi-Fi ${all.count { it.type == "WIFI" }}", "BLE ${all.count { it.type == "BLE" }}",
            "trackery ${all.count { it.tracker != null }}", "nowe ${all.count { it.isNew }}",
        )
        if (Store.lat != null) parts += "GPS ✓"
        if (total >= 3 && Store.wifiScansRejected > 0) parts += "odrzucone skany ${Store.wifiScansRejected}"
        if (Esp32Client.state != "rozłączony") parts += "ESP32: ${Esp32Client.state}"
        val alerts = all.count { it.followAlerted }
        status.text = (if (alerts > 0) "⚠ $alerts tracker(y) podąża za Tobą · " else "") + parts.joinToString(" · ")
        adapter.submit(shown)
    }

    // ---------- lista obserwowanych ----------

    private fun editWatchlist() {
        val et = EditText(this).apply {
            setText(prefs.getString("watch", DEFAULT_WATCH))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 8
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Lista obserwowanych")
            .setView(et)
            .setPositiveButton("Zapisz") { _, _ ->
                val t = et.text.toString()
                prefs.edit().putString("watch", t).apply()
                Store.rules = Rule.parse(t)
                Store.rematchAll()
                render(); buildSettings()
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    // ---------- eksport ----------

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    private fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

    private fun exportCsv() {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder("type,mac,vendor,random_mac,name,rssi_last,rssi_best,first_seen,last_seen,count,lat,lon,freq,security,tracker,new,extra,watch_match\n")
        for (d in Store.devices.values.sortedBy { it.firstSeen }) {
            sb.append(listOf(
                d.type, d.mac, q(d.vendor), d.randomMac.toString(), q(d.name), d.rssi.toString(), d.bestRssi.toString(),
                fmt.format(Date(d.firstSeen)), fmt.format(Date(d.lastSeen)), d.count.toString(),
                d.lat?.toString() ?: "", d.lon?.toString() ?: "", d.freq.toString(), q(d.security), q(d.tracker ?: ""),
                d.isNew.toString(), q(d.extra), q(d.match ?: ""),
            ).joinToString(",")).append('\n')
        }
        Downloads.save(this, "skaner_${stamp()}.csv", "text/csv", sb.toString().toByteArray())?.let { toast("Zapisano w Pobranych") }
    }

    private fun exportWigle() {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("WigleWifi-1.4,appRelease=SkanerRF,model=${Build.MODEL},release=${Build.VERSION.RELEASE},device=${Build.DEVICE},display=${Build.DISPLAY},board=${Build.BOARD},brand=${Build.BRAND}\n")
        sb.append("MAC,SSID,AuthMode,FirstSeen,Channel,RSSI,CurrentLatitude,CurrentLongitude,AltitudeMeters,AccuracyMeters,Type\n")
        var n = 0
        for (d in Store.devices.values) {
            val la = d.lat ?: continue; val lo = d.lon ?: continue
            when (d.type) {
                "WIFI" -> sb.append("${d.mac.lowercase()},${q(d.name)},${q(d.capabilities)},${fmt.format(Date(d.firstSeen))},${d.channel},${d.bestRssi},$la,$lo,0,10,WIFI\n")
                "BLE" -> sb.append("${d.mac.lowercase()},${q(d.name)},Misc [LE],${fmt.format(Date(d.firstSeen))},0,${d.bestRssi},$la,$lo,0,10,BLE\n")
                else -> continue
            }
            n++
        }
        if (n == 0) { toast("Brak urządzeń z pozycją GPS – włącz lokalizację i poskanuj chwilę"); return }
        Downloads.save(this, "wigle_${stamp()}.csv", "text/csv", sb.toString().toByteArray())?.let { toast("Zapisano w Pobranych") }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        const val DEFAULT_WATCH = """# Jedna reguła na linię:
# AA:BB:CC        -> początek adresu MAC (OUI)
# cid:0x004C      -> BLE company ID (np. 0x004C = Apple)
# name:tekst      -> fragment nazwy BLE/SSID albo producenta
# tekst           -> to samo co name:
"""
    }
}

object Downloads {
    fun save(ctx: Context, name: String, mime: String, data: ByteArray): android.net.Uri? = try {
        val cv = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
        ctx.contentResolver.openOutputStream(uri)!!.use { it.write(data) }
        uri
    } catch (e: Exception) { null }
}

class DeviceAdapter(private val onClick: (Device) -> Unit) : RecyclerView.Adapter<DeviceAdapter.VH>() {
    private var items: List<Device> = emptyList()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun submit(list: List<Device>) { items = list; notifyDataSetChanged() }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val root: View = v.findViewById(R.id.root)
        val icon: TextView = v.findViewById(R.id.icon)
        val title: TextView = v.findViewById(R.id.title)
        val rssi: TextView = v.findViewById(R.id.rssi)
        val line2: TextView = v.findViewById(R.id.line2)
        val line3: TextView = v.findViewById(R.id.line3)
    }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        VH(LayoutInflater.from(p.context).inflate(R.layout.item_device, p, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val d = items[pos]
        val ctx = h.root.context
        val age = (System.currentTimeMillis() - d.lastSeen) / 1000
        val label = when {
            d.name.isNotBlank() -> d.name
            d.type == "WIFI" -> "(ukryta sieć)"
            d.vendor.isNotBlank() && !d.randomMac -> d.vendor
            else -> "(bez nazwy)"
        }
        val camIot = Lookup.deviceCategory(d.vendor, d.name)
        val cat = camIot ?: if (d.type == "BLE") GattDecode.guessFromAdvert(d.name, d.vendor, d.serviceUuids) else null
        h.icon.text = when {
            camIot == "Kamera" -> "📷"; camIot == "IoT" -> "💡"
            cat == "ciśnieniomierz" || cat == "glukometr" || cat == "termometr" || cat == "pulsoksymetr" || cat == "waga" -> "🩺"
            cat == "opaska fitness" || cat == "smartwatch" || cat == "zegarek sportowy" -> "⌚"
            cat == "słuchawki" || cat == "głośnik/słuchawki" -> "🎧"
            cat == "lokalizator" -> "🏷"
            d.type == "WIFI" -> "📶"; d.type == "BLE" -> if (d.tracker != null) "🏷" else "🔵"; d.type == "PROBE" -> "📡"; else -> "🔗"
        }
        val (iconBg, cardBg) = when {
            d.followAlerted -> Ui.BAD to Color.parseColor("#3A1E28")
            d.match != null -> Ui.WARN to Color.parseColor("#3A2E1E")
            d.tracker != null -> Ui.ACCENT to Color.parseColor("#2A2342")
            else -> Ui.ACCENT_SOFT to Ui.SURFACE
        }
        h.icon.background = Ui.rounded(iconBg, 12, ctx)
        h.root.background = Ui.rounded(cardBg, 16, ctx)
        h.title.text = (if (d.isNew) "🆕 " else "") + label
        h.rssi.text = "${d.rssi} dBm"
        h.rssi.setTextColor(when {
            d.rssi >= -60 -> Ui.OK
            d.rssi >= -80 -> Ui.WARN
            else -> Ui.TEXT2
        })
        val vend = if (d.randomMac) "losowy MAC" else d.vendor.take(28)
        h.line2.text = "${d.mac}  $vend"
        h.line3.text = (if (d.followAlerted) "⚠ PODĄŻA ZA TOBĄ · " else "") +
            (if (cat != null) "$cat · " else "") +
            (if (d.match != null) "★ ${d.match} · " else "") + d.extra.ifBlank { "×${d.count} · ${timeFmt.format(Date(d.lastSeen))}" }
        h.root.alpha = if (age > 15) 0.5f else 1f
        h.root.setOnClickListener { onClick(d) }
    }
}
