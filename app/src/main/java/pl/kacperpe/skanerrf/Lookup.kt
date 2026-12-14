package pl.kacperpe.skanerrf

import android.content.Context
import org.json.JSONArray

/** Offline bazy: producenci (OUI, z pliku manuf Wiresharka) i Bluetooth company ID. */
object Lookup {
    private val oui = HashMap<String, String>(60000)
    private val companies = HashMap<Int, String>(4000)
    @Volatile var loaded = false
        private set

    fun load(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                ctx.assets.open("manuf.txt").bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (line.isEmpty() || line[0] == '#') continue
                        val parts = line.split('\t')
                        if (parts.size < 2) continue
                        val p = parts[0].trim()
                        if (p.contains('/')) continue          // pomijamy bloki /28 i /36
                        val key = p.replace(":", "").replace("-", "").uppercase()
                        if (key.length != 6) continue
                        val name = (if (parts.size >= 3 && parts[2].isNotBlank()) parts[2] else parts[1]).trim()
                        oui[key] = name
                    }
                }
            } catch (_: Exception) { }
            try {
                val txt = ctx.assets.open("company_ids.json").bufferedReader().readText()
                val arr = JSONArray(txt)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    companies[o.getInt("code")] = o.getString("name")
                }
            } catch (_: Exception) { }
            loaded = true
        }
    }

    fun vendor(mac: String): String? = oui[mac.replace(":", "").take(6).uppercase()]
    fun company(id: Int): String? = companies[id]

    private val cameraVendors = listOf("hikvision", "dahua", "hangzhou hikvision", "zhejiang dahua", "uniview", "ezviz", "imou",
        "reolink", "foscam", "amcrest", "hanwha", "axis comm", "vivotek", "mobotix", "bosch security", "arlo", "wyze", "lorex",
        "annke", "sricam", "wansview", "swann")
    private val iotVendors = listOf("espressif", "tuya", "sonos", "shelly", "itead", "sonoff", "broadlink", "lifx", "nanoleaf",
        "signify", "philips lighting", "ubiquiti", "roborock", "ecovacs", "tp-link", "tplink", "realtek semi", "xiaomi", "imilab",
        "chuangmi", "ring", "google nest", "nest labs", "amazon tech", "tado", "netatmo", "withings", "govee", "yeelight")

    /** Rozpoznaje kamerę albo urządzenie IoT po producencie (OUI) lub nazwie. */
    fun deviceCategory(vendor: String, name: String): String? {
        val t = (vendor + " " + name).lowercase()
        return when {
            cameraVendors.any { t.contains(it) } -> "Kamera"
            iotVendors.any { t.contains(it) } -> "IoT"
            else -> null
        }
    }
    fun ouiCount() = oui.size
    fun companyCount() = companies.size

    fun channelOf(freq: Int): Int = when {
        freq == 2484 -> 14
        freq in 2412..2472 -> (freq - 2407) / 5
        freq in 5160..5885 -> (freq - 5000) / 5
        freq in 5955..7115 -> (freq - 5950) / 5
        else -> 0
    }

    fun band(freq: Int): String = when {
        freq < 3000 -> "2,4 GHz"
        freq < 5925 -> "5 GHz"
        else -> "6 GHz"
    }

    fun security(cap: String): String {
        val c = cap.uppercase()
        return when {
            c.contains("EAP") -> if (c.contains("SAE") || c.contains("SUITE_B")) "WPA3-Enterprise" else "WPA2-Enterprise"
            c.contains("SAE") && c.contains("PSK") -> "WPA2/WPA3"
            c.contains("SAE") -> "WPA3"
            c.contains("OWE") -> "OWE (otwarta szyfrowana)"
            c.contains("RSN") || c.contains("WPA2") -> "WPA2"
            c.contains("WPA") -> "WPA (stare)"
            c.contains("WEP") -> "WEP (złamane)"
            else -> "Otwarta"
        }
    }

    fun standard(code: Int): String = when (code) {
        1 -> "Wi-Fi 1-3 (a/b/g)"
        4 -> "Wi-Fi 4 (n)"
        5 -> "Wi-Fi 5 (ac)"
        6 -> "Wi-Fi 6 (ax)"
        7 -> "802.11ad"
        8 -> "Wi-Fi 7 (be)"
        else -> ""
    }

    fun widthMhz(code: Int): Int = when (code) {
        0 -> 20; 1 -> 40; 2 -> 80; 3 -> 160; 4 -> 160; 5 -> 320
        else -> 20
    }

    fun shortUuid(uuid: String): String {
        val u = uuid.lowercase()
        return if (u.endsWith("-0000-1000-8000-00805f9b34fb") && u.startsWith("0000")) u.substring(4, 8) else u
    }

    private val gattNames = mapOf(
        "1800" to "Generic Access", "1801" to "Generic Attribute", "180a" to "Device Information",
        "180f" to "Battery", "180d" to "Heart Rate", "1812" to "HID", "1816" to "Cycling Speed/Cadence",
        "1818" to "Cycling Power", "181a" to "Environmental Sensing", "1826" to "Fitness Machine",
        "fe9f" to "Google", "fd5a" to "Samsung SmartTag", "feed" to "Tile", "feec" to "Tile",
        "feaa" to "Eddystone", "fe33" to "Chipolo", "fd6f" to "Exposure Notification",
        "2a00" to "Nazwa urządzenia", "2a01" to "Wygląd", "2a19" to "Poziom baterii",
        "2a24" to "Model", "2a25" to "Numer seryjny", "2a26" to "Firmware", "2a27" to "Hardware",
        "2a28" to "Software", "2a29" to "Producent", "2a23" to "System ID", "2a50" to "PnP ID",
        "2a37" to "Tętno", "2a5b" to "CSC Measurement", "2a63" to "Moc",
        "6e400001-b5a3-f393-e0a9-e50e24dcca9e" to "Nordic UART",
    )

    fun gattName(uuid: String): String = gattNames[shortUuid(uuid)] ?: ""
}

fun ByteArray.hex(sep: String = ""): String = joinToString(sep) { "%02X".format(it) }

fun ByteArray.printable(): String? {
    if (isEmpty()) return null
    val s = String(this, Charsets.UTF_8).trimEnd('\u0000')
    return if (s.isNotEmpty() && s.all { it.code in 32..126 || it.isLetter() }) s else null
}
