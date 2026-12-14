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

class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val adapter = DeviceAdapter()
    private lateinit var status: TextView
    private lateinit var btnStart: Button
    private lateinit var btnFilter: Button
    private lateinit var btnInterval: Button
    private var filter = 0 // 0 wszystko, 1 Wi-Fi, 2 BLE, 3 tylko obserwowane
    private var query = ""
    private val intervals = longArrayOf(2000, 5000, 10000, 30000)
    private var intervalIdx = 1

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

        btnStart.setOnClickListener { if (Store.running) stopScan() else startScan() }
        btnFilter.setOnClickListener {
            filter = (filter + 1) % 4
            btnFilter.text = arrayOf("Wszystko", "Tylko Wi-Fi", "Tylko BLE", "Tylko obserwowane")[filter]
            render()
        }
        btnInterval.setOnClickListener {
            intervalIdx = (intervalIdx + 1) % intervals.size
            prefs.edit().putInt("interval", intervalIdx).apply()
            btnInterval.text = intervalLabel()
            if (Store.running) toast("Nowy interwał zadziała po ponownym starcie")
        }
        findViewById<Button>(R.id.btnWatch).setOnClickListener { editWatchlist() }
        findViewById<Button>(R.id.btnExport).setOnClickListener { exportCsv() }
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

    // ---------- uprawnienia i start ----------

    private fun neededPermissions(): Array<String> {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) p += Manifest.permission.BLUETOOTH_SCAN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            p += Manifest.permission.NEARBY_WIFI_DEVICES
            p += Manifest.permission.POST_NOTIFICATIONS
        }
        return p.toTypedArray()
    }

    private fun startScan() {
        val missing = neededPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
            return
        }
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
        if (locOk) startScan() else toast("Bez dokładnej lokalizacji Android nie pokaże wyników skanu Wi-Fi")
    }

    // ---------- lista ----------

    private fun render() {
        btnStart.text = if (Store.running) "Stop" else "Start"
        val all = Store.devices.values.toList()
        val shown = all.filter { d ->
            when (filter) {
                1 -> d.type == "WIFI"
                2 -> d.type == "BLE"
                3 -> d.match != null
                else -> true
            } && (query.isEmpty() || d.mac.lowercase().contains(query) || d.name.lowercase().contains(query))
        }.sortedWith(compareByDescending<Device> { it.match != null }
            .thenByDescending { System.currentTimeMillis() - it.lastSeen < 15000 }
            .thenByDescending { it.rssi })

        val total = Store.wifiScansOk + Store.wifiScansRejected
        val throttleInfo = when {
            total < 3 -> ""
            Store.wifiScansRejected == 0 -> " · dławienie Wi-Fi: wyłączone ✓"
            else -> " · odrzucone skany Wi-Fi: ${Store.wifiScansRejected} (włączone dławienie?)"
        }
        val gps = if (Store.lat != null) " · GPS ✓" else " · brak GPS"
        status.text = "Wi-Fi: ${all.count { it.type == "WIFI" }} · BLE: ${all.count { it.type == "BLE" }} · " +
            "obserwowane: ${all.count { it.match != null }} · reguł: ${Store.rules.size}$gps$throttleInfo"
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

    private fun exportCsv() {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder("type,mac,oui,random_mac,name,rssi_last,rssi_best,first_seen,last_seen,count,lat,lon,extra,watch_match\n")
        fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
        for (d in Store.devices.values.sortedBy { it.firstSeen }) {
            sb.append(listOf(
                d.type, d.mac, d.oui, d.randomMac.toString(), q(d.name), d.rssi.toString(), d.bestRssi.toString(),
                fmt.format(Date(d.firstSeen)), fmt.format(Date(d.lastSeen)), d.count.toString(),
                d.lat?.toString() ?: "", d.lon?.toString() ?: "", q(d.extra), q(d.match ?: ""),
            ).joinToString(",")).append('\n')
        }
        val name = "skaner_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".csv"
        try {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw IllegalStateException("insert null")
            contentResolver.openOutputStream(uri)!!.use { it.write(sb.toString().toByteArray()) }
            toast("Zapisano w Pobranych: $name")
        } catch (e: Exception) {
            toast("Błąd zapisu: ${e.message}")
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        const val DEFAULT_WATCH = """# Jedna reguła na linię:
# AA:BB:CC        -> początek adresu MAC (OUI)
# cid:0x004C      -> BLE company ID (np. 0x004C = Apple)
# name:tekst      -> fragment nazwy BLE albo SSID
# tekst           -> to samo co name:
"""
    }
}

class DeviceAdapter : RecyclerView.Adapter<DeviceAdapter.VH>() {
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
        val label = if (d.name.isNotBlank()) d.name else if (d.type == "WIFI") "(ukryta sieć)" else "(bez nazwy)"
        h.title.text = "${if (d.type == "WIFI") "📶" else "🔵"} $label"
        h.rssi.text = "${d.rssi} dBm"
        h.line2.text = "${d.mac}${if (d.randomMac) "  losowy MAC" else ""}  ×${d.count}  ${timeFmt.format(Date(d.lastSeen))}"
        h.line3.text = (if (d.match != null) "★ ${d.match}  ·  " else "") + d.extra
        h.root.setBackgroundColor(when {
            d.match != null -> Color.argb(70, 255, 170, 0)
            age > 15 -> Color.argb(25, 128, 128, 128)
            else -> Color.TRANSPARENT
        })
        h.root.alpha = if (age > 15) 0.55f else 1f
    }
}
