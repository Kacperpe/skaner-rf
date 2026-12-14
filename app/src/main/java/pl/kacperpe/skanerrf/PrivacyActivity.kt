package pl.kacperpe.skanerrf

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** Audyt śladu, jaki telefon zostawia w sieci, i jak go ograniczyć. Nie czyni telefonu „niewidzialnym” – to niemożliwe. */
class PrivacyActivity : AppCompatActivity() {

    private lateinit var dyn: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dyn = Ui.screen(this, "Prywatność w sieci", "Żeby korzystać z sieci, router musi widzieć adres Twojego telefonu – całkowicie niewidzialny nie będziesz. " +
            "Da się za to utrudnić śledzenie i łączenie Cię między sieciami. Poniżej jest, co telefon zdradza, i jak to ograniczyć.")
        dyn.addView(Ui.button(this, "Odśwież") { render() })
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        dyn.addView(holder)
        this.holder = holder
        render()
    }

    private lateinit var holder: LinearLayout

    private fun openSettings(action: String) {
        try { startActivity(Intent(action)) } catch (_: Exception) { try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {} }
    }

    @SuppressLint("MissingPermission", "HardwareIds")
    private fun render() {
        holder.removeAllViews()

        // ---- MAC / randomizacja ----
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        val ci = try { @Suppress("DEPRECATION") wm.connectionInfo } catch (_: Exception) { null }
        val mac = ci?.macAddress
        val ssid = ci?.ssid?.trim('"')?.takeIf { it != "<unknown ssid>" }
        holder.addView(Ui.h2(this, "Adres MAC Wi-Fi"))
        holder.addView(Ui.card(this).apply {
            when {
                mac == null || mac == "02:00:00:00:00:00" -> addView(Ui.check(this@PrivacyActivity, Ui.Level.OK, "MAC jest ukryty przed aplikacjami",
                    "To dobrze. Upewnij się jeszcze, że dla sieci „${ssid ?: "…"}” włączony jest losowy MAC."))
                ((mac.substring(0, 2).toIntOrNull(16) ?: 0) and 2) != 0 -> addView(Ui.check(this@PrivacyActivity, Ui.Level.OK, "Używasz losowego MAC", mac))
                else -> addView(Ui.check(this@PrivacyActivity, Ui.Level.WARN, "Możliwy stały MAC: $mac", "Stały adres pozwala śledzić Cię między sieciami. Włącz losowy MAC dla tej sieci."))
            }
            addView(Ui.caption(this@PrivacyActivity, "Android: Ustawienia Wi-Fi → wybrana sieć → Prywatność → „Użyj losowego adresu MAC”. Najlepiej „losowy dla każdej sieci”."))
            addView(Ui.button(this@PrivacyActivity, "Otwórz ustawienia Wi-Fi", false) { openSettings(Settings.ACTION_WIFI_SETTINGS) }
                .apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
        })

        // ---- nazwa urządzenia ----
        val devName = Settings.Global.getString(contentResolver, "device_name")
            ?: Settings.Secure.getString(contentResolver, "bluetooth_name") ?: ""
        val bt = try { (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.name } catch (_: Exception) { null }
        holder.addView(Ui.h2(this, "Nazwa urządzenia"))
        holder.addView(Ui.card(this).apply {
            val identifying = listOf("iphone", "galaxy", "redmi", "xiaomi", "pixel", "huawei", "samsung", "oneplus", "motorola", "oppo", "vivo", "realme")
            val leaks = identifying.any { devName.lowercase().contains(it) || (bt ?: "").lowercase().contains(it) } ||
                devName.contains(" ") // imię i nazwisko itp.
            addView(Ui.check(this@PrivacyActivity, if (leaks) Ui.Level.WARN else Ui.Level.OK,
                "Nazwa: ${devName.ifBlank { bt ?: "nieznana" }}",
                if (leaks) "Ta nazwa trafia do routera (DHCP) i jest widoczna przez Bluetooth. Zdradza model albo Ciebie. Zmień na neutralną, np. „android”."
                else "Wygląda neutralnie."))
            addView(Ui.button(this@PrivacyActivity, "Zmień nazwę telefonu", false) { openSettings(Settings.ACTION_DEVICE_INFO_SETTINGS) }
                .apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
        })

        // ---- probe requesty / skanowanie w tle ----
        val scanAlways = try { Settings.Global.getInt(contentResolver, "wifi_scan_always_enabled", 0) == 1 } catch (_: Exception) { false }
        holder.addView(Ui.h2(this, "Rozgłaszanie przez telefon"))
        holder.addView(Ui.card(this).apply {
            addView(Ui.check(this@PrivacyActivity, if (scanAlways) Ui.Level.WARN else Ui.Level.OK,
                if (scanAlways) "Skanowanie Wi-Fi w tle włączone" else "Skanowanie Wi-Fi w tle wyłączone",
                "Gdy jest włączone, telefon częściej wysyła probe requesty, po których sklepy i systemy śledzące rozpoznają urządzenie."))
            addView(Ui.check(this@PrivacyActivity, Ui.Level.INFO, "Zapomnij niepotrzebnych sieci",
                "Telefon potrafi dopytywać o zapisane sieci po nazwie. Im mniej zapisanych SSID, tym mniej śladów. Usuń stare sieci."))
            addView(Ui.check(this@PrivacyActivity, Ui.Level.INFO, "Wyłączaj Wi-Fi i Bluetooth, gdy nie używasz",
                "Wyłączone radio nie wysyła probe'ów ani reklam BLE. To najprostsze „maskowanie”."))
        })

        // ---- Bluetooth ----
        holder.addView(Ui.h2(this, "Bluetooth"))
        holder.addView(Ui.card(this).apply {
            addView(Ui.check(this@PrivacyActivity, Ui.Level.INFO, "Widoczność Bluetooth",
                "Telefon jest wykrywalny tylko, gdy masz otwarty ekran parowania. Na co dzień nie rozgłasza nazwy – ale rozgłasza ją, gdy udostępniasz internet albo audio."))
            addView(Ui.button(this@PrivacyActivity, "Ustawienia Bluetooth", false) { openSettings(Settings.ACTION_BLUETOOTH_SETTINGS) }
                .apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
        })

        // ---- DNS / ruch ----
        val dns = Settings.Global.getString(contentResolver, "private_dns_mode") ?: "off"
        holder.addView(Ui.h2(this, "Ruch i DNS"))
        holder.addView(Ui.card(this).apply {
            val on = dns != "off"
            addView(Ui.check(this@PrivacyActivity, if (on) Ui.Level.OK else Ui.Level.WARN,
                "Prywatny DNS: " + when (dns) { "off" -> "wyłączony"; "opportunistic" -> "automatyczny"; "hostname" -> "własny serwer"; else -> dns },
                if (on) "Twoje zapytania DNS są szyfrowane – dostawca i router nie widzą, jakie strony odwiedzasz."
                else "Bez niego router i operator widzą nazwy wszystkich stron, z którymi się łączysz. Ustaw np. serwer blokujący reklamy (dns.adguard.com albo własny NextDNS)."))
            addView(Ui.check(this@PrivacyActivity, Ui.Level.INFO, "VPN maskuje Twój ruch i IP",
                "W obcej sieci (hotel, kawiarnia) VPN ukrywa przed siecią, z czym się łączysz. To realne „maskowanie”, nie zniknięcie z sieci."))
            addView(Ui.button(this@PrivacyActivity, "Ustawienia sieci", false) { openSettings(Settings.ACTION_WIRELESS_SETTINGS) }
                .apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
        })

        // ---- reklama / identyfikatory ----
        holder.addView(Ui.h2(this, "Identyfikatory reklamowe"))
        holder.addView(Ui.card(this).apply {
            addView(Ui.check(this@PrivacyActivity, Ui.Level.INFO, "Zresetuj albo usuń Advertising ID",
                "Ustawienia → Prywatność → Reklamy. Usunięcie identyfikatora rozbija profil śledzący budowany między aplikacjami."))
            addView(Ui.button(this@PrivacyActivity, "Ustawienia prywatności", false) {
                try { startActivity(Intent("android.settings.PRIVACY_SETTINGS")) } catch (_: Exception) { openSettings(Settings.ACTION_SETTINGS) }
            }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
        })

        holder.addView(Ui.caption(this, "Czego apka nie zrobi: nie zmieni za Ciebie MAC-a ani nazwy (to wymaga uprawnień systemu) i nie da się ukryć przed siecią, z której aktywnie korzystasz. " +
            "Realne maskowanie to losowy MAC + neutralna nazwa + VPN + prywatny DNS + wyłączone radio, gdy niepotrzebne."))
    }
}
