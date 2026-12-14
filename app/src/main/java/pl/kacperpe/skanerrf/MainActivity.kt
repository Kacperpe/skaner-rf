package pl.kacperpe.skanerrf

import android.Manifest
import android.content.ContentValues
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
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val adapter = DeviceAdapter { d -> startActivity(Intent(this, DetailActivity::class.java).putExtra("key", d.key)) }
    private lateinit var status: TextView
    private lateinit var btnStart: Button
    private lateinit var btnFilter: Button
    private lateinit var btnInterval: Button
    private val filters = arrayOf("Wszystko", "Tylko Wi-Fi", "Tylko BLE", "Trackery", "Obserwowane", "Nowe", "ESP32")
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
        btnStart = findViewById(R.id.btnStart)
        btnFilter = findViewById(R.id.btnFilter)
        btnInterval = findViewById(R.id.btnInterval)
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        Store.rules = Rule.parse(prefs.getString("watch", DEFAULT_WATCH) ?: "")
        intervalIdx = prefs.getInt("interval", 1).coerceIn(intervals.indices)
        btnInterval.text = intervalLabel()

        btnStart.setOnClickListener { if (Store.running) stopScan() else withPermissions { startScan() } }
        btnFilter.setOnClickListener {
            filter = (filter + 1) % filters.size
            btnFilter.text = filters[filter]
            render()
        }
        btnInterval.setOnClickListener {
            intervalIdx = (intervalIdx + 1) % intervals.size
            prefs.edit().putInt("interval", intervalIdx).apply()
            btnInterval.text = intervalLabel()
            if (Store.running) toast("Nowy interwał zadziała po ponownym starcie")
        }
        findViewById<Button>(R.id.btnWatch).setOnClickListener { editWatchlist() }
        findViewById<Button>(R.id.btnExport).setOnClickListener { moreMenu() }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            Store.devices.clear(); Store.wifiScansOk = 0; Store.wifiScansRejected = 0; render()
        }
        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim()?.lowercase() ?: ""; render() }
        })
    }

    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(refresh) }

    private fun intervalLabel() = "Wi-Fi co ${intervals[intervalIdx] / 1000} s"

    // ---------- menu "Więcej" ----------

    private fun moreMenu() {
        val esp = if (Esp32Client.connected) "Rozłącz ESP32 (${Esp32Client.state})" else "Połącz z ESP32"
        val items = arrayOf(
            "📊 Analizator kanałów Wi-Fi", "🗺 Mapa urządzeń", "🕘 Historia i sesje",
            "🌐 Ruch DNS aplikacji (VPN)", "📡 $esp",
            "💾 Eksport CSV", "💾 Eksport WiGLE (do wigle.net)",
        )
        MaterialAlertDialogBuilder(this).setTitle("Więcej").setItems(items) { _, which ->
            when (which) {
                0 -> startActivity(Intent(this, ChannelActivity::class.java))
                1 -> startActivity(Intent(this, MapActivity::class.java))
                2 -> startActivity(Intent(this, HistoryActivity::class.java))
                3 -> startActivity(Intent(this, DnsActivity::class.java))
                4 -> if (Esp32Client.connected) Esp32Client.disconnect() else withPermissions {
                    Esp32Client.connect(this)
                    toast("ESP32: ${Esp32Client.state}. Dane pojawią się na liście (filtr ESP32).")
                    if (!Store.running) toast("Uwaga: włącz też skanowanie (Start), żeby zapisywać historię i GPS.")
                }
                5 -> exportCsv()
                6 -> exportWigle()
            }
        }.show()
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
        btnStart.text = if (Store.running) "Stop" else "Start"
        val all = Store.devices.values.toList()
        val shown = all.filter { d ->
            when (filter) {
                1 -> d.type == "WIFI"
                2 -> d.type == "BLE"
                3 -> d.tracker != null
                4 -> d.match != null
                5 -> d.isNew
                6 -> d.source == "ESP32"
                else -> true
            } && (query.isEmpty() || d.mac.lowercase().contains(query) || d.name.lowercase().contains(query) ||
                d.vendor.lowercase().contains(query) || d.extra.lowercase().contains(query))
        }.sortedWith(compareByDescending<Device> { it.followAlerted }
            .thenByDescending { it.match != null }
            .thenByDescending { System.currentTimeMillis() - it.lastSeen < 15000 }
            .thenByDescending { it.rssi })

        val total = Store.wifiScansOk + Store.wifiScansRejected
        val throttleInfo = when {
            total < 3 -> ""
            Store.wifiScansRejected == 0 -> " · dławienie Wi-Fi wyłączone ✓"
            else -> " · odrzucone skany Wi-Fi: ${Store.wifiScansRejected}"
        }
        val gps = if (Store.lat != null) " · GPS ✓" else " · brak GPS"
        val trackers = all.count { it.tracker != null }
        val esp = if (Esp32Client.connected || Esp32Client.state != "rozłączony") " · ESP32: ${Esp32Client.state} (${Esp32Client.lines})" else ""
        status.text = "Wi-Fi: ${all.count { it.type == "WIFI" }} · BLE: ${all.count { it.type == "BLE" }} · " +
            "trackery: $trackers · nowe: ${all.count { it.isNew }} · obserwowane: ${all.count { it.match != null }}$gps$throttleInfo$esp"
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
                render()
            }
            .setNegativeButton("Anuluj", null)
            .show()
    }

    // ---------- eksport ----------

    private fun saveDownload(name: String, mime: String, data: ByteArray) {
        try {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw IllegalStateException("insert null")
            contentResolver.openOutputStream(uri)!!.use { it.write(data) }
            toast("Zapisano w Pobranych: $name")
        } catch (e: Exception) {
            toast("Błąd zapisu: ${e.message}")
        }
    }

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
        saveDownload("skaner_${stamp()}.csv", "text/csv", sb.toString().toByteArray())
    }

    /** Format WiGLE CSV 1.4 – do wgrania na wigle.net albo otwarcia w innych narzędziach. */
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
        saveDownload("wigle_${stamp()}.csv", "text/csv", sb.toString().toByteArray())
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

