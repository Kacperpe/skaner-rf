package pl.kacperpe.skanerrf

import android.net.wifi.WifiManager
import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

object RouterResult {
    @Volatile var findings: List<AuditActivity.Finding> = emptyList()
}

class RouterActivity : AppCompatActivity() {

    private lateinit var dyn: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Audyt routera", "Sprawdza router sieci, z którą jesteś połączony: otwarte usługi, UPnP, WPS, szyfrowanie i panel admina. Nic nie zmienia ani nie zgaduje haseł.")
        box.addView(Ui.button(this, "Sprawdź router") { run() })
        dyn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        box.addView(dyn)
        if (RouterResult.findings.isNotEmpty()) show(RouterResult.findings, null)
    }

    private fun run() {
        dyn.removeAllViews()
        dyn.addView(Ui.caption(this, "Skanuję router… (ok. 15 s)"))
        thread {
            LanScanner.network(this)
            val gw = LanScanner.gateway
            if (gw == null) { runOnUiThread { dyn.removeAllViews(); dyn.addView(Ui.caption(this, "Nie znaleziono routera – połącz się z Wi-Fi.")) }; return@thread }
            val h = LanScanner.scanSingle(this, gw)
            val f = analyze(h)
            RouterResult.findings = f
            runOnUiThread { show(f, h) }
        }
    }

    @Suppress("DEPRECATION")
    private fun analyze(h: LanScanner.Host): List<AuditActivity.Finding> {
        val f = mutableListOf<AuditActivity.Finding>()
        fun add(l: Ui.Level, t: String, d: String = "") { f += AuditActivity.Finding(l, t, d) }
        val p = h.ports

        if (23 in p) add(Ui.Level.BAD, "Telnet otwarty (port 23)", "Nieszyfrowany dostęp do konsoli routera. Wyłącz w panelu.")
        if (21 in p) add(Ui.Level.WARN, "FTP otwarty (port 21)", "Hasła idą otwartym tekstem. Zwykle to udział dysku USB – wyłącz, jeśli nie używasz.")
        if (22 in p) add(Ui.Level.INFO, "SSH otwarty (port 22)", "OK, jeśli z niego korzystasz i masz silne hasło.")
        if (445 in p || 139 in p) add(Ui.Level.WARN, "Udostępnianie plików SMB na routerze", "Sprawdź, czy dysk USB nie jest dostępny bez hasła.")
        val http = p.any { it in setOf(80, 8080, 8000, 8081) }
        val https = p.any { it in setOf(443, 8443) }
        when {
            http && !https -> add(Ui.Level.WARN, "Panel admina tylko po HTTP", "Hasło do routera idzie przez sieć nieszyfrowane. Włącz HTTPS, jeśli router pozwala.")
            https -> add(Ui.Level.OK, "Panel admina dostępny po HTTPS")
            else -> add(Ui.Level.INFO, "Nie znaleziono panelu WWW na typowych portach")
        }
        h.banners.values.firstOrNull { it.contains("„") || it.contains("Server") }?.let { add(Ui.Level.INFO, "Identyfikacja panelu", it) }
        if (h.igd || 1900 in p || 5000 in p && h.upnp.isNotBlank())
            add(Ui.Level.WARN, "UPnP włączony", "Apki i urządzenia (też zainfekowane) mogą same otwierać porty z internetu. Wyłącz, jeśli nie grasz online ani nie potrzebujesz go do konsoli.")
        else add(Ui.Level.OK, "UPnP nie odpowiada")
        if (7547 in p) add(Ui.Level.INFO, "TR-069 (port 7547)", "Zdalne zarządzanie przez operatora – normalne dla routerów od dostawcy internetu.")
        if (53 in p) add(Ui.Level.OK, "Router działa jako serwer DNS")

        val wm = applicationContext.getSystemService(WifiManager::class.java)
        val ci = wm.connectionInfo
        val bssid = ci?.bssid?.uppercase()
        val ssid = ci?.ssid?.trim('"') ?: ""
        val r = try { wm.scanResults.firstOrNull { it.BSSID.equals(bssid, true) } } catch (_: Exception) { null }
        if (r != null) {
            val sec = Lookup.security(r.capabilities)
            when {
                sec.startsWith("WPA3") || sec == "WPA2/WPA3" -> add(Ui.Level.OK, "Szyfrowanie Wi-Fi: $sec")
                sec == "WPA2" -> add(Ui.Level.INFO, "Szyfrowanie Wi-Fi: WPA2", "Dobre. Jeśli router ma WPA3 (lub tryb WPA2/WPA3), włącz go.")
                sec.endsWith("Enterprise") -> add(Ui.Level.OK, "Szyfrowanie Wi-Fi: $sec")
                else -> add(Ui.Level.BAD, "Słabe szyfrowanie Wi-Fi: $sec", "Zmień na WPA2 lub WPA3.")
            }
            if (r.capabilities.contains("WPS")) add(Ui.Level.BAD, "WPS włączony", "PIN WPS da się złamać w kilka godzin (ataki Pixie Dust/brute force). Wyłącz WPS w panelu.")
            else add(Ui.Level.OK, "WPS wyłączony")
            val std = Lookup.standard(r.wifiStandard)
            if (std.isNotBlank()) add(Ui.Level.INFO, "Standard: $std, kanał ${Lookup.channelOf(r.frequency)}, ${Lookup.widthMhz(r.channelWidth)} MHz")
        } else add(Ui.Level.INFO, "Brak danych o szyfrowaniu", "Włącz skanowanie Wi-Fi i lokalizację, potem sprawdź ponownie.")

        val defaults = listOf("upc", "orange_", "funbox", "livebox", "netia", "play", "plus_", "tp-link_", "tplink", "dlink", "d-link", "asus_",
            "netgear", "huawei-", "zte_", "inea", "vectra", "multimedia", "fritz!box", "tenda_", "linksys", "mercusys", "h3c", "nokia-")
        if (defaults.any { ssid.lowercase().startsWith(it) || ssid.lowercase().contains(it) })
            add(Ui.Level.INFO, "Domyślna nazwa sieci „$ssid”", "Zdradza model lub operatora. Zmień nazwę i upewnij się, że hasło do Wi-Fi i panelu nie jest fabryczne.")
        add(Ui.Level.INFO, "Pamiętaj", "Zmień domyślne hasło do panelu, aktualizuj firmware i wyłącz zdalne zarządzanie z internetu (WAN).")
        return f
    }

    private fun show(f: List<AuditActivity.Finding>, h: LanScanner.Host?) {
        dyn.removeAllViews()
        val bad = f.count { it.level == Ui.Level.BAD }; val warn = f.count { it.level == Ui.Level.WARN }
        dyn.addView(Ui.card(this, if (bad > 0) android.graphics.Color.parseColor("#3A1E28") else Ui.SURFACE).apply {
            addView(Ui.h2(this@RouterActivity, when {
                bad > 0 -> "$bad poważne problemy, $warn do poprawy"
                warn > 0 -> "$warn rzeczy do poprawy"
                else -> "Router skonfigurowany dobrze"
            }).apply { setPadding(0, 0, 0, 0) })
            h?.let { addView(Ui.caption(this@RouterActivity, "${it.ip} · porty: ${it.ports.sorted().joinToString(", ").ifBlank { "brak" }}" + if (it.upnp.isNotBlank()) "\n${it.upnp}" else "")) }
        })
        dyn.addView(Ui.card(this).apply { f.forEach { addView(Ui.check(this@RouterActivity, it.level, it.title, it.detail)) } })
    }
}
