package pl.kacperpe.skanerrf

import android.content.Context
import android.net.Uri
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Raport HTML z bieżącej sesji (można wydrukować do PDF z przeglądarki). */
object Report {
    private fun e(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun save(ctx: Context): Uri? {
        val html = build()
        val name = "raport_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".html"
        return Downloads.save(ctx, name, "text/html", html.toByteArray())
    }

    fun build(): String {
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val t = SimpleDateFormat("HH:mm:ss", Locale.US)
        val devs = Store.devices.values.toList()
        val sb = StringBuilder()
        sb.append("""<!DOCTYPE html><html lang="pl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Raport Skaner RF</title><style>
body{font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#16141C;color:#fff;margin:0;padding:20px;line-height:1.45}
h1{font-size:26px;margin:0 0 4px}h2{font-size:18px;margin:26px 0 10px;color:#8A6EFF}
.card{background:#211E2B;border-radius:16px;padding:14px 16px;margin-bottom:10px}
.muted{color:#A7A4B5;font-size:13px}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:10px}
.stat{background:#211E2B;border-radius:16px;padding:12px}.stat b{font-size:24px;display:block}
table{width:100%;border-collapse:collapse;font-size:13px}td,th{padding:6px 8px;border-bottom:1px solid #2B2838;text-align:left;vertical-align:top}
th{color:#A7A4B5;font-weight:600}.bad{color:#DC3251}.warn{color:#FF9900}.ok{color:#1EA885}.mono{font-family:ui-monospace,monospace}
@media print{body{background:#fff;color:#000}.card,.stat{background:#f4f3f7}h2{color:#4a2fd0}}
</style></head><body>""")
        sb.append("<h1>Raport Skaner RF</h1><div class='muted'>Wygenerowano ${f.format(Date())} · ${e(Build.MANUFACTURER)} ${e(Build.MODEL)} · Android ${Build.VERSION.RELEASE}</div>")

        val start = devs.minOfOrNull { it.firstSeen }
        val end = devs.maxOfOrNull { it.lastSeen }
        sb.append("<h2>Podsumowanie</h2><div class='grid'>")
        fun stat(v: Any, l: String) = sb.append("<div class='stat'><b>$v</b><span class='muted'>$l</span></div>")
        stat(devs.count { it.type == "WIFI" }, "sieci Wi-Fi"); stat(devs.count { it.type == "BLE" }, "urządzeń BLE")
        stat(devs.count { it.tracker != null }, "trackerów"); stat(devs.count { it.isNew }, "nowych")
        stat(devs.count { it.match != null }, "z listy obserwowanych"); stat(LanScanner.hosts.size, "urządzeń w LAN")
        sb.append("</div>")
        if (start != null && end != null) sb.append("<p class='muted'>Sesja: ${f.format(Date(start))} – ${t.format(Date(end))} (${(end - start) / 60000} min)</p>")

        // ---- alerty ----
        data class A(val time: Long, val cls: String, val src: String, val text: String)
        val alerts = mutableListOf<A>()
        devs.filter { it.followAlerted }.forEach { alerts += A(it.lastSeen, "bad", "Tracker", "${it.tracker} (${it.mac}) podąża za Tobą od ${(it.lastSeen - it.firstSeen) / 60000} min, rozrzut ${Trackers.maxDistance(it).toInt()} m") }
        devs.filter { it.match != null }.forEach { alerts += A(it.firstSeen, "warn", "Obserwowane", "${it.name.ifBlank { it.mac }} – reguła ${it.match}") }
        fun lvl(l: Ui.Level) = when (l) { Ui.Level.BAD -> "bad"; Ui.Level.WARN -> "warn"; Ui.Level.OK -> "ok"; else -> "muted" }
        CellMonitor.alerts.forEach { alerts += A(it.time, lvl(it.level), "Stacje bazowe", it.text) }
        GnssLog.alerts.forEach { alerts += A(it.time, lvl(it.level), "GPS", it.text) }
        UltraLog.detections.forEach { alerts += A(it.time, "warn", "Ultradźwięki", it.text) }
        ConnLog.events.filter { it.level != Ui.Level.INFO }.forEach { alerts += A(it.time, lvl(it.level), "Połączenie", it.text) }
        DeauthLog.recent(3_600_000).groupBy { it.src }.forEach { (src, evs) ->
            if (evs.size >= 5) alerts += A(evs.last().time, "bad", "Atak Wi-Fi", "Deauth/disassoc z $src – ${evs.size} ramek")
        }
        sb.append("<h2>Alerty (${alerts.size})</h2><div class='card'>")
        if (alerts.isEmpty()) sb.append("<span class='ok'>Brak alertów w tej sesji.</span>")
        else {
            sb.append("<table><tr><th>Czas</th><th>Źródło</th><th>Opis</th></tr>")
            alerts.sortedBy { it.time }.forEach { sb.append("<tr><td class='mono'>${t.format(Date(it.time))}</td><td>${e(it.src)}</td><td class='${it.cls}'>${e(it.text)}</td></tr>") }
            sb.append("</table>")
        }
        sb.append("</div>")

        // ---- audyty ----
        fun findings(title: String, list: List<AuditActivity.Finding>) {
            if (list.isEmpty()) return
            sb.append("<h2>$title</h2><div class='card'><table>")
            list.forEach { sb.append("<tr><td class='${lvl(it.level)}'>${when (it.level) { Ui.Level.OK -> "✓"; Ui.Level.WARN -> "!"; Ui.Level.BAD -> "✕"; else -> "i" }}</td><td><b>${e(it.title)}</b><br><span class='muted'>${e(it.detail).replace("\n", "<br>")}</span></td></tr>") }
            sb.append("</table></div>")
        }
        findings("Audyt telefonu", AuditResult.last)
        findings("Audyt routera", RouterResult.findings)

        // ---- bezpieczeństwo sieci w okolicy ----
        val weak = devs.filter { it.type == "WIFI" && (it.security in setOf("Otwarta", "WEP (złamane)", "WPA (stare)") || it.wps) }
        sb.append("<h2>Słabo zabezpieczone sieci w okolicy (${weak.size})</h2><div class='card'>")
        if (weak.isEmpty()) sb.append("<span class='ok'>Brak.</span>") else {
            sb.append("<table><tr><th>SSID</th><th>BSSID</th><th>Zabezpieczenie</th><th>Sygnał</th></tr>")
            weak.sortedByDescending { it.bestRssi }.take(60).forEach {
                sb.append("<tr><td>${e(it.name.ifBlank { "(ukryta)" })}</td><td class='mono'>${it.mac}</td><td class='warn'>${e(it.security)}${if (it.wps) " + WPS" else ""}</td><td>${it.bestRssi} dBm</td></tr>")
            }
            sb.append("</table>")
        }
        sb.append("</div>")

        // ---- trackery ----
        val tr = devs.filter { it.tracker != null }
        if (tr.isNotEmpty()) {
            sb.append("<h2>Trackery (${tr.size})</h2><div class='card'><table><tr><th>Typ</th><th>MAC</th><th>Widziany</th><th>Rozrzut</th></tr>")
            tr.sortedByDescending { it.lastSeen - it.firstSeen }.forEach {
                sb.append("<tr><td class='${if (it.followAlerted) "bad" else ""}'>${e(it.tracker!!)}</td><td class='mono'>${it.mac}</td><td>${t.format(Date(it.firstSeen))}–${t.format(Date(it.lastSeen))}</td><td>${Trackers.maxDistance(it).toInt()} m</td></tr>")
            }
            sb.append("</table></div>")
        }

        // ---- LAN ----
        if (LanScanner.hosts.isNotEmpty()) {
            sb.append("<h2>Urządzenia w sieci lokalnej</h2><div class='card'><table><tr><th>IP</th><th>Typ</th><th>Nazwa</th><th>Porty</th></tr>")
            LanScanner.hosts.values.sortedBy { it.ipNum }.forEach {
                sb.append("<tr><td class='mono'>${it.ip}</td><td>${e(it.kind)}</td><td>${e(it.name.ifBlank { it.upnp })}</td><td class='mono'>${it.ports.sorted().joinToString(", ")}</td></tr>")
            }
            sb.append("</table></div>")
        }

        // ---- DNS ----
        if (DnsLog.entries.isNotEmpty()) {
            sb.append("<h2>Ruch DNS aplikacji</h2><div class='card'><table><tr><th>Aplikacja</th><th>Zapytań</th><th>Najczęstsze domeny</th></tr>")
            DnsLog.entries.groupBy { it.app }.entries.sortedByDescending { it.value.size }.take(15).forEach { (app, l) ->
                val doms = l.groupingBy { it.domain }.eachCount().entries.sortedByDescending { it.value }.take(6).joinToString(", ") { it.key }
                sb.append("<tr><td>${e(app)}</td><td>${l.size}</td><td class='mono'>${e(doms)}</td></tr>")
            }
            sb.append("</table></div>")
        }

        // ---- oś czasu ----
        sb.append("<h2>Oś czasu (pierwsze wykrycia)</h2><div class='card'><table><tr><th>Czas</th><th>Typ</th><th>Urządzenie</th><th>Producent</th><th>Max sygnał</th></tr>")
        devs.sortedBy { it.firstSeen }.take(300).forEach {
            val cls = when { it.followAlerted -> "bad"; it.match != null || it.tracker != null -> "warn"; else -> "" }
            sb.append("<tr><td class='mono'>${t.format(Date(it.firstSeen))}</td><td>${it.type}</td><td class='$cls'>${e(it.name.ifBlank { it.mac })}${if (it.isNew) " 🆕" else ""}</td><td>${e(if (it.randomMac) "losowy MAC" else it.vendor)}</td><td>${it.bestRssi} dBm</td></tr>")
        }
        if (devs.size > 300) sb.append("<tr><td colspan='5' class='muted'>… i ${devs.size - 300} kolejnych (pełne dane w eksporcie CSV)</td></tr>")
        sb.append("</table></div>")

        sb.append("<p class='muted'>Raport z pasywnego skanowania. Alerty to wskazówki do weryfikacji, nie dowody.</p></body></html>")
        return sb.toString()
    }
}
