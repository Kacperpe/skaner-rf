package pl.kacperpe.skanerrf

import java.util.concurrent.ConcurrentHashMap

class Device(
    val type: String,          // "WIFI" albo "BLE"
    val mac: String,
) {
    val key get() = "$type|$mac"
    var name: String = ""
    var rssi: Int = -127
    var bestRssi: Int = -127
    var firstSeen: Long = 0
    var lastSeen: Long = 0
    var count: Int = 0
    var extra: String = ""     // kanał/szyfrowanie albo UUID usług
    var companyIds: Set<Int> = emptySet()
    var lat: Double? = null    // pozycja przy najsilniejszym sygnale
    var lon: Double? = null
    var match: String? = null  // reguła z listy obserwowanych, która pasuje

    val oui: String get() = mac.take(8).uppercase()

    /** Bit "locally administered" = losowy/prywatny adres, OUI nic nie mówi. */
    val randomMac: Boolean
        get() = mac.length >= 2 && ((mac.substring(0, 2).toIntOrNull(16) ?: 0) and 0x02) != 0
}

sealed class Rule(val raw: String) {
    class MacPrefix(raw: String, val prefix: String) : Rule(raw)
    class Keyword(raw: String, val word: String) : Rule(raw)
    class CompanyId(raw: String, val id: Int) : Rule(raw)

    fun matches(d: Device): Boolean = when (this) {
        is MacPrefix -> d.mac.replace(":", "").uppercase().startsWith(prefix)
        is Keyword -> d.name.lowercase().contains(word)
        is CompanyId -> id in d.companyIds
    }

    companion object {
        private val hexPrefix = Regex("^[0-9A-Fa-f]{2}([:-]?[0-9A-Fa-f]{2}){1,5}$")

        /**
         * Jedna reguła na linię:
         *  - "AA:BB:CC" albo "mac:AABBCC"  -> początek adresu MAC
         *  - "cid:0x004C" albo "cid:76"    -> BLE company ID z danych producenta
         *  - "name:tekst" albo sam tekst   -> fragment nazwy / SSID (bez wielkości liter)
         *  - linie od "#" to komentarze
         */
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

    fun upsert(
        type: String, mac: String, name: String, rssi: Int,
        extra: String, companyIds: Set<Int> = emptySet(),
    ) {
        val now = System.currentTimeMillis()
        val d = devices.getOrPut("$type|$mac") { Device(type, mac).also { it.firstSeen = now } }
        synchronized(d) {
            if (name.isNotBlank()) d.name = name
            d.rssi = rssi
            if (rssi >= d.bestRssi) {
                d.bestRssi = rssi
                if (lat != null) { d.lat = lat; d.lon = lon }
            }
            d.lastSeen = now
            d.count++
            if (extra.isNotBlank()) d.extra = extra
            if (companyIds.isNotEmpty()) d.companyIds = d.companyIds + companyIds
            d.match = rules.firstOrNull { it.matches(d) }?.raw
        }
    }

    fun rematchAll() {
        devices.values.forEach { d -> synchronized(d) { d.match = rules.firstOrNull { it.matches(d) }?.raw } }
    }

    fun matchCount() = devices.values.count { it.match != null }
}
