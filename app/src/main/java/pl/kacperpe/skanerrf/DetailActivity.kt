package pl.kacperpe.skanerrf

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.pow

class DetailActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var key: String
    private lateinit var big: TextView
    private lateinit var sub: TextView
    private lateinit var graph: RssiGraphView
    private lateinit var info: TextView
    private lateinit var gattOut: TextView
    private lateinit var btnSound: Button
    private var sound = false
    private var tone: ToneGenerator? = null
    private var nextBeep = 0L
    private var gatt: BluetoothGatt? = null
    private val gattLog = StringBuilder()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        key = intent.getStringExtra("key") ?: run { finish(); return }

        val pad = dp(12)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        big = TextView(this).apply { setTextColor(Ui.TEXT); textSize = 52f; typeface = Typeface.MONOSPACE; gravity = Gravity.CENTER }
        sub = TextView(this).apply { textSize = 14f; gravity = Gravity.CENTER }
        graph = RssiGraphView(this)
        btnSound = com.google.android.material.button.MaterialButton(this).apply { text = "🔇 Dźwięk namierzania"; setOnClickListener { toggleSound() } }
        val btnGatt = com.google.android.material.button.MaterialButton(this).apply { text = "Połącz (GATT) i odczytaj usługi"; setOnClickListener { connectGatt() } }
        info = TextView(this).apply { textSize = 13f; setTextIsSelectable(true); setPadding(0, pad, 0, 0) }
        gattOut = TextView(this).apply { textSize = 12f; typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(0, pad, 0, 0) }

        col.addView(big)
        col.addView(sub)
        col.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(180)))
        col.addView(btnSound)
        if (key.startsWith("BLE|")) col.addView(btnGatt)
        col.addView(info)
        col.addView(gattOut)
        col.setPadding(0, 0, 0, 0)
        Ui.screen(this, "Szczegóły").addView(col)
        graph.background = Ui.rounded(Ui.SURFACE, 16, this)
    }

    private val tick = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, 150)
        }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    override fun onDestroy() {
        tone?.release()
        closeGatt()
        super.onDestroy()
    }

    private fun toggleSound() {
        sound = !sound
        if (sound && tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
        btnSound.text = if (sound) "🔊 Dźwięk namierzania: wł." else "🔇 Dźwięk namierzania"
    }

    private fun update() {
        val d = Store.devices[key]
        if (d == null) { big.text = "—"; sub.text = "Brak w bieżącej sesji (włącz skanowanie)"; return }
        val now = System.currentTimeMillis()
        val age = (now - d.lastSeen) / 1000
        val hist: List<Pair<Long, Int>>
        val text: String
        synchronized(d) {
            hist = d.rssiHistory.toList()
            text = describe(d)
        }
        val recent = hist.filter { now - it.first < 3000 }.map { it.second }
        val smooth = if (recent.isNotEmpty()) recent.average().toInt() else d.rssi
        big.text = "$smooth dBm"
        // przybliżona odległość z modelu log-distance (n≈2.5, moc odniesienia −59 dBm na 1 m)
        val ref = d.txPower?.let { if (it in -100..-20) it else null } ?: -59
        val dist = 10.0.pow((ref - smooth) / 25.0)
        sub.text = (if (age > 5) "ostatnio ${age}s temu · " else "") + "≈ %.1f m (bardzo orientacyjnie)".format(dist)
        graph.samples = hist
        info.text = text

        if (sound && age <= 5 && now >= nextBeep) {
            val frac = ((smooth + 95).coerceIn(0, 60)) / 60.0
            val interval = (1500 - frac * 1420).toLong()
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 40)
            nextBeep = now + interval
        }
    }

    private fun describe(d: Device): String {
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val lines = mutableListOf<String>()
        lines += "Typ: ${d.type}  (źródło: ${d.source})"
        lines += "Nazwa: ${d.name.ifBlank { "—" }}"
        lines += "MAC: ${d.mac}" + if (d.randomMac) "  (losowy/prywatny)" else ""
        if (d.vendor.isNotBlank() && !d.randomMac) lines += "Producent: ${d.vendor}"
        if (d.isNew) lines += "★ NOWE – nie było go w żadnej wcześniejszej sesji"
        d.match?.let { lines += "Lista obserwowanych: $it" }
        lines += "Pierwszy raz: ${f.format(Date(d.firstSeen))}"
        lines += "Ostatnio: ${f.format(Date(d.lastSeen))}  ·  wykryć: ${d.count}"
        lines += "Najlepszy sygnał: ${d.bestRssi} dBm" + (d.lat?.let { " @ %.5f, %.5f".format(it, d.lon) } ?: "")
        if (d.type == "WIFI") {
            lines += ""
            lines += "Pasmo: ${Lookup.band(d.freq)}, kanał ${d.channel} (${d.freq} MHz)"
            lines += "Szerokość kanału: ${d.widthMhz} MHz" + if (d.centerFreq != d.freq) " (środek ${d.centerFreq} MHz)" else ""
            if (d.standard.isNotBlank()) lines += "Standard: ${d.standard}"
            lines += "Zabezpieczenia: ${d.security}"
            lines += "WPS: " + if (d.wps) "WŁĄCZONY (podatny na ataki, wyłącz w routerze)" else "nie"
            lines += "Flagi: ${d.capabilities}"
            val tips = mutableListOf<String>()
            if (d.security.startsWith("WEP") || d.security.startsWith("WPA (")) tips += "Przestarzałe szyfrowanie – przejdź na WPA2/WPA3."
            if (d.security == "Otwarta") tips += "Sieć bez szyfrowania."
            if (d.wps) tips += "WPS z PIN-em da się złamać (Pixie Dust/brute force)."
            if (d.security == "WPA2") tips += "Jeśli router pozwala, włącz WPA2/WPA3 (tryb mieszany)."
            if (tips.isNotEmpty()) { lines += ""; lines += "Audyt:"; tips.forEach { lines += "• $it" } }
        }
        if (d.type == "BLE") {
            lines += ""
            lines += BleDecode.describe(d)
            if (d.tracker != null) {
                val mins = (d.lastSeen - d.firstSeen) / 60000
                lines += "Obecny od $mins min, rozrzut pozycji ${Trackers.maxDistance(d).toInt()} m" +
                    if (d.followAlerted) " – ⚠ PODĄŻA ZA TOBĄ" else ""
            }
        }
        if (d.probedSsids.isNotEmpty()) lines += "Szukane sieci (probe): " + d.probedSsids.joinToString(", ")
        if (d.extra.isNotBlank() && d.type != "WIFI" && d.type != "BLE") lines += d.extra
        return lines.joinToString("\n")
    }

    // ---------- GATT ----------

    @SuppressLint("MissingPermission")
    private fun connectGatt() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 5)
            return
        }
        closeGatt()
        gattLog.clear()
        decoded.clear()
        summarized = false
        log("Łączenie z ${key.substringAfter('|')}…")
        try {
            val dev = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter.getRemoteDevice(key.substringAfter('|'))
            gatt = dev.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) { log("Błąd: ${e.message}") }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 5 && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) connectGatt()
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    private fun log(s: String) = runOnUiThread {
        gattLog.append(s).append('\n')
        gattOut.text = gattLog
    }

    private val readQueue = ArrayDeque<BluetoothGattCharacteristic>()

    @SuppressLint("MissingPermission")
    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> { log("Połączono. Szukam usług…"); g.discoverServices() }
                BluetoothProfile.STATE_DISCONNECTED -> { log("Rozłączono: ${GattDecode.status(status)}"); if (decoded.isNotEmpty()) summarize() }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            readQueue.clear()
            decoded.clear()
            serviceUuids = g.services.map { it.uuid.toString() }
            for (s in g.services) {
                val label = GattDecode.serviceLabel(s.uuid.toString())
                log("\n■ ${Lookup.shortUuid(s.uuid.toString())} $label")
                for (c in s.characteristics) {
                    val p = c.properties
                    val props = listOfNotNull(
                        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) "R" else null,
                        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) "W" else null,
                        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) "Wn" else null,
                        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) "N" else null,
                        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) "I" else null,
                    ).joinToString("")
                    log("  · ${Lookup.shortUuid(c.uuid.toString())} ${Lookup.gattName(c.uuid.toString())} [$props]")
                    if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0 && readQueue.size < 40) readQueue.addLast(c)
                }
            }
            log("\nOdczytuję ${readQueue.size} wartości…")
            readNext(g)
        }

        private fun readNext(g: BluetoothGatt) {
            val c = readQueue.removeFirstOrNull() ?: run { log("Gotowe."); summarize(); return }
            @Suppress("DEPRECATION")
            if (!g.readCharacteristic(c)) readNext(g)
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) handleRead(g, c, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            handleRead(g, c, value, status)
        }

        private fun handleRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray, status: Int) {
            val short = Lookup.shortUuid(c.uuid.toString())
            val name = Lookup.gattName(c.uuid.toString()).ifBlank { short }
            if (status == BluetoothGatt.GATT_SUCCESS) {
                // tłumaczenie znanych charakterystyk na ludzki język
                val decodedVal: String? = when (short) {
                    "2a01" -> if (v.size >= 2) GattDecode.appearance(((v[1].toInt() and 0xFF) shl 8) or (v[0].toInt() and 0xFF)) else null
                    "2a04" -> GattDecode.connParams(v)
                    "2a50" -> GattDecode.pnpId(v)
                    "2a19" -> if (v.isNotEmpty()) "${v[0].toInt() and 0xFF}%" else null
                    else -> null
                }
                val raw = v.printable()?.let { "\"$it\"" } ?: v.hex(" ").ifBlank { "(puste)" }
                when (short) {
                    "2a29" -> decoded["producent"] = String(v)
                    "2a24" -> decoded["model"] = String(v)
                    "2a01" -> if (v.size >= 2) decoded["appearance"] = (((v[1].toInt() and 0xFF) shl 8) or (v[0].toInt() and 0xFF)).toString()
                }
                log(if (decodedVal != null) "$name = $decodedVal" else "$name = $raw")
            } else log("$name: błąd odczytu (${GattDecode.status(status)})")
            readNext(g)
        }
    }

    private val decoded = linkedMapOf<String, String>()
    private var serviceUuids: List<String> = emptyList()
    @Volatile private var summarized = false

    private fun summarize() {
        if (summarized) return
        summarized = true
        val s = GattDecode.summarize(decoded["producent"], decoded["model"], decoded["appearance"]?.toIntOrNull(), serviceUuids)
        runOnUiThread {
            gattLog.insert(0, "🔎 $s\n\n")
            gattOut.text = gattLog
        }
    }
}
