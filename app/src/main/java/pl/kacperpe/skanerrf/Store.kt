package pl.kacperpe.skanerrf

import java.util.concurrent.ConcurrentHashMap

class Device(
    val type: String,          // "WIFI", "BLE", "PROBE" (ESP32), "CLIENT" (ESP32)
    val mac: String,
) {
    val key get() = "$type|$mac"
    var name: String = ""
    var rssi: Int = -127
    var bestRssi: Int = -127
    var firstSeen: Long = 0
    var lastSeen: Long = 0
    var count: Int = 0
    var extra: String = ""
    var companyIds: Set<Int> = emptySet()
    var lat: Double? = null    // pozycja przy najsilniejszym sygnale
    var lon: Double? = null
    var match: String? = null
    var source: String = "telefon"

    // Wi-Fi
    var freq: Int = 0
    var centerFreq: Int = 0
    var widthMhz: Int = 20
    var standard: String = ""
    var security: String = ""
    var wps: Boolean = false
    var capabilities: String = ""

    // BLE
    var mfgData: Map<Int, ByteArray> = emptyMap()
    var serviceData: Map<String, ByteArray> = emptyMap()
    var serviceUuids: List<String> = emptyList()
    var txPower: Int? = null
    var tracker: String? = null
    var followAlerted = false

    // ESP32 probe requesty
    val probedSsids: MutableSet<String> = mutableSetOf()

    // historia
    var isNew = false
    var dirty = true
    val rssiHistory = ArrayDeque<Pair<Long, Int>>()
    val positions = ArrayList<Triple<Long, Double, Double>>() // próbki co ≥60 s

    val oui: String get() = mac.take(8).uppercase()
    val vendor: String get() = if (randomMac) "losowy MAC" else (Lookup.vendor(mac) ?: "")

    val randomMac: Boolean
        get() = mac.length >= 2 && ((mac.substring(0, 2).toIntOrNull(16) ?: 0) and 0x02) != 0

    val channel: Int get() = Lookup.channelOf(freq)
}

sealed class Rule(val raw: String) {
    class MacPrefix(raw: String, val prefix: String) : Rule(raw)
    class Keyword(raw: String, val word: String) : Rule(raw)
    class CompanyId(raw: String, val id: Int) : Rule(raw)

    fun matches(d: Device): Boolean = when (this) {
        is MacPrefix -> d.mac.replace(":", "").uppercase().startsWith(prefix)
        is Keyword -> d.name.lowercase().contains(word) || d.vendor.lowercase().contains(word) ||
            d.probedSsids.any { it.lowercase().contains(word) }
        is CompanyId -> id in d.companyIds
    }

    companion object {
        private val hexPrefix = Regex("^[0-9A-Fa-f]{2}([:-]?[0-9A-Fa-f]{2}){1,5}$")

        fun parse(text: String): List<Rule> = text.lines().mapNotNull { line ->
            val l = line.trim()
            when {
                l.isEmpty() || l.startsWith("#") -> null
                l.startsWith("mac:", true) ->
                    MacPrefix(l, l.substring(4).replace(":", "").replace("-", "").trim().uppercase())
                l.startsWith("cid:", true) -> {
                    val v = l.substring(4).trim()
                    val id = if (v.startsWith("0x", true)) v.substring(2).toIntOrNull(16) else v.toIntOrNull()
                    id?.let { CompanyId(l, it) }
                }
                l.startsWith("name:", true) -> Keyword(l, l.substring(5).trim().lowercase())
                hexPrefix.matches(l) -> MacPrefix(l, l.replace(":", "").replace("-", "").uppercase())
                else -> Keyword(l, l.lowercase())
            }
        }
    }
}

object Store {
    val devices = ConcurrentHashMap<String, Device>()
    @Volatile var running = false
    @Volatile var wifiScansOk = 0
    @Volatile var wifiScansRejected = 0
    @Volatile var lat: Double? = null
    @Volatile var lon: Double? = null
    @Volatile var rules: List<Rule> = emptyList()

    /** Klucze znane z bazy historii przed tą sesją (do oznaczania "NOWE"). */
    @Volatile var knownKeys: Set<String> = emptySet()

    /** Wywoływane przy pierwszym wykryciu trackera, który chodzi za użytkownikiem. */
    @Volatile var onFollowAlert: ((Device) -> Unit)? = null

    const val HISTORY_MS = 5 * 60 * 1000L

    fun observe(type: String, mac: String, rssi: Int, source: String = "telefon", block: (Device) -> Unit = {}): Device {
        val now = System.currentTimeMillis()
        val key = "$type|$mac"
        val d = devices.getOrPut(key) {
            Device(type, mac).also { it.firstSeen = now; it.isNew = key !in knownKeys; it.source = source }
        }
        var alert = false
        synchronized(d) {
            d.rssi = rssi
            if (rssi >= d.bestRssi) {
                d.bestRssi = rssi
                if (lat != null) { d.lat = lat; d.lon = lon }
            }
            d.lastSeen = now
            d.count++
            d.dirty = true
            d.rssiHistory.addLast(now to rssi)
            while (d.rssiHistory.isNotEmpty() && now - d.rssiHistory.first().first > HISTORY_MS) d.rssiHistory.removeFirst()
            val la = lat; val lo = lon
            if (la != null && lo != null && (d.positions.isEmpty() || now - d.positions.last().first >= 60_000)) {
                d.positions += Triple(now, la, lo)
                if (d.positions.size > 500) d.positions.removeAt(0)
            }
            block(d)
            d.match = rules.firstOrNull { it.matches(d) }?.raw
            if (d.tracker != null && !d.followAlerted && Trackers.isFollowing(d)) {
                d.followAlerted = true
                alert = true
            }
        }
        if (alert) onFollowAlert?.invoke(d)
        return d
    }

    fun rematchAll() {
        devices.values.forEach { d -> synchronized(d) { d.match = rules.firstOrNull { it.matches(d) }?.raw } }
    }

    fun matchCount() = devices.values.count { it.match != null }
}
