package pl.kacperpe.skanerrf

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

@SuppressLint("MissingPermission")
class ScanService : Service() {

    companion object {
        const val CHANNEL = "scan"
        const val NOTIF_ID = 1
        const val EXTRA_INTERVAL = "interval_ms"
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wifi: WifiManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var intervalMs = 5000L
    private var bleStarted = false

    private val wifiReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            for (r in wifi.scanResults) {
                val ssid = r.SSID ?: ""
                val ch = "${r.frequency} MHz ${r.capabilities}"
                Store.upsert("WIFI", r.BSSID ?: continue, ssid, r.level, ch)
            }
        }
    }

    private val bleCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::handle)

        private fun handle(r: ScanResult) {
            val rec = r.scanRecord
            val ids = mutableSetOf<Int>()
            rec?.manufacturerSpecificData?.let { sa -> for (i in 0 until sa.size()) ids += sa.keyAt(i) }
            val uuids = rec?.serviceUuids?.joinToString(" ") { it.toString().substring(4, 8) } ?: ""
            val cid = ids.joinToString(" ") { "0x%04X".format(it) }
            Store.upsert("BLE", r.device.address, rec?.deviceName ?: "", r.rssi,
                listOf(cid, uuids).filter { it.isNotBlank() }.joinToString(" | "), ids)
        }
    }

    private val locListener = LocationListener { l: Location ->
        Store.lat = l.latitude; Store.lon = l.longitude
    }

    private val wifiLoop = object : Runnable {
        @Suppress("DEPRECATION")
        override fun run() {
            if (!Store.running) return
            if (wifi.startScan()) Store.wifiScansOk++ else Store.wifiScansRejected++
            updateNotification()
            handler.postDelayed(this, intervalMs)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intervalMs = intent?.getLongExtra(EXTRA_INTERVAL, 5000L) ?: 5000L
        if (Store.running) return START_STICKY

        createChannel()
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else startForeground(NOTIF_ID, n)

        Store.running = true
        wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        registerReceiver(wifiReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        handler.post(wifiLoop)

        try {
            val bm = getSystemService(BLUETOOTH_SERVICE) as BluetoothManager
            val scanner = bm.adapter?.bluetoothLeScanner
            if (scanner != null) {
                val s = ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .setReportDelay(0)
                    .build()
                scanner.startScan(null, s, bleCallback)
                bleStarted = true
            }
        } catch (e: Exception) { /* brak BT albo uprawnień – Wi-Fi działa dalej */ }

        try {
            val lm = getSystemService(LOCATION_SERVICE) as LocationManager
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 2000L, 0f, locListener, Looper.getMainLooper())
            }
        } catch (e: Exception) { }

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SkanerRF:scan").apply { acquire(6 * 60 * 60 * 1000L) }
        return START_STICKY
    }

    override fun onDestroy() {
        Store.running = false
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(wifiReceiver) } catch (_: Exception) {}
        if (bleStarted) try {
            (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner?.stopScan(bleCallback)
        } catch (_: Exception) {}
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener) } catch (_: Exception) {}
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Skanowanie", NotificationManager.IMPORTANCE_LOW))
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = "Urządzeń: ${Store.devices.size} · na liście: ${Store.matchCount()} · " +
            "skany Wi-Fi ${Store.wifiScansOk}/${Store.wifiScansOk + Store.wifiScansRejected}"
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Skaner RF działa")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }
}