class DeviceAdapter(private val onClick: (Device) -> Unit) : RecyclerView.Adapter<DeviceAdapter.VH>() {
    private var items: List<Device> = emptyList()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun submit(list: List<Device>) { items = list; notifyDataSetChanged() }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val root: View = v.findViewById(R.id.root)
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
        val age = (System.currentTimeMillis() - d.lastSeen) / 1000
        val label = when {
            d.name.isNotBlank() -> d.name
            d.type == "WIFI" -> "(ukryta sieć)"
            d.vendor.isNotBlank() && !d.randomMac -> d.vendor
            else -> "(bez nazwy)"
        }
        val icon = when (d.type) { "WIFI" -> "📶"; "BLE" -> if (d.tracker != null) "🏷" else "🔵"; "PROBE" -> "📡"; else -> "🔗" }
        h.title.text = (if (d.isNew) "🆕 " else "") + "$icon $label"
        h.rssi.text = "${d.rssi} dBm"
        val vend = if (d.randomMac) "losowy MAC" else d.vendor.take(28)
        h.line2.text = "${d.mac}  ${vend}  ×${d.count}  ${timeFmt.format(Date(d.lastSeen))}"
        h.line3.text = (if (d.followAlerted) "⚠ PODĄŻA ZA TOBĄ · " else "") +
            (if (d.match != null) "★ ${d.match}  ·  " else "") + d.extra
        h.root.setBackgroundColor(when {
            d.followAlerted -> Color.argb(90, 244, 67, 54)
            d.match != null -> Color.argb(70, 255, 170, 0)
            d.tracker != null -> Color.argb(50, 156, 39, 176)
            age > 15 -> Color.argb(25, 128, 128, 128)
            else -> Color.TRANSPARENT
        })
        h.root.alpha = if (age > 15) 0.55f else 1f
        h.root.setOnClickListener { onClick(d) }
    }
}
