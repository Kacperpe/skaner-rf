package pl.kacperpe.skanerrf

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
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
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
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
    private lateinit var btnStart: MaterialButton
    private lateinit var btnFilter: Button
    private lateinit var btnInterval: Button
    private val filters = arrayOf("Wszystko", "Wi-Fi", "Bluetooth LE", "Trackery", "Kamery/IoT", "Obserwowane", "Nowe", "ESP32")
    private var filter = 0
    private var query = ""
    private var page = 0
    private val samples = mutableListOf<SignalSample>()
    private val intervals = longArrayOf(2000, 5000, 10000, 30000)
    private var intervalIdx = 1
    private var pendingAfterPerms: (() -> Unit)? = null

    private val pageIds = intArrayOf(R.id.pageOverview, R.id.pageSpectrum, R.id.pageDevices, R.id.pageTools, R.id.pageSettings)
    private val navIds = intArrayOf(R.id.navOverview, R.id.navSpectrum, R.id.navDevices, R.id.navTools, R.id.navSettings)

    private val prefs by lazy { getSharedPreferences("skaner", MODE_PRIVATE) }

    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        thread { Lookup.load(applicationContext); runOnUiThread { renderSettings() } }
        ScanService.createChannels(this)

        val screen = findViewById<View>(R.id.screen)
        val pad = intArrayOf(screen.paddingLeft, screen.paddingTop, screen.paddingRight, screen.paddingBottom)
        ViewCompat.setOnApplyWindowInsetsListener(screen) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(pad[0] + bars.left, pad[1] + bars.top, pad[2] + bars.right, pad[3] + bars.bottom)
            val keyboard = insets.isVisible(WindowInsetsCompat.Type.ime())
            findViewById<View>(R.id.dashboard).visibility = if (keyboard) View.GONE else View.VISIBLE
            insets
        }
        ViewCompat.requestApplyInsets(screen)

        status = findViewById(R.id.status)
        btnStart = findViewById(R.id.btnStart)
        btnFilter = findViewById(R.id.btnFilter)
        btnInterval = findViewById(R.id.btnInterval)
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
            itemAnimator = null
        }

        Store.rules = Rule.parse(prefs.getString("watch", DEFAULT_WATCH) ?: "")
        intervalIdx = prefs.getInt("interval", 1).coerceIn(intervals.indices)

        navIds.forEachIndexed { i, id -> findViewById<View>(id).setOnClickListener { selectPage(i) } }
        findViewById<View>(R.id.openDevices).setOnClickListener { selectPage(PAGE_DEVICES) }

        btnStart.setOnClickListener { if (Store.running) stopScan() else withPermissions { startScan() } }
        btnFilter.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle("Filtr urządzeń")
                .setSingleChoiceItems(filters, filter) { dialog, which -> setFilter(which); dialog.dismiss() }
                .setNegativeButton("Anuluj", null).show()
        }
        btnInterval.setOnClickListener {
            val choices = intervals.map { "${it / 1000} s" }.toTypedArray()
            MaterialAlertDialogBuilder(this).setTitle("Interwał skanu Wi-Fi")
                .setSingleChoiceItems(choices, intervalIdx) { dialog, which ->
                    intervalIdx = which
                    prefs.edit().putInt("interval", intervalIdx).apply()
                    renderSettings()
                    if (Store.running) toast("Nowy interwał zadziała po ponownym starcie skanowania")
                    dialog.dismiss()
                }.setNegativeButton("Anuluj", null).show()
        }
        findViewById<Button>(R.id.btnWatch).setOnClickListener { editWatchlist() }
        findViewById<Button>(R.id.btnExport).setOnClickListener { exportMenu() }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle("Wyczyścić wyniki?")
                .setMessage("Usunie bieżącą listę urządzeń i liczniki. Reguły pozostaną bez zmian.")
                .setNegativeButton("Anuluj", null)
                .setPositiveButton("Wyczyść") { _, _ ->
                    samples.clear(); Store.devices.clear(); Store.wifiScansOk = 0; Store.wifiScansRejected = 0
                    render(); toast("Wyczyszczono")
                }.show()
        }
        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim()?.lowercase() ?: ""; render() }
        })

        filter = savedInstanceState?.getInt("filter") ?: 0
        btnFilter.text = "Filtr: ${filters[filter]}"
        buildTools()
        renderSettings()
        selectPage(savedInstanceState?.getInt("page") ?: 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", page)
        outState.putInt("filter", filter)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(refresh) }

    // ---------- nawigacja ----------

    private fun selectPage(index: Int) {
        page = index.coerceIn(pageIds.indices)
        pageIds.forEachIndexed { i, id -> findViewById<View>(id).visibility = if (i == page) View.VISIBLE else View.GONE }
        navIds.forEachIndexed { i, id ->
            findViewById<TextView>(id).apply {
                isSelected = i == page
                setTextColor(color(if (i == page) R.color.rf_primary else R.color.rf_muted))
                background = if (i == page) Ui.rounded(color(R.color.rf_border), 12, this@MainActivity) else null
            }
        }
        if (page == PAGE_TOOLS) buildTools()
        if (page == PAGE_SETTINGS) renderSettings()
    }

    private fun setFilter(i: Int) {
        filter = i
        btnFilter.text = "Filtr: ${filters[i]}"
        render()
    }

    private fun color(id: Int) = ContextCompat.getColor(this, id)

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
            Ui.tile(this, "🏷", "Trackery", "AirTag, SmartTag, Tile wokół Ciebie") { setFilter(FILTER_TRACKERS); selectPage(PAGE_DEVICES) },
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

    private fun renderSettings() {
        btnInterval.text = "Wi-Fi co ${intervals[intervalIdx] / 1000} s"
        findViewById<Button>(R.id.btnWatch).text = "Reguły (${Store.rules.size})"
        findViewById<TextView>(R.id.dbInfo).text =
            "Bazy producentów: ${Lookup.ouiCount()} OUI, ${Lookup.companyCount()} firm Bluetooth"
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

    // ---------- render ----------

    private fun render() {
        val running = Store.running
        btnStart.text = if (running) "■  Zatrzymaj skanowanie" else "▶  Rozpocznij skanowanie"
        btnStart.backgroundTintList = ColorStateList.valueOf(color(if (running) R.color.rf_surface2 else R.color.rf_primary))
        btnStart.setTextColor(color(if (running) R.color.rf_text else R.color.rf_on_primary))
        btnStart.strokeColor = ColorStateList.valueOf(color(R.color.rf_border))
        btnStart.strokeWidth = if (running) resources.displayMetrics.density.toInt() else 0
        findViewById<TextView>(R.id.scanState).apply {
            text = if (running) "●  Skanowanie aktywne" else "○  Skanowanie zatrzymane"
            setTextColor(color(if (running) R.color.rf_success else R.color.rf_muted))
        }

        val now = System.currentTimeMillis()
        val all = Store.devices.values.map { DeviceRow.from(it) }
        val fresh = all.filter { !it.stale && it.rssi in -126..0 }
        if (running && (samples.lastOrNull()?.time ?: 0L) + 1000 <= now) samples.add(SignalSample(now, fresh.maxOfOrNull { it.rssi }))
        samples.removeAll { it.time < now - 60000 }
        if (page == PAGE_OVERVIEW) findViewById<SignalChart>(R.id.overviewChart).update(samples, now)
        if (page == PAGE_SPECTRUM) findViewById<SignalChart>(R.id.spectrumChart).update(samples, now)

        findViewById<TextView>(R.id.wifiCount).text = all.count { it.type == "WIFI" }.toString()
        findViewById<TextView>(R.id.bleCount).text = all.count { it.type == "BLE" }.toString()
        findViewById<TextView>(R.id.watchCount).text = all.count { it.match != null }.toString()
        findViewById<TextView>(R.id.trackerCount).text = all.count { it.tracker != null }.toString()
        findViewById<TextView>(R.id.iotCount).text = all.count { it.camIot != null }.toString()
        findViewById<TextView>(R.id.newCount).text = all.count { it.isNew }.toString()
        findViewById<TextView>(R.id.detectedSummary).text =
            if (all.isEmpty()) "Brak urządzeń" else "${all.size} wykrytych · ${fresh.size} aktywnych"

        val alerts = all.count { it.followAlerted }
        findViewById<TextView>(R.id.alertBanner).apply {
            visibility = if (alerts > 0) View.VISIBLE else View.GONE
            text = "⚠  $alerts tracker(y) podąża za Tobą – sprawdź filtr Trackery"
            setOnClickListener { setFilter(FILTER_TRACKERS); selectPage(PAGE_DEVICES) }
        }

        val shown = all.filter { d ->
            when (filter) {
                1 -> d.type == "WIFI"
                2 -> d.type == "BLE"
                3 -> d.tracker != null
                4 -> d.camIot != null
                5 -> d.match != null
                6 -> d.isNew
                7 -> d.source == "ESP32"
                else -> true
            } && (query.isEmpty() || d.mac.lowercase().contains(query) || d.name.lowercase().contains(query) ||
                d.vendor.lowercase().contains(query) || d.extra.lowercase().contains(query))
        }.sortedWith(compareByDescending<DeviceRow> { it.followAlerted }
            .thenByDescending { it.match != null }
            .thenByDescending { !it.stale }
            .thenByDescending { it.rssi })

        val total = Store.wifiScansOk + Store.wifiScansRejected
        val parts = mutableListOf("Reguły: ${Store.rules.size}", if (Store.lat != null) "GPS ✓" else "brak GPS")
        if (total >= 3) parts += if (Store.wifiScansRejected == 0) "Wi-Fi: brak odrzuconych skanów" else "odrzucone skany Wi-Fi: ${Store.wifiScansRejected}"
        if (Esp32Client.state != "rozłączony") parts += "ESP32: ${Esp32Client.state}"
        status.text = parts.joinToString(" · ")

        findViewById<TextView>(R.id.resultsCount).text = "Urządzenia  ·  ${shown.size} / ${all.size}"
        findViewById<TextView>(R.id.emptyState).apply {
            visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            text = when {
                all.isNotEmpty() -> "Brak wyników dla wybranego filtra."
                running -> "Oczekiwanie na wykrycie urządzeń…"
                else -> "Rozpocznij skanowanie, aby zobaczyć urządzenia w pobliżu."
            }
        }
        adapter.submitList(shown)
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
                render(); renderSettings()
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
        const val PAGE_OVERVIEW = 0
        const val PAGE_SPECTRUM = 1
        const val PAGE_DEVICES = 2
        const val PAGE_TOOLS = 3
        const val PAGE_SETTINGS = 4
        const val FILTER_TRACKERS = 3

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

/** Niezmienny zrzut urządzenia dla UI – mutowalnych obiektów ze Store nie wolno dawać do DiffUtil. */
data class DeviceRow(
    val key: String, val type: String, val name: String, val mac: String, val vendor: String,
    val randomMac: Boolean, val rssi: Int, val bestRssi: Int, val count: Int, val lastSeen: Long,
    val stale: Boolean, val extra: String, val match: String?, val tracker: String?,
    val followAlerted: Boolean, val isNew: Boolean, val source: String,
    val camIot: String?, val category: String?,
) {
    companion object {
        fun from(d: Device): DeviceRow {
            val r = synchronized(d) {
                DeviceRow(d.key, d.type, d.name, d.mac, d.vendor, d.randomMac, d.rssi, d.bestRssi, d.count,
                    d.lastSeen, System.currentTimeMillis() - d.lastSeen > 15000, d.extra, d.match, d.tracker,
                    d.followAlerted, d.isNew, d.source, null, null)
            }
            val camIot = Lookup.deviceCategory(r.vendor, r.name)
            val cat = camIot ?: if (r.type == "BLE") GattDecode.guessFromAdvert(r.name, r.vendor, d.serviceUuids) else null
            return r.copy(camIot = camIot, category = cat)
        }
    }
}

class DeviceAdapter(private val onClick: (DeviceRow) -> Unit) :
    ListAdapter<DeviceRow, DeviceAdapter.VH>(object : DiffUtil.ItemCallback<DeviceRow>() {
        override fun areItemsTheSame(a: DeviceRow, b: DeviceRow) = a.key == b.key
        override fun areContentsTheSame(a: DeviceRow, b: DeviceRow) = a == b
    }) {
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val root: View = v.findViewById(R.id.root)
        val type: TextView = v.findViewById(R.id.deviceType)
        val title: TextView = v.findViewById(R.id.title)
        val rssi: TextView = v.findViewById(R.id.rssi)
        val signal: ProgressBar = v.findViewById(R.id.signal)
        val line2: TextView = v.findViewById(R.id.line2)
        val line3: TextView = v.findViewById(R.id.line3)
        val seen: TextView = v.findViewById(R.id.seen)
    }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        VH(LayoutInflater.from(p.context).inflate(R.layout.item_device, p, false))

    override fun onBindViewHolder(h: VH, pos: Int) {
        val d = getItem(pos)
        val ctx = h.root.context
        fun color(id: Int) = ContextCompat.getColor(ctx, id)

        val icon = when {
            d.camIot == "Kamera" -> "📷"; d.camIot == "IoT" -> "💡"
            d.category in setOf("ciśnieniomierz", "glukometr", "termometr", "pulsoksymetr", "waga") -> "🩺"
            d.category in setOf("opaska fitness", "smartwatch", "zegarek sportowy") -> "⌚"
            d.category in setOf("słuchawki", "głośnik/słuchawki") -> "🎧"
            d.category == "lokalizator" || d.tracker != null -> "🏷"
            d.type == "WIFI" -> "📶"; d.type == "BLE" -> "🔵"; d.type == "PROBE" -> "📡"; else -> "🔗"
        }
        val typeName = when (d.type) {
            "WIFI" -> "WI-FI"; "BLE" -> "BLUETOOTH LE"; "PROBE" -> "PROBE (ESP32)"; "CLIENT" -> "KLIENT (ESP32)"; else -> d.type
        }
        val tags = listOfNotNull(
            "$icon  $typeName",
            d.category?.uppercase(),
            d.tracker?.let { "TRACKER" },
            if (d.match != null) "★ OBSERWOWANE" else null,
            if (d.isNew) "NOWE" else null,
        )
        h.type.text = tags.joinToString("  ·  ")
        h.type.setTextColor(color(when {
            d.followAlerted -> R.color.rf_error
            d.match != null -> R.color.rf_warning
            else -> R.color.rf_primary
        }))

        h.title.text = when {
            d.name.isNotBlank() -> d.name
            d.type == "WIFI" -> "Ukryta sieć"
            d.vendor.isNotBlank() && !d.randomMac -> d.vendor
            else -> "Bez nazwy"
        }
        h.rssi.text = "${d.rssi} dBm"
        val signalColor = when {
            d.rssi >= -60 -> R.color.rf_success
            d.rssi >= -80 -> R.color.rf_warning
            else -> R.color.rf_muted
        }
        h.rssi.setTextColor(color(signalColor))
        h.signal.progressTintList = ColorStateList.valueOf(color(signalColor))
        // Skala względna -100…-40 dBm; to nie jest odległość ani procent.
        h.signal.progress = ((d.rssi + 100) * 100 / 60).coerceIn(0, 100)

        h.line2.text = d.mac + "  ·  " + (if (d.randomMac) "losowy MAC" else d.vendor.ifBlank { "nieznany producent" }.take(32))
        h.line3.text = listOfNotNull(
            if (d.followAlerted) "⚠ PODĄŻA ZA TOBĄ" else null,
            d.tracker,
            d.match?.let { "Reguła: $it" },
            d.extra.takeIf { it.isNotBlank() },
        ).joinToString("  ·  ")
        h.line3.setTextColor(color(if (d.followAlerted) R.color.rf_error else R.color.rf_muted))
        h.line3.visibility = if (h.line3.text.isBlank()) View.GONE else View.VISIBLE
        h.seen.text = "${if (d.stale) "Nieaktualne" else "Ostatnio"} ${timeFmt.format(Date(d.lastSeen))}  ·  ×${d.count}  ·  max ${d.bestRssi} dBm"

        h.root.setBackgroundResource(when {
            d.followAlerted -> R.drawable.rf_card_alert
            d.match != null -> R.drawable.rf_card_watch
            else -> R.drawable.rf_card
        })
        h.root.alpha = if (d.stale) 0.55f else 1f
        h.root.setOnClickListener { onClick(d) }
    }
}
