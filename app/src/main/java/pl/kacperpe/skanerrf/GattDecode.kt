package pl.kacperpe.skanerrf

/** Tłumaczy surowe wartości i UUID-y BLE na zrozumiały opis. */
object GattDecode {

    /** 2a01 Appearance → kategoria urządzenia po polsku. */
    fun appearance(v: Int): String {
        val cat = v shr 6
        val sub = v and 0x3F
        val name = when (cat) {
            0 -> "nieznane"; 1 -> "telefon"; 2 -> "komputer"; 3 -> "zegarek"; 4 -> "zegar"; 5 -> "ekran"
            6 -> "pilot"; 7 -> "okulary"; 8 -> "tag"; 9 -> "brelok"; 10 -> "odtwarzacz multimediów"; 11 -> "czytnik kodów"
            12 -> "termometr"; 13 -> "czujnik tętna"; 14 -> "ciśnieniomierz"; 15 -> "klawiatura/mysz/HID"
            16 -> "glukometr"; 17 -> "czujnik kroków/biegu"; 18 -> "czujnik rowerowy"; 19 -> "sterownik"
            20 -> "urządzenie sieciowe"; 21 -> "czujnik"; 22 -> "oświetlenie"; 23 -> "wentylator"; 24 -> "klimatyzacja/HVAC"
            31 -> "źródło światła"; 49 -> "pulsoksymetr"; 50 -> "waga"; 51 -> "pojazd osobisty"; 52 -> "monitor glikemii (CGM)"
            64 -> "sprzęt sportowy outdoor"; else -> "kategoria $cat"
        }
        val extra = when {
            cat == 14 && sub == 1 -> " (naramienny)"
            cat == 14 && sub == 2 -> " (nadgarstkowy)"
            cat == 1 || cat == 15 -> ""
            else -> ""
        }
        return "$name$extra"
    }

    /** 2a04 Peripheral Preferred Connection Parameters. */
    fun connParams(b: ByteArray): String? {
        if (b.size < 8) return null
        fun u16(i: Int) = ((b[i + 1].toInt() and 0xFF) shl 8) or (b[i].toInt() and 0xFF)
        val min = u16(0) * 1.25; val max = u16(2) * 1.25; val lat = u16(4); val timeout = u16(6) * 10
        return "interwał %.1f–%.1f ms, opóźnienie $lat, timeout $timeout ms".format(min, max)
    }

