package pl.kacperpe.skanerrf

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.UUID

/**
 * Odbiera dane z sniffera ESP32 (firmware w folderze esp32-sniffer) przez BLE (Nordic UART).
 * Format linii:  B,<bssid>,<rssi>,<kanał>,<ssid>   – beacon sieci
 *                P,<mac>,<rssi>,<kanał>,<ssid>     – probe request (urządzenie szuka sieci)
 *                C,<mac>,<rssi>,<kanał>,<bssid>    – klient wysyłający dane do AP
 */
@SuppressLint("MissingPermission")
object Esp32Client {
    const val DEVICE_NAME = "SkanerRF-ESP32"
    private val NUS_SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    private val NUS_TX = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
    private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    @Volatile var state = "rozłączony"
        private set
    @Volatile var lines = 0
        private set

    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private val buffer = StringBuilder()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var appCtx: Context

    val connected get() = gatt != null

    fun connect(ctx: Context) {
        appCtx = ctx.applicationContext
        if (gatt != null || scanning) return
        val scanner = (appCtx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner
            ?: run { state = "brak Bluetooth"; return }
        state = "szukam $DEVICE_NAME…"
        scanning = true
        val filter = ScanFilter.Builder().setDeviceName(DEVICE_NAME).build()
        scanner.startScan(listOf(filter), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb)
        handler.postDelayed({
            if (scanning) { stopScan(); state = "nie znaleziono ESP32 (włączony? w pobliżu?)" }
        }, 15_000)
    }

    fun disconnect() {
        stopScan()
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        gatt = null
        state = "rozłączony"
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            (appCtx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner?.stopScan(scanCb)
        } catch (_: Exception) {}
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            if (!scanning) return
            stopScan()
            state = "łączenie…"
            gatt = r.device.connectGatt(appCtx, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        }
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                state = "połączono, ustawiam MTU…"
                g.requestMtu(247)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                try { g.close() } catch (_: Exception) {}
                gatt = null
                state = "rozłączony (status $status)"
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { g.discoverServices() }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val ch = g.getService(NUS_SERVICE)?.getCharacteristic(NUS_TX)
                ?: run { state = "brak usługi UART – zły firmware?"; return }
            g.setCharacteristicNotification(ch, true)
            val desc = ch.getDescriptor(CCCD) ?: return
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(desc)
            }
            state = "odbieram dane"
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) onData(c.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            onData(value)
        }
    }

    private fun onData(v: ByteArray) {
        synchronized(buffer) {
            buffer.append(String(v, Charsets.UTF_8))
            while (true) {
                val nl = buffer.indexOf("\n")
                if (nl < 0) break
                val line = buffer.substring(0, nl).trim()
                buffer.delete(0, nl + 1)
                if (line.isNotEmpty()) handleLine(line)
            }
            if (buffer.length > 4000) buffer.clear()
        }
    }

    private fun handleLine(line: String) {
        val p = line.split(',', limit = 5)
        if (p.size < 4) return
        val mac = p[1].uppercase()
        val rssi = p[2].toIntOrNull() ?: return
        val ch = p[3].toIntOrNull() ?: 0
        val arg = p.getOrElse(4) { "" }
        val freq = if (ch in 1..13) 2407 + ch * 5 else if (ch == 14) 2484 else 0
        lines++
        when (p[0]) {
            "B" -> Store.observe("WIFI", mac, rssi, "ESP32") { d ->
                if (arg.isNotBlank()) d.name = arg
                if (d.freq == 0) { d.freq = freq; d.centerFreq = freq; d.extra = "2,4 GHz kan. $ch (ESP32)" }
            }
            "P" -> Store.observe("PROBE", mac, rssi, "ESP32") { d ->
                if (arg.isNotBlank()) d.probedSsids += arg
                d.name = if (d.probedSsids.isEmpty()) "(szuka dowolnej sieci)" else "szuka: " + d.probedSsids.take(3).joinToString(", ")
                d.extra = "probe request · kan. $ch" + if (d.probedSsids.size > 3) " · +${d.probedSsids.size - 3} sieci" else ""
            }
            "C" -> Store.observe("CLIENT", mac, rssi, "ESP32") { d ->
                val ap = Store.devices["WIFI|${arg.uppercase()}"]?.name
                d.name = "klient " + (ap?.ifBlank { null } ?: arg)
                d.extra = "połączony z $arg · kan. $ch"
            }
            "X" -> {
                // reason/odbiorca/podtyp
                val f = arg.split('/')
                val reason = f.getOrNull(0)?.toIntOrNull() ?: 0
                val dst = f.getOrNull(1) ?: ""
                val sub = f.getOrNull(2) ?: "D"
                DeauthLog.add(mac, dst, rssi, ch, reason, if (sub == "A") "disassoc" else "deauth", "ESP32")
            }
        }
    }
}
