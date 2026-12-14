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
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

@SuppressLint("MissingPermission")
class ScanService : Service() {

    companion object {
        const val CHANNEL = "scan"
        const val CHANNEL_ALERT = "alerts"
        const val NOTIF_ID = 1
        const val EXTRA_INTERVAL = "interval_ms"

        fun createChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Skanowanie", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, "Alerty (trackery)", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var dbThread: HandlerThread
    private lateinit var dbHandler: Handler
    private lateinit var wifi: WifiManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var intervalMs = 5000L
    private var bleStarted = false
    private var sessionId = -1L

    private val wifiReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            for (r in wifi.scanResults) {
                val bssid = r.BSSID ?: continue
                Store.observe("WIFI", bssid, r.level) { d ->
                    if (!r.SSID.isNullOrEmpty()) d.name = r.SSID
                    d.freq = r.frequency
                    d.widthMhz = Lookup.widthMhz(r.channelWidth)
                    d.centerFreq = if (d.widthMhz > 20 && r.centerFreq0 > 0) r.centerFreq0 else r.frequency
                    d.standard = Lookup.standard(r.wifiStandard)
                    d.capabilities = r.capabilities ?: ""
                    d.security = Lookup.security(d.capabilities)
                    d.wps = d.capabilities.contains("WPS")
                    d.extra = "${Lookup.band(r.frequency)} kan. ${Lookup.channelOf(r.frequency)} · ${d.widthMhz} MHz · ${d.security}" +
                        (if (d.wps) " · WPS" else "") + (if (d.standard.isNotEmpty()) " · ${d.standard}" else "")
                }
            }
        }
    }

    private val bleCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::handle)

        private fun handle(r: ScanResult) {
            val rec = r.scanRecord
            Store.observe("BLE", r.device.address, r.rssi) { d ->
                rec?.deviceName?.let { if (it.isNotBlank()) d.name = it }
                val mfg = HashMap<Int, ByteArray>()
                rec?.manufacturerSpecificData?.let { sa -> for (i in 0 until sa.size()) mfg[sa.keyAt(i)] = sa.valueAt(i) }
                if (mfg.isNotEmpty()) { d.mfgData = mfg; d.companyIds = d.companyIds + mfg.keys }
                rec?.serviceData?.let { sd -> if (sd.isNotEmpty()) d.serviceData = sd.mapKeys { it.key.toString() } }
                rec?.serviceUuids?.let { u -> if (u.isNotEmpty()) d.serviceUuids = u.map { it.toString() } }
                val tx = rec?.txPowerLevel ?: Int.MIN_VALUE
                if (tx != Int.MIN_VALUE) d.txPower = tx
                d.tracker = Trackers.detect(d) ?: d.tracker
                val comp = d.companyIds.firstOrNull()?.let { Lookup.company(it) }
                val uu = d.serviceUuids.joinToString(" ") { Lookup.shortUuid(it) }
                d.extra = listOfNotNull(d.tracker?.let { "⚠ $it" }, comp, uu.ifBlank { null }).joinToString(" · ")
            }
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

    private val flushLoop = object : Runnable {
        override fun run() {
            try { if (sessionId >= 0) HistoryDb.get(this@ScanService).flush(sessionId) } catch (_: Exception) {}
            if (Store.running) dbHandler.postDelayed(this, 10_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intervalMs = intent?.getLongExtra(EXTRA_INTERVAL, 5000L) ?: 5000L
        if (Store.running) return START_STICKY

        createChannels(this)
        startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)

        Store.running = true
        Store.onFollowAlert = { d -> handler.post { followAlert(d) } }

        dbThread = HandlerThread("historia").also { it.start() }
        dbHandler = Handler(dbThread.looper)
        dbHandler.post {
            Lookup.load(this)
            val db = HistoryDb.get(this)
            Store.knownKeys = db.loadKnownKeys()
            sessionId = db.startSession()
            dbHandler.postDelayed(flushLoop, 10_000)
        }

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
        } catch (e: Exception) { }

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
        Store.onFollowAlert = null
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(wifiReceiver) } catch (_: Exception) {}
        if (bleStarted) try {
            (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner?.stopScan(bleCallback)
        } catch (_: Exception) {}
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(locListener) } catch (_: Exception) {}
        if (::dbHandler.isInitialized) {
            dbHandler.removeCallbacks(flushLoop)
            dbHandler.post {
                try { if (sessionId >= 0) HistoryDb.get(this).flush(sessionId) } catch (_: Exception) {}
                dbThread.quitSafely()
            }
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun followAlert(d: Device) {
        val i = Intent(this, DetailActivity::class.java).putExtra("key", d.key)
        val pi = PendingIntent.getActivity(this, d.key.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val mins = (d.lastSeen - d.firstSeen) / 60000
        val dist = Trackers.maxDistance(d).toInt()
        val n = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Tracker może za Tobą podążać")
            .setContentText("${d.tracker} · widziany od $mins min" + (if (dist > 0) " · na odcinku $dist m" else ""))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        getSystemService(NotificationManager::class.java).notify(1000 + (d.key.hashCode() and 0xFFFF), n)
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