    /** 2a50 PnP ID → producent. */
    fun pnpId(b: ByteArray): String? {
        if (b.size < 7) return null
        val srcName = when (b[0].toInt()) { 1 -> "Bluetooth SIG"; 2 -> "USB"; else -> "?" }
        val vid = ((b[2].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
        val pid = ((b[4].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        val vendor = if (b[0].toInt() == 1) Lookup.company(vid) else null
        return "producent ${vendor ?: "0x%04X".format(vid)} ($srcName), produkt 0x%04X".format(pid)
    }

    /** Kod zakończenia połączenia GATT. */
    fun status(code: Int): String = when (code) {
        0 -> "OK"
        8 -> "timeout – urządzenie zniknęło z zasięgu"
        19 -> "urządzenie samo zakończyło połączenie (częste, gdy nie jesteś sparowany)"
        22 -> "połączenie zakończone lokalnie"
        34 -> "timeout LMP/LL"
        62 -> "nie udało się nawiązać połączenia"
        133 -> "błąd ogólny (często: wymaga parowania albo złe timingi)"
        else -> "status $code"
    }

    /** Krótkie, 16-bitowe UUID-y usług przypisane konkretnym firmom (member UUID, 0xFExx). */
    private val memberServices = mapOf(
        "fe4a" to "Omron Healthcare", "fd5a" to "Samsung", "feed" to "Tile", "feec" to "Tile",
        "fe9f" to "Google", "fe07" to "Microsoft", "fd6f" to "Exposure Notification (COVID)",
        "fdaf" to "Apple", "fe2c" to "Google Fast Pair", "fe03" to "Amazon", "fe8f" to "CSR/Qualcomm",
    )

    /** Standardowe usługi profilowe → typ urządzenia. */
    private val profileServices = mapOf(
        "1810" to "ciśnieniomierz (Blood Pressure)", "1809" to "termometr medyczny", "1808" to "glukometr",
        "181d" to "waga", "180d" to "pomiar tętna", "1816" to "czujnik prędkości/kadencji roweru",
        "1818" to "pomiar mocy (rower)", "1814" to "czujnik biegu", "1826" to "sprzęt fitness",
        "1812" to "klawiatura/mysz/kontroler (HID)", "1802" to "alarm bliskości", "1803" to "wykrywanie oddalenia",
        "1819" to "lokalizacja/nawigacja", "183b" to "kontrola głośności (LE Audio)", "1848" to "sterowanie multimediami",
        "1849" to "sterowanie multimediami (LE Audio)", "184c" to "telefonia (LE Audio)", "1850" to "LE Audio",
        "fe4a" to "urządzenie medyczne Omron",
    )

    /** Zgaduje, czym jest urządzenie, na podstawie zebranych danych i usług. */
    fun summarize(manufacturer: String?, model: String?, appearanceVal: Int?, serviceUuids: List<String>): String {
        val parts = mutableListOf<String>()
        val short = serviceUuids.map { Lookup.shortUuid(it) }
        val profile = short.firstNotNullOfOrNull { profileServices[it] }
        val member = short.firstNotNullOfOrNull { memberServices[it] }
        val appName = appearanceVal?.let { appearance(it) }
        val type = profile ?: appName?.takeIf { !it.startsWith("kategoria") && it != "nieznane" }
        when {
            !manufacturer.isNullOrBlank() && !model.isNullOrBlank() -> parts += "$manufacturer $model"
            !manufacturer.isNullOrBlank() -> parts += manufacturer
            member != null -> parts += member
        }
        if (type != null) parts += "typ: $type"
        else if (member != null && manufacturer.isNullOrBlank()) parts += "producent: $member"
        return if (parts.isEmpty()) "Nie udało się jednoznacznie rozpoznać urządzenia." else "To wygląda na: " + parts.joinToString(" · ")
    }

    fun serviceLabel(uuid: String): String {
        val s = Lookup.shortUuid(uuid)
        return profileServices[s] ?: memberServices[s]?.let { "usługa producenta: $it" } ?: Lookup.gattName(uuid)
    }

    // słowa w nazwie/producencie → typ urządzenia
    private val nameKeywords = listOf(
        "omron" to "ciśnieniomierz", "blood pressure" to "ciśnieniomierz", "ciśnieniomierz" to "ciśnieniomierz",
        "glucose" to "glukometr", "glukometr" to "glukometr", "oximeter" to "pulsoksymetr", "thermomet" to "termometr",
        "scale" to "waga", "waga" to "waga", "mi band" to "opaska fitness", "smart band" to "opaska fitness",
        "miband" to "opaska fitness", "fitbit" to "opaska fitness", "garmin" to "zegarek sportowy", "amazfit" to "opaska fitness",
        "watch" to "smartwatch", "airpods" to "słuchawki", "buds" to "słuchawki", "headphone" to "słuchawki",
        "wf-" to "słuchawki", "wh-" to "słuchawki", "jbl" to "głośnik/słuchawki", "bose" to "głośnik/słuchawki",
        "airtag" to "lokalizator", "smarttag" to "lokalizator", "tile" to "lokalizator", "chipolo" to "lokalizator",
        "printer" to "drukarka", "keyboard" to "klawiatura", "mouse" to "mysz", "gamepad" to "kontroler",
        "bulb" to "żarówka smart", "light" to "oświetlenie smart", "plug" to "gniazdko smart", "kettle" to "czajnik smart",
        "shelly" to "przekaźnik smart", "sonoff" to "przekaźnik smart", "thermostat" to "termostat", "lock" to "zamek smart",
        "tv" to "telewizor", "bravia" to "telewizor", "beacon" to "beacon", "esp_" to "ESP (DIY/IoT)", "esp-" to "ESP (DIY/IoT)",
        // słuchawki / audio
        "soundcore" to "słuchawki/głośnik", "galaxy buds" to "słuchawki", "pixel buds" to "słuchawki", "quietcomfort" to "słuchawki",
        "beats" to "słuchawki", "sennheiser" to "słuchawki", "momentum" to "słuchawki", "nothing ear" to "słuchawki",
        "jabra" to "słuchawki", "marshall" to "głośnik", "sonos" to "głośnik", "flip" to "głośnik", "charge" to "głośnik",
        "soundbar" to "soundbar", "echo" to "głośnik (Alexa)", "homepod" to "głośnik", "nest audio" to "głośnik",
        // zdrowie / fitness
        "libre" to "sensor glikemii (CGM)", "dexcom" to "sensor glikemii (CGM)", "guardian" to "sensor glikemii (CGM)",
        "polar" to "pas/pulsometr", "wahoo" to "czujnik rowerowy", "tickr" to "pas pulsometr", "hrm" to "pas pulsometr",
        "whoop" to "opaska fitness", "oura" to "pierścień fitness", "withings" to "urządzenie zdrowotne", "ihealth" to "urządzenie zdrowotne",
        "oral-b" to "szczoteczka soniczna", "oralb" to "szczoteczka soniczna", "sonicare" to "szczoteczka soniczna",
        "forerunner" to "zegarek sportowy", "fenix" to "zegarek sportowy", "venu" to "zegarek sportowy", "instinct" to "zegarek sportowy",
        "suunto" to "zegarek sportowy", "coros" to "zegarek sportowy", "galaxy watch" to "smartwatch", "apple watch" to "smartwatch",
        // dom / AGD
        "roborock" to "robot sprzątający", "roomba" to "robot sprzątający", "dreame" to "robot sprzątający", "ecovacs" to "robot sprzątający",
        "govee" to "oświetlenie smart", "yeelight" to "oświetlenie smart", "hue" to "oświetlenie Philips Hue", "lifx" to "oświetlenie smart",
        "nanoleaf" to "panele świetlne", "tapo" to "urządzenie smart (TP-Link)", "kasa" to "urządzenie smart (TP-Link)",
        "meross" to "urządzenie smart", "aqara" to "czujnik smart home", "switchbot" to "sterownik smart", "nous" to "urządzenie smart",
        "fridge" to "lodówka", "washer" to "pralka", "dishwasher" to "zmywarka", "oven" to "piekarnik", "airfryer" to "frytkownica",
        "coffee" to "ekspres do kawy", "purifier" to "oczyszczacz powietrza", "humidifier" to "nawilżacz", "nespresso" to "ekspres do kawy",
        // transport
        "tpms" to "czujnik ciśnienia w oponach", "xiaomi scooter" to "hulajnoga elektryczna", "ninebot" to "hulajnoga elektryczna",
        "vanmoof" to "rower elektryczny", "cowboy" to "rower elektryczny",
        "obd" to "czytnik OBD (auto)", "tesla" to "pojazd Tesla", "myaudi" to "samochód (handsfree)",
        // peryferia / rozrywka
        "dualsense" to "pad PlayStation", "dualshock" to "pad PlayStation", "xbox" to "pad Xbox", "joy-con" to "kontroler Switch",
        "pro controller" to "kontroler Switch", "stadia" to "kontroler", "steam" to "kontroler", "8bitdo" to "kontroler",
        "pencil" to "rysik", "stylus" to "rysik", "logi" to "peryferia Logitech", "mx " to "mysz Logitech", "k380" to "klawiatura",
        "remote" to "pilot", "firestick" to "odtwarzacz multimediów", "chromecast" to "odtwarzacz multimediów", "shield" to "odtwarzacz multimediów",
        // inne codzienne
        "petkit" to "akcesorium dla zwierząt", "tractive" to "lokalizator zwierzęcia", "fipo" to "lokalizator zwierzęcia",
        "camera" to "kamera", "kamera" to "kamera", "doorbell" to "wideodomofon", "babymonitor" to "niania elektroniczna",
        "scale" to "waga", "renpho" to "waga", "eufy" to "urządzenie smart (Anker)", "anker" to "urządzenie Anker",
        "level" to "zamek smart", "august" to "zamek smart", "nuki" to "zamek smart", "tedee" to "zamek smart",
        "flipper" to "Flipper Zero", "pwnagotchi" to "Pwnagotchi (narzędzie)",
    )

    /** Zgaduje typ urządzenia z danych rozgłoszeniowych (bez łączenia). */
    fun guessFromAdvert(name: String, vendor: String, serviceUuids: List<String>): String? {
        serviceUuids.map { Lookup.shortUuid(it) }.firstNotNullOfOrNull { profileServices[it] }?.let { return it }
        serviceUuids.map { Lookup.shortUuid(it) }.firstNotNullOfOrNull { memberServices[it] }?.let { return it }
        val n = (name + " " + vendor).lowercase()
        return nameKeywords.firstOrNull { n.contains(it.first) }?.second
    }
}
