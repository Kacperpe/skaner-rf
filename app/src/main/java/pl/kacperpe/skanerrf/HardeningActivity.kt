package pl.kacperpe.skanerrf

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.telephony.TelephonyManager
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** Lista kontrolna: jak utrudnić podsłuch i śledzenie telefonu w mieście. */
class HardeningActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Utwardzanie telefonu", "Praktyczne kroki, które realnie zmniejszają ryzyko podsłuchu i śledzenia. Od najważniejszych. Część ma przycisk do odpowiedniego ekranu ustawień.")

        section(box, "Sieć komórkowa (podsłuch rozmów i SMS)", listOf(
            Triple(Ui.Level.BAD, "Wyłącz 2G", "Większość ataków na rozmowy i SMS (IMSI-catcher) wymaga zepchnięcia telefonu na 2G. Wyłączenie 2G zamyka tę drogę. Szukaj „Zezwalaj na 2G” w ustawieniach karty SIM/sieci."),
            Triple(Ui.Level.WARN, "Włącz tryb Lockdown na noc / w tłumie", "Przytrzymaj przycisk zasilania → Blokada. Wyłącza odblokowanie biometrią i powiadomienia do następnego PIN-u."),
            Triple(Ui.Level.INFO, "Do ważnych rzeczy używaj Signala, nie SMS", "SMS i rozmowy GSM nie mają szyfrowania end-to-end. Signal i połączenia przez niego – tak."),
            Triple(Ui.Level.INFO, "Odstaw SMS-owe kody 2FA", "Przełącz się na aplikację TOTP (Aegis, 2FAS) albo klucz sprzętowy. Kody z SMS da się teoretycznie przechwycić."),
        ), Settings.ACTION_DATA_ROAMING_SETTINGS, "Ustawienia sieci komórkowej")

        section(box, "Mikrofon, kamera, lokalizacja", listOf(
            Triple(Ui.Level.WARN, "Sprawdzaj, co nagrywa", "Ekran „Mikrofon i kamera” w tej apce pokazuje użycie na żywo. Reaguj, gdy zapala się bez powodu."),
            Triple(Ui.Level.INFO, "Odbierz uprawnienia do mikrofonu/kamery apkom, które ich nie potrzebują", "Mniej apek z dostępem = mniej możliwych podsłuchów."),
            Triple(Ui.Level.INFO, "Włącz wskaźniki prywatności i „tylko podczas używania”", "Kropka przy zegarze pokazuje aktywny mikrofon/kamerę. Lokalizację dawaj tylko na czas używania."),
        ), "android.settings.PRIVACY_SETTINGS", "Ustawienia prywatności")

        section(box, "Śledzenie w sieci", listOf(
            Triple(Ui.Level.WARN, "Losowy MAC dla każdej sieci", "Utrudnia łączenie Cię między hotspotami. Szczegóły na ekranie „Prywatność w sieci”."),
            Triple(Ui.Level.INFO, "Prywatny DNS + VPN w obcej sieci", "Ukrywa przed siecią i operatorem, z czym się łączysz."),
            Triple(Ui.Level.INFO, "Wyłączaj Wi-Fi i Bluetooth, gdy nie używasz", "Wyłączone radio nie wysyła probe'ów ani reklam BLE, po których Cię rozpoznają."),
            Triple(Ui.Level.INFO, "Zresetuj Advertising ID", "Rozbija profil śledzący budowany między aplikacjami."),
        ), Settings.ACTION_WIFI_SETTINGS, "Ustawienia Wi-Fi")

        section(box, "Dostęp fizyczny i aplikacje", listOf(
            Triple(Ui.Level.BAD, "Mocny PIN i blokada ekranu", "Większość podsłuchów instaluje się, gdy ktoś ma telefon w ręku przez chwilę."),
            Triple(Ui.Level.WARN, "Instaluj tylko ze sklepu, rób audyt telefonu", "Ekran „Audyt telefonu” szuka ukrytych apek, obcych certyfikatów i usług ułatwień dostępu – głównej furtki stalkerware."),
            Triple(Ui.Level.INFO, "Aktualizuj system i aplikacje", "Łaty zamykają dziury wykorzystywane do zdalnego podsłuchu."),
            Triple(Ui.Level.INFO, "Nie podłączaj telefonu do nieznanych ładowarek i kabli", "Publiczne porty USB bywają spreparowane. Używaj swojej ładowarki albo blokera danych USB."),
        ), Settings.ACTION_SECURITY_SETTINGS, "Ustawienia bezpieczeństwa")

        box.addView(Ui.caption(this, "Żaden telefon nie jest nie do podsłuchania. Chodzi o to, by podnieść koszt ataku na tyle, że przestaje być opłacalny. Te kroki to robią."))
    }

    private fun section(box: LinearLayout, title: String, items: List<Triple<Ui.Level, String, String>>, settingsAction: String, btnLabel: String) {
        box.addView(Ui.h2(this, title))
        box.addView(Ui.card(this).apply {
            items.forEach { addView(Ui.check(this@HardeningActivity, it.first, it.second, it.third)) }
            addView(Ui.button(this@HardeningActivity, btnLabel, false) {
                try { startActivity(Intent(settingsAction)) } catch (_: Exception) { try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {} }
            }.apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) } })
        })
    }
}
