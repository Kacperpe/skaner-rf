package pl.kacperpe.skanerrf

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.concurrent.thread

/** „Odcisk w sieci”: co telefon zdradza, jak zaszyfrować ruch i (z rootem) jak losować MAC. */
class FingerprintActivity : AppCompatActivity() {

    private lateinit var dyn: LinearLayout
    private val ORBOT = "org.torproject.android"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dyn = Ui.screen(this, "Odcisk w sieci", "Im mniej stałych identyfikatorów wysyłasz, tym trudniej Cię śledzić i łączyć między miejscami. " +
            "Tu widzisz swój ślad i jak go zmniejszyć. Uwaga: bez roota apka nie zmieni za Ciebie MAC-a ani nie zrobi Tora – kieruje do właściwych ustawień i narzędzi.")
        dyn.addView(Ui.button(this, "Odśwież") { render() })
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        dyn.addView(holder); this.holder = holder
        render()
    }

    private lateinit var holder: LinearLayout
    private fun isInstalled(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
    private fun open(action: String) { try { startActivity(Intent(action)) } catch (_: Exception) { try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {} } }

    @SuppressLint("HardwareIds", "MissingPermission")
    private fun render() {
        holder.removeAllViews()
        var exposure = 0

        val wm = applicationContext.getSystemService(WifiManager::class.java)
        val mac = try { @Suppress("DEPRECATION") wm.connectionInfo?.macAddress } catch (_: Exception) { null }
        val macRandom = mac == null || mac == "02:00:00:00:00:00" || ((mac.substring(0, 2).toIntOrNull(16) ?: 0) and 2) != 0
        val devName = Settings.Global.getString(contentResolver, "device_name") ?: ""
        val bt = try { (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.name } catch (_: Exception) { null }
        val identifying = listOf("iphone", "galaxy", "redmi", "xiaomi", "pixel", "huawei", "samsung", "oneplus", "motorola").any {
            devName.lowercase().contains(it) || (bt ?: "").lowercase().contains(it)
        } || devName.contains(" ")
        val dns = Settings.Global.getString(contentResolver, "private_dns_mode") ?: "off"
        val cm = getSystemService(ConnectivityManager::class.java)
        val vpn = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val orbot = isInstalled(ORBOT)

        if (!macRandom) exposure += 2
        if (identifying) exposure += 1
        if (dns == "off") exposure += 1
        if (!vpn) exposure += 1

        // ---- wynik ----
        val level = when { exposure >= 4 -> Ui.Level.BAD; exposure >= 2 -> Ui.Level.WARN; else -> Ui.Level.OK }
        holder.addView(Ui.card(this, when (level) { Ui.Level.BAD -> android.graphics.Color.parseColor("#3A1E28"); Ui.Level.WARN -> android.graphics.Color.parseColor("#3A2E1E"); else -> Ui.SURFACE }).apply {
            addView(Ui.h2(this@FingerprintActivity, when (level) {
                Ui.Level.BAD -> "Łatwo Cię namierzyć"; Ui.Level.WARN -> "Średni ślad"; else -> "Mały ślad – dobrze"
            }).apply { setPadding(0, 0, 0, dp(4)) })
            addView(Ui.caption(this@FingerprintActivity, "Im niżej, tym lepiej. Punkty za stałe identyfikatory i brak szyfrowania ruchu."))
        })

        // ---- identyfikatory ----
        holder.addView(Ui.h2(this, "Stałe identyfikatory"))
        holder.addView(Ui.card(this).apply {
            addView(Ui.check(this@FingerprintActivity, if (macRandom) Ui.Level.OK else Ui.Level.BAD,
                if (macRandom) "MAC Wi-Fi losowy / ukryty" else "Stały MAC: $mac",
                if (macRandom) "Trudno Cię śledzić między sieciami." else "Włącz „losowy MAC dla każdej sieci”."))
            addView(Ui.check(this@FingerprintActivity, if (identifying) Ui.Level.WARN else Ui.Level.OK,
                "Nazwa: ${devName.ifBlank { bt ?: "nieznana" }}",
                if (identifying) "Zdradza model albo Ciebie. Zmień na neutralną." else "Neutralna."))
            addView(Ui.button(this@FingerprintActivity, "Ustawienia Wi-Fi", false) { open(Settings.ACTION_WIFI_SETTINGS) }
                .apply { layoutParams = fw() })
        })

        // ---- szyfrowanie ruchu / Tor ----
        holder.addView(Ui.h2(this, "Szyfrowanie i mieszanie ruchu"))
        holder.addView(Ui.card(this).apply {
            addView(Ui.check(this@FingerprintActivity, if (dns != "off") Ui.Level.OK else Ui.Level.WARN,
                "Prywatny DNS: " + if (dns == "off") "wyłączony" else dns,
                if (dns != "off") "Zapytania DNS szyfrowane." else "Zaszyfruj DNS – np. dns.adguard.com albo własny NextDNS."))
            addView(Ui.check(this@FingerprintActivity, if (vpn) Ui.Level.OK else Ui.Level.INFO,
                if (vpn) "VPN/tunel aktywny" else "Brak VPN",
                if (vpn) "Ruch jest tunelowany – sieć nie widzi, z czym się łączysz." else "W obcej sieci włącz VPN, żeby ukryć ruch."))
            addView(Ui.check(this@FingerprintActivity, if (orbot) Ui.Level.OK else Ui.Level.INFO,
                if (orbot) "Orbot (Tor) zainstalowany" else "Tor (Orbot) – najmocniejsze mieszanie śladu",
                if (orbot) "Włącz w Orbocie tryb VPN, żeby puścić ruch przez sieć Tor." else "To jest to „jak Tor”: Orbot puszcza ruch przez kilka węzłów, ukrywając Twój adres IP. Apka nie zrobi tego sama."))
            addView(Ui.button(this@FingerprintActivity, if (orbot) "Otwórz Orbot" else "Zainstaluj Orbot (Tor)", false) {
                if (orbot) packageManager.getLaunchIntentForPackage(ORBOT)?.let { startActivity(it) }
                else try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$ORBOT"))) } catch (_: Exception) {}
            }.apply { layoutParams = fw() })
            addView(Ui.button(this@FingerprintActivity, "Ustawienia prywatnego DNS", false) { open(Settings.ACTION_WIRELESS_SETTINGS) }.apply { layoutParams = fw() })
        })

        // ---- zaawansowane: root ----
        holder.addView(Ui.h2(this, "Zaawansowane (wymaga roota)"))
        holder.addView(Ui.card(this).apply {
            addView(Ui.caption(this@FingerprintActivity, "Sprawdzam dostęp do roota…"))
            thread {
                val rooted = RootUtil.isRooted()
                runOnUiThread {
                    removeAllViews()
                    if (!rooted) {
                        addView(Ui.check(this@FingerprintActivity, Ui.Level.INFO, "Brak roota – zmiana MAC-a niedostępna",
                            "Cykliczne losowanie MAC-a Wi-Fi/Bluetooth wymaga roota albo uprawnień systemu. Bez tego polegaj na wbudowanym losowym MAC Androida."))
                    } else {
                        addView(Ui.check(this@FingerprintActivity, Ui.Level.OK, "Root dostępny",
                            "Możesz wylosować nowy MAC Wi-Fi. To eksperymentalne i zależne od modelu – na chwilę rozłączy Wi-Fi."))
                        addView(Ui.button(this@FingerprintActivity, "Wylosuj nowy MAC Wi-Fi", true) { randomizeMac() }.apply { layoutParams = fw() })
                        addView(Ui.caption(this@FingerprintActivity, "Adresu Bluetooth na większości telefonów nie da się zmienić nawet z rootem – siedzi w firmware/EFS."))
                    }
                }
            }
        })

        holder.addView(Ui.caption(this, "Realne maskowanie bez roota: losowy MAC + neutralna nazwa + prywatny DNS + VPN albo Orbot + wyłączone radio, gdy niepotrzebne. " +
            "To razem daje efekt zbliżony do „bycia jednym z wielu”."))
    }

    private fun fw() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }

    private fun randomizeMac() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Wylosować nowy MAC Wi-Fi?")
            .setMessage("Apka wyłączy i włączy Wi-Fi oraz ustawi losowy adres na interfejsie wlan0. Jeśli Wi-Fi się nie wróci, włącz je ręcznie. Działa tylko z rootem i nie na każdym telefonie.")
            .setPositiveButton("Losuj") { _, _ ->
                val newMac = RootUtil.randomMac()
                thread {
                    val (ok, out) = RootUtil.run(listOf(
                        "svc wifi disable", "sleep 1",
                        "ip link set wlan0 address $newMac", "sleep 1",
                        "svc wifi enable",
                    ))
                    runOnUiThread {
                        MaterialAlertDialogBuilder(this).setTitle(if (ok) "Ustawiono $newMac" else "Nie udało się")
                            .setMessage(if (ok) "Jeśli Wi-Fi nie wróci samo, włącz je ręcznie." else "Wyjście: ${out.take(300)}")
                            .setPositiveButton("OK") { _, _ -> render() }.show()
                    }
                }
            }
            .setNegativeButton("Anuluj", null).show()
    }
}
