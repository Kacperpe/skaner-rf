package pl.kacperpe.skanerrf

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** Tryb hotelowy: szuka kamer i urządzeń IoT w radiu i w sieci. */
class HotelActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var dyn: LinearLayout

    // producenci i słowa typowe dla kamer / IoT
    private val vendorWords = listOf("hikvision", "dahua", "zhejiang", "uniview", "ezviz", "imou", "reolink", "foscam", "amcrest", "hanwha",
        "axis", "wyze", "tuya", "espressif", "shenzhen", "hangzhou", "ring", "arlo", "xiaomi", "imilab", "chuangmi", "tp-link", "realtek", "beken")
    private val ssidWords = listOf("cam", "ipc", "hik", "dahua", "ezviz", "tuya", "smartlife", "smart life", "esp_", "esp-", "yi_", "mijia",
        "xiaomi", "dvr", "nvr", "reolink", "imou", "tapo_", "wyze", "a9", "v380", "jxl", "hdwifi", "ipcam", "spy", "mini")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Tryb hotelowy", "Szuka ukrytych kamer i urządzeń IoT: w eterze (Wi-Fi, Bluetooth) i w sieci, do której jesteś podłączony. " +
            "Kamera bez łączności (zapis na kartę) nie nadaje – dlatego niżej są też wskazówki do oględzin.")
        box.addView(Ui.button(this, "Skanuj sieć hotelu (LAN)") { LanScanner.scan(this) { handler.post { render() } }; render() })
        box.addView(Ui.caption(this, "Wyniki z eteru wymagają włączonego skanowania na ekranie Skaner.").apply { setPadding(0, dp(6), 0, dp(4)) })
        dyn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(dyn)

        box.addView(Ui.h2(this, "Oględziny – na co patrzeć"))
        box.addView(Ui.card(this).apply {
            listOf(
                "Zgaś światło i obejrzyj pokój przez przedni aparat telefonu – wiele kamer ma diody IR widoczne jako fioletowe punkty.",
                "Poświeć latarką i szukaj odbić od małych soczewek (czujniki dymu, ładowarki USB, zegary, ramki, głośniki, gniazdka).",
                "Sprawdź urządzenia skierowane na łóżko, prysznic lub biurko i wszystko podłączone do prądu bez wyraźnego powodu.",
                "Użyj Magnetometru – elektronika w ukrytych obudowach często mocno zaburza pole.",
                "Sieci o nazwach jak „IPC”, „CAM”, „V380”, losowe ciągi znaków albo hotspoty bez internetu to częsty ślad kamer Wi-Fi.",
            ).forEach { addView(Ui.check(this@HotelActivity, Ui.Level.INFO, it)) }
        })
        render()
    }

    private val tick = object : Runnable { override fun run() { render(); handler.postDelayed(this, 3000) } }
    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    private fun suspicious(d: Device): String? {
        val v = d.vendor.lowercase(); val n = d.name.lowercase()
        val byVendor = vendorWords.firstOrNull { v.contains(it) }
        val bySsid = ssidWords.firstOrNull { n.contains(it) }
        return when {
            d.type == "WIFI" && bySsid != null -> "nazwa sieci zawiera „$bySsid”"
            byVendor != null && d.type == "WIFI" -> "producent: ${d.vendor}"
            byVendor != null && d.type == "BLE" && d.rssi > -75 -> "urządzenie BLE producenta ${d.vendor}"
            d.type == "WIFI" && d.security == "Otwarta" && d.rssi > -60 && (d.name.isBlank() || n.length >= 12 && n.none { it == ' ' }) -> "otwarty hotspot o nietypowej nazwie"
            else -> null
        }
    }

    private fun render() {
        dyn.removeAllViews()
        val now = System.currentTimeMillis()
        val radio = Store.devices.values.filter { now - it.lastSeen < 120_000 }.mapNotNull { d -> suspicious(d)?.let { d to it } }
            .sortedByDescending { it.first.rssi }

        dyn.addView(Ui.h2(this, "W eterze (${radio.size})"))
        dyn.addView(Ui.card(this).apply {
            if (!Store.running) addView(Ui.check(this@HotelActivity, Ui.Level.INFO, "Skanowanie wyłączone", "Włącz je na ekranie Skaner, żeby szukać kamer Wi-Fi i BLE."))
            else if (radio.isEmpty()) addView(Ui.check(this@HotelActivity, Ui.Level.OK, "Nie widać typowych kamer Wi-Fi / IoT", "Przejdź się po pokoju – sygnał rośnie przy źródle."))
            radio.take(20).forEach { (d, why) ->
                addView(Ui.check(this@HotelActivity, if (d.rssi > -55) Ui.Level.BAD else Ui.Level.WARN,
                    "${d.name.ifBlank { d.mac }} · ${d.rssi} dBm", "$why · ${d.mac}\nKliknij w Skanerze i użyj namierzania, żeby znaleźć źródło."))
            }
        })

        val cams = LanScanner.hosts.values.filter { it.kind == "Kamera / rejestrator" || it.kind == "IoT / smart home" }
        dyn.addView(Ui.h2(this, "W sieci (${cams.size})"))
        dyn.addView(Ui.card(this).apply {
            when {
                LanScanner.running -> addView(Ui.caption(this@HotelActivity, LanScanner.progress))
                LanScanner.lastScan == 0L -> addView(Ui.caption(this@HotelActivity, "Połącz się z Wi-Fi hotelu i naciśnij „Skanuj sieć”. W wielu hotelach urządzenia gości są od siebie odizolowane – wtedy lista będzie pusta."))
                cams.isEmpty() -> addView(Ui.check(this@HotelActivity, Ui.Level.OK, "Brak kamer i IoT w sieci", "Sprawdzono ${LanScanner.hosts.size} urządzeń."))
            }
            cams.forEach { h ->
                addView(Ui.check(this@HotelActivity, if (h.kind.startsWith("Kamera")) Ui.Level.BAD else Ui.Level.WARN,
                    "${h.kind}: ${h.name.ifBlank { h.ip }}", LanScanner.describe(h)))
            }
        })
    }
}
