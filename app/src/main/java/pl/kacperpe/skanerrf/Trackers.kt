package pl.kacperpe.skanerrf

import android.location.Location

object Trackers {
    const val FOLLOW_MIN_MS = 10 * 60 * 1000L       // widziany co najmniej 10 min
    const val FOLLOW_NO_GPS_MS = 20 * 60 * 1000L    // bez GPS: 20 min
    const val FOLLOW_MIN_DIST_M = 300f              // i w miejscach oddalonych o ≥300 m

    /** Rozpoznaje popularne lokalizatory po reklamie BLE. */
    fun detect(d: Device): String? {
        d.mfgData[0x004C]?.let { b ->
            if (b.isNotEmpty() && (b[0].toInt() and 0xFF) == 0x12) return "Apple Find My (AirTag / akcesorium)"
        }
        val uuids = d.serviceUuids.map { Lookup.shortUuid(it) } + d.serviceData.keys.map { Lookup.shortUuid(it) }
        if ("fd5a" in uuids) return "Samsung SmartTag"
        if ("feed" in uuids || "feec" in uuids) return "Tile"
        if ("fe33" in uuids) return "Chipolo"
        d.serviceData.entries.firstOrNull { Lookup.shortUuid(it.key) == "feaa" }?.value?.let { b ->
            if (b.isNotEmpty() && ((b[0].toInt() and 0xFF) == 0x40 || (b[0].toInt() and 0xFF) == 0x41))
                return "Google Find My Device"
        }
        return null
    }

    fun maxDistance(d: Device): Float {
        val p = d.positions
        if (p.size < 2) return 0f
        val out = FloatArray(1)
        var max = 0f
        val first = p.first()
        for (q in p) {
            Location.distanceBetween(first.second, first.third, q.second, q.third, out)
            if (out[0] > max) max = out[0]
        }
        return max
    }

    fun isFollowing(d: Device): Boolean {
        val dur = d.lastSeen - d.firstSeen
        if (dur < FOLLOW_MIN_MS) return false
        return if (d.positions.size >= 2) maxDistance(d) >= FOLLOW_MIN_DIST_M else dur >= FOLLOW_NO_GPS_MS
    }
}

/** Dekodowanie popularnych formatów reklam BLE. */
object BleDecode {
    fun describe(d: Device): List<String> {
        val out = mutableListOf<String>()
        d.tracker?.let { out += "Lokalizator: $it" }
        d.txPower?.let { out += "Moc nadawania (TX): $it dBm" }

        for ((id, data) in d.mfgData) {
            val cname = Lookup.company(id) ?: "?"
            out += "Dane producenta 0x%04X (%s): %s".format(id, cname, data.hex(" "))
            if (id == 0x004C && data.size >= 23 && data[0].toInt() == 0x02 && data[1].toInt() == 0x15) {
                val uuid = data.copyOfRange(2, 18).hex()
                val u = "${uuid.substring(0, 8)}-${uuid.substring(8, 12)}-${uuid.substring(12, 16)}-${uuid.substring(16, 20)}-${uuid.substring(20)}"
                val major = ((data[18].toInt() and 0xFF) shl 8) or (data[19].toInt() and 0xFF)
                val minor = ((data[20].toInt() and 0xFF) shl 8) or (data[21].toInt() and 0xFF)
                out += "  iBeacon: UUID $u, major $major, minor $minor, TX@1m ${data[22].toInt()} dBm"
            }
            if (id == 0x004C && data.isNotEmpty()) {
                val t = data[0].toInt() and 0xFF
                val label = when (t) {
                    0x02 -> "iBeacon"; 0x05 -> "AirDrop"; 0x07 -> "AirPods / parowanie"; 0x09 -> "AirPlay"
                    0x0C -> "Handoff"; 0x0F -> "Nearby Action"; 0x10 -> "Nearby Info (iPhone/Mac)"
                    0x12 -> "Find My"; else -> null
                }
                if (label != null && t != 0x02) out += "  Apple Continuity: $label"
            }
        }
        for ((uuid, data) in d.serviceData) {
            val s = Lookup.shortUuid(uuid)
            out += "Dane usługi $s ${Lookup.gattName(uuid)}: ${data.hex(" ")}"
            if (s == "feaa" && data.isNotEmpty()) out += "  " + eddystone(data)
        }
        if (d.serviceUuids.isNotEmpty())
            out += "Usługi: " + d.serviceUuids.joinToString(", ") { Lookup.shortUuid(it) + Lookup.gattName(it).let { n -> if (n.isEmpty()) "" else " ($n)" } }
        return out
    }

    private fun eddystone(b: ByteArray): String {
        return when (b[0].toInt() and 0xFF) {
            0x00 -> if (b.size >= 18) "Eddystone-UID: namespace ${b.copyOfRange(2, 12).hex()}, instance ${b.copyOfRange(12, 18).hex()}" else "Eddystone-UID"
            0x10 -> {
                val schemes = arrayOf("http://www.", "https://www.", "http://", "https://")
                val exp = arrayOf(".com/", ".org/", ".edu/", ".net/", ".info/", ".biz/", ".gov/", ".com", ".org", ".edu", ".net", ".info", ".biz", ".gov")
                val sb = StringBuilder()
                if (b.size > 2) sb.append(schemes.getOrElse(b[2].toInt() and 0xFF) { "" })
                for (i in 3 until b.size) {
                    val c = b[i].toInt() and 0xFF
                    if (c < exp.size) sb.append(exp[c]) else sb.append(c.toChar())
                }
                "Eddystone-URL: $sb"
            }
            0x20 -> if (b.size >= 14) {
                val volt = ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
                val temp = b[4].toInt() + (b[5].toInt() and 0xFF) / 256.0
                "Eddystone-TLM: bateria $volt mV, temp %.1f °C".format(temp)
            } else "Eddystone-TLM"
            0x40, 0x41 -> "Google Find My Device (FMDN)"
            else -> "Eddystone (typ 0x%02X)".format(b[0].toInt() and 0xFF)
        }
    }
}
